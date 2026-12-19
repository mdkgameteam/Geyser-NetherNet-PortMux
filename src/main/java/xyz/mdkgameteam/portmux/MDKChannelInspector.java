package xyz.mdkgameteam.portmux;

import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.ChannelPipeline;
import io.netty.handler.codec.ByteToMessageDecoder;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

public class MDKChannelInspector extends ByteToMessageDecoder {
    private final String geyserHost;
    private final int geyserPort;
    private final int connectTimeoutMs;
    private final boolean haproxyEnabled;
    private final boolean detectHttp;
    private final boolean detectTls;
    private final boolean debug;
    private final Logger logger;

    public MDKChannelInspector(
            String geyserHost,
            int geyserPort,
            int connectTimeoutMs,
            boolean haproxyEnabled,
            boolean detectHttp,
            boolean detectTls,
            boolean debug,
            Logger logger
    ) {
        this.geyserHost = geyserHost;
        this.geyserPort = geyserPort;
        this.connectTimeoutMs = connectTimeoutMs;
        this.haproxyEnabled = haproxyEnabled;
        this.detectHttp = detectHttp;
        this.detectTls = detectTls;
        this.debug = debug;
        this.logger = logger;
    }

    @Override
    protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) {
        int readable = in.readableBytes();
        if (readable < 1) {
            return;
        }

        int idx = in.readerIndex();
        int u0 = in.getUnsignedByte(idx);

        // Legacy Minecraft Java ping (0xFE) can be only 1 byte — pass through immediately
        if (u0 == 0xFE) {
            if (debug) {
                logger.info("[Java] Legacy ping 0xFE detectado desde " + ctx.channel().remoteAddress());
            }
            out.add(in.readBytes(readable));
            ctx.pipeline().remove(this);
            return;
        }

        if (readable < 4) {
            return; // Wait for at least 4 bytes to identify protocol
        }

        int u1 = in.getUnsignedByte(idx + 1);
        int u2 = in.getUnsignedByte(idx + 2);
        int u3 = in.getUnsignedByte(idx + 3);

        boolean isHttp = detectHttp && isHttpPrefix(u0, u1, u2, u3);
        boolean isTls = detectTls && isTlsClientHello(u0, u1, u2);

        if (isHttp || isTls) {
            Channel clientChannel = ctx.channel();
            // Copy and drain initial bytes BEFORE removing this handler so Netty cannot release/replay them
            ByteBuf initialPayload = in.readBytes(readable);

            if (debug) {
                logger.info("[Bedrock/" + (isTls ? "TLS" : "HTTP") + "] Redirigiendo "
                        + clientChannel.remoteAddress() + " -> " + geyserHost + ":" + geyserPort);
            }

            clientChannel.config().setAutoRead(false);
            cleanAllOtherHandlers(ctx.pipeline(), this);
            ctx.pipeline().remove(this);

            try {
                Bootstrap b = new Bootstrap();
                b.group(clientChannel.eventLoop())
                        .channel(clientChannel.getClass())
                        .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, connectTimeoutMs)
                        .handler(new ChannelInitializer<Channel>() {
                            @Override
                            protected void initChannel(Channel geyserCh) {
                                geyserCh.pipeline().addLast("mdk-relay-to-client", new NettyRelayHandler(clientChannel));
                            }
                        });

                b.connect(geyserHost, geyserPort).addListener((ChannelFutureListener) f -> {
                    if (f.isSuccess()) {
                        Channel geyserCh = f.channel();
                        if (!clientChannel.isActive()) {
                            initialPayload.release();
                            geyserCh.close();
                            return;
                        }

                        clientChannel.pipeline().addLast("mdk-relay-to-geyser", new NettyRelayHandler(geyserCh));

                        if (haproxyEnabled) {
                            String header = buildProxyHeader(clientChannel.remoteAddress(), clientChannel.localAddress());
                            byte[] headerBytes = header.getBytes(StandardCharsets.US_ASCII);
                            ByteBuf proxyBuf = geyserCh.alloc().buffer(headerBytes.length);
                            proxyBuf.writeBytes(headerBytes);
                            geyserCh.write(proxyBuf);
                        }

                        geyserCh.writeAndFlush(initialPayload).addListener(ChannelFutureListener.CLOSE_ON_FAILURE);
                        clientChannel.config().setAutoRead(true);
                    } else {
                        initialPayload.release();
                        if (debug && f.cause() != null) {
                            logger.warning("No se pudo conectar a Geyser (" + geyserHost + ":" + geyserPort + "): "
                                    + f.cause().getMessage());
                        }
                        clientChannel.close();
                    }
                });
            } catch (Throwable t) {
                initialPayload.release();
                logger.warning("Error iniciando conexion a Geyser: " + t.getMessage());
                clientChannel.close();
            }
        } else {
            // Minecraft Java traffic: emit initial bytes BEFORE removing this decoder
            if (debug) {
                logger.info("[Java] Trafico passthrough desde " + ctx.channel().remoteAddress());
            }
            out.add(in.readBytes(readable));
            ctx.pipeline().remove(this);
        }
    }

    static boolean isHttpPrefix(int u0, int u1, int u2, int u3) {
        return (u0 == 'G' && u1 == 'E' && u2 == 'T' && u3 == ' ')
                || (u0 == 'P' && u1 == 'O' && u2 == 'S' && u3 == 'T')
                || (u0 == 'O' && u1 == 'P' && u2 == 'T' && u3 == 'I')
                || (u0 == 'H' && u1 == 'E' && u2 == 'A' && u3 == 'D')
                || (u0 == 'P' && u1 == 'U' && u2 == 'T' && u3 == ' ')
                || (u0 == 'D' && u1 == 'E' && u2 == 'L' && u3 == 'E');
    }

    static boolean isTlsClientHello(int u0, int u1, int u2) {
        // TLS handshake record (0x16), major version 0x03, minor version 0x00..0x04
        return u0 == 0x16 && u1 == 0x03 && u2 >= 0x00 && u2 <= 0x04;
    }

    static String buildProxyHeader(SocketAddress remote, SocketAddress local) {
        try {
            if (!(remote instanceof InetSocketAddress rem) || !(local instanceof InetSocketAddress loc)) {
                return "PROXY UNKNOWN\r\n";
            }
            InetAddress remAddr = rem.getAddress();
            InetAddress locAddr = loc.getAddress();
            if (remAddr == null) {
                return "PROXY UNKNOWN\r\n";
            }

            InetAddress unwrappedRem = unwrapIpv4Mapped(remAddr);
            InetAddress unwrappedLoc = locAddr != null ? unwrapIpv4Mapped(locAddr) : null;

            boolean isIpv6 = unwrappedRem instanceof Inet6Address;
            String proto;
            String srcIp = stripScope(unwrappedRem.getHostAddress());
            String dstIp;

            if (isIpv6) {
                proto = "TCP6";
                if (unwrappedLoc instanceof Inet6Address) {
                    dstIp = stripScope(unwrappedLoc.getHostAddress());
                } else {
                    dstIp = "::1";
                }
            } else if (unwrappedRem instanceof Inet4Address) {
                proto = "TCP4";
                if (unwrappedLoc instanceof Inet4Address) {
                    dstIp = stripScope(unwrappedLoc.getHostAddress());
                } else {
                    dstIp = "127.0.0.1";
                }
            } else {
                return "PROXY UNKNOWN\r\n";
            }

            return "PROXY " + proto + " " + srcIp + " " + dstIp + " " + rem.getPort() + " " + loc.getPort() + "\r\n";
        } catch (Exception ignored) {
            return "PROXY UNKNOWN\r\n";
        }
    }

    private static InetAddress unwrapIpv4Mapped(InetAddress addr) {
        byte[] bytes = addr.getAddress();
        if (bytes.length == 16) {
            boolean isMapped = true;
            for (int i = 0; i < 10; i++) {
                if (bytes[i] != 0) {
                    isMapped = false;
                    break;
                }
            }
            if (isMapped && bytes[10] == (byte) 0xFF && bytes[11] == (byte) 0xFF) {
                byte[] v4 = new byte[4];
                System.arraycopy(bytes, 12, v4, 0, 4);
                try {
                    return InetAddress.getByAddress(v4);
                } catch (Exception ignored) {
                    return addr;
                }
            }
        }
        return addr;
    }

    private static String stripScope(String ip) {
        int pct = ip.indexOf('%');
        return pct != -1 ? ip.substring(0, pct) : ip;
    }

    private static void cleanAllOtherHandlers(ChannelPipeline p, ChannelHandler self) {
        List<String> names = new ArrayList<>(p.names());
        for (String name : names) {
            ChannelHandler h = p.get(name);
            if (h != null && h != self) {
                try {
                    p.remove(name);
                } catch (Exception ignored) {
                }
            }
        }
    }
}
