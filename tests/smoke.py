#!/usr/bin/env python3
"""Check Java status and built-in NetherNet HTTP on a running Velocity listener."""
import argparse
import http.client
import json
import socket
import struct
import time


def varint(value):
    result = bytearray()
    while value >= 128:
        result.append((value & 127) | 128)
        value >>= 7
    result.append(value)
    return bytes(result)


def read_varint(stream):
    value = 0
    for shift in range(0, 35, 7):
        byte = stream.read(1)
        if not byte:
            raise EOFError("Incomplete Minecraft VarInt")
        value |= (byte[0] & 127) << shift
        if not byte[0] & 128:
            return value
    raise ValueError("Invalid Minecraft VarInt")


def minecraft_status(host, port):
    hostname = host.encode()
    handshake = b"\x00" + varint(769) + varint(len(hostname)) + hostname + struct.pack(">HB", port, 1)
    with socket.create_connection((host, port), timeout=5) as client, client.makefile("rb") as stream:
        client.sendall(varint(len(handshake)) + handshake + b"\x01\x00")
        read_varint(stream)
        assert read_varint(stream) == 0
        status = json.loads(stream.read(read_varint(stream)))
        assert "version" in status and "players" in status


def nethernet_status(host, port, source):
    authority = f"[{host}]:{port}" if ":" in host else f"{host}:{port}"
    with socket.create_connection((host, port), timeout=5, source_address=(source, 0) if source else None) as client:
        client.sendall(b"GE")
        time.sleep(0.1)
        request = f"T /v1/join HTTP/1.1\r\nHost: {authority}\r\n\r\n"
        client.sendall(request.encode())
        with http.client.HTTPResponse(client) as response:
            response.begin()
            assert response.status == 200, response.status
            assert isinstance(json.loads(response.read()), dict)
        client.sendall(f"GET /v1/join HTTP/1.1\r\nHost: {authority}\r\nConnection: close\r\n\r\n".encode())
        with http.client.HTTPResponse(client) as response:
            response.begin()
            assert response.status == 200, response.status
            assert isinstance(json.loads(response.read()), dict)
        print(f"NetherNet HTTP OK, TCP source {client.getsockname()}")


def rejected_offer(host, port, source):
    connection = http.client.HTTPConnection(host, port, timeout=5, source_address=(source, 0) if source else None)
    try:
        connection.request("POST", "/v1/join/1", body="invalid SDP", headers={"Content-Type": "application/sdp"})
        with connection.getresponse() as response:
            assert response.status == 401, response.status
            response.read()
        print("Geyser rejected the unsigned SDP offer as expected")
    finally:
        connection.close()


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("host")
    cli.add_argument("port", type=int)
    cli.add_argument("--source", help="Local IP used for the HTTP socket")
    cli.add_argument("--check-rejected-offer", action="store_true", help="Expect HTTP 401 for an unsigned SDP offer")
    args = cli.parse_args()
    minecraft_status(args.host, args.port)
    print("Java status OK")
    nethernet_status(args.host, args.port, args.source)
    if args.check_rejected_offer:
        rejected_offer(args.host, args.port, args.source)
