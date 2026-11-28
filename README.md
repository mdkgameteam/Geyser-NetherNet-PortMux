# MDKPortMux for Velocity

[简体中文](README.zh-CN.md) · [Download the Velocity plugin](releases/MDKPortMux-Velocity-2.0.1.jar)

MDKPortMux shares Velocity's existing TCP listener with Geyser's built-in NetherNet HTTP signaling. It detects plaintext HTTP before Velocity's Minecraft decoders and relays the TCP stream to Geyser. Java clients use Velocity's native pipeline. WebRTC UDP goes directly to Geyser. The plugin requires no Warden, NXS, or external signaling or relay service.

## Deploy

1. Run Velocity on Java 25 and install Geyser-Velocity.
2. Copy `MDKPortMux-Velocity-2.0.1.jar` to Velocity's `plugins/` directory.
3. Keep Velocity's existing TCP listener. The example below uses Velocity's standard port 25565 and Geyser's standard port 19132. Set `haproxy-protocol = false` in `velocity.toml` for direct clients and ordinary NAT.
4. Merge the YAML example into `plugins/Geyser-Velocity/config.yml`, replace `play.example.com` with your public hostname or IP, and restart Velocity.

| Traffic | Public port | Service destination |
| --- | --- | --- |
| Java and NetherNet HTTP signaling | 25565/TCP | Velocity on 25565/TCP |
| NetherNet WebRTC | 25565/UDP | Geyser on 19132/UDP |
| Local signaling relay | Internal only | Geyser on 127.0.0.1:19132/TCP |

Keep the Geyser signaling TCP port private. In this example, Java and Bedrock players connect to `play.example.com:25565`. If you use other ports, direct public TCP traffic to Velocity's existing listener and public UDP traffic to Geyser's WebRTC port.

```yaml
bedrock:
  address: 0.0.0.0
  port: 19132
  webrtc-port: 19132
  transport: nethernet
  clone-remote-port: false
  signaling:
    mode: builtin
    advertise-addresses: ["play.example.com:25565"]
    stun-discovery: false
advanced:
  bedrock:
    haproxy-protocol-whitelisted-ips: ["127.0.0.1"]
    signaling-trusted-proxies: []
    webrtc-proxy-protocol-relays: []
    prefer-signaling-proxy-address: true
```

Set `advertise-addresses` to the public **UDP** endpoint players can reach, including its port. If you change Geyser's local signaling TCP port, update `signaling-port` in the plugin configuration as well. Keep Geyser's built-in HTTPS settings unset for this plaintext TCP route. A hostname must resolve to addresses reachable by players.

## Client IP forwarding

MDKPortMux sends a PROXY v1 header before the original HTTP bytes. Geyser accepts it from the configured trusted relay address. If you move Geyser to another local address or container, adjust the relay target and allowlist the source address Geyser actually sees. IP preservation starts with the TCP peer address seen by Velocity. If your TCP forwarder rewrites that address, use a trusted forwarding path that sends PROXY headers and enable Velocity's `haproxy-protocol` only on a listener reachable exclusively through that trusted forwarder. `prefer-signaling-proxy-address` tells Geyser to prefer that preserved IP for the subsequent Bedrock session.

## Plugin configuration

Velocity creates `plugins/mdkportmux/config.properties` at first startup.

```properties
signaling-host=127.0.0.1
signaling-port=19132
connect-timeout-ms=5000
detect-timeout-ms=10000
idle-timeout-ms=60000
```

The detection timeout is the deadline from TCP activation to protocol selection. The signaling idle timeout applies after routing. Restart to apply changes.

## Uninstall

To uninstall, stop Velocity cleanly, remove the JAR, and restart. On shutdown the plugin restores the initializer if it still owns that slot, closes pending detection and relay connections, and leaves already classified Java sessions to Velocity. Velocity uses an internal initializer hook, so rerun the smoke test on upgrades.

## Build and verify

Run `./gradlew clean build` with JDK 25. The JAR is in `build/libs/`. Automated tests cover fragmented input, Java byte replay, buffer ownership, bidirectional relay and TCP half-close, upstream refusal and idle expiry, PROXY forwarding, and initializer cleanup.

Run `python3 tests/smoke.py 127.0.0.1 25565 --check-rejected-offer` on the host or inside the container. It checks a native Java status response, two NetherNet status requests on one connection, and Geyser's rejection of an unsigned SDP offer. To verify the preserved address on Linux, add `--source 127.0.0.2` and temporarily start Velocity with `-DgeyserNetherNetLogLevel=TRACE` before `-jar`. The Geyser request log should show `127.0.0.2` as the client via the relay. Use a real Bedrock client from outside the container to verify your public UDP path and a complete join.

### Verified versions and scope

Source and live compatibility checks used [Velocity 4.3.2-SNAPSHOT build 51](https://github.com/PaperMC/Velocity/commit/183c59d78e6ba8b736c5a8f467761f744555b95d) and [Geyser 2.12.1 build 1313](https://github.com/GeyserMC/Geyser/commit/1db6e739cbd958285ab96d0f35782de767c2612e). Both IPv4 and IPv6 clients were verified against Geyser's [Cloudburst PROXY decoder](https://github.com/CloudburstMC/Network/blob/9fa29ab411571fd0b0b75ab74c7fe76ac40a8e80/transport-nethernet/src/main/java/org/cloudburstmc/netty/channel/nethernet/signaling/OptionalProxyProtocol.java) over an IPv4 loopback relay.

## License

[MIT](LICENSE), copyright MDK Team. The Velocity injection design references [andylizi/haproxy-detector](https://github.com/andylizi/haproxy-detector/blob/0b1b26735f81bde6dcc6b8bbac585b69aa40ee48/src/main/java/net/andylizi/haproxydetector/velocity/VelocityMain.java). The `1.0.0` JAR in `releases/` is the historical Bukkit build.
