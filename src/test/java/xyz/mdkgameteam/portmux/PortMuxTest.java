package xyz.mdkgameteam.portmux;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.haproxy.HAProxyMessage;
import io.netty.handler.codec.haproxy.HAProxyMessageDecoder;
import io.netty.util.ReferenceCountUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.net.InetSocketAddress;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class PortMuxTest {
    private static final InetAddress LOOPBACK = InetAddress.getLoopbackAddress();
    private static final byte[] REQUEST = ascii("GET /v1/join HTTP/1.1\r\nHost: localhost\r\n\r\n");
    private static final byte[] RESPONSE = ascii("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nOK");

    @Test
    void replaysFragmentedJavaPrefixExactlyOnce() {
        EmbeddedChannel channel = new EmbeddedChannel(new ProtocolDetector(config(19132, 1000), () -> {}));
        ByteBuf first = Unpooled.wrappedBuffer(ascii("G"));
        ByteBuf second = Unpooled.wrappedBuffer(new byte[] {0, 1, 2});
        try {
            assertFalse(channel.writeInbound(first));
            assertTrue(channel.writeInbound(second));
            assertNull(channel.pipeline().get(ProtocolDetector.class));
            ByteBuf replayed = channel.readInbound();
            assertArrayEquals(new byte[] {'G', 0, 1, 2}, bytes(replayed));
            assertNull(channel.readInbound());
        } finally {
            channel.finishAndReleaseAll();
        }
        assertEquals(0, first.refCnt());
        assertEquals(0, second.refCnt());
    }

    @Test
    void javaChannelSurvivesDetectionDeadlineAfterActiveInitializer() {
        EmbeddedChannel channel = new EmbeddedChannel();
        channel.freezeTime();
        try {
            // Accepted sockets can already report active when the initializer installs the detector.
            channel.pipeline().addLast(new ProtocolDetector(config(19132, 100), () -> {}));
            channel.pipeline().fireChannelActive();

            byte[] handshake = {2, 0, 1};
            assertTrue(channel.writeInbound(Unpooled.wrappedBuffer(handshake)));
            assertArrayEquals(handshake, bytes(channel.readInbound()));
            channel.advanceTimeBy(101, TimeUnit.MILLISECONDS);
            channel.runScheduledPendingTasks();

            assertTrue(channel.isActive(), "Detection timeout closed a classified Java connection");
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void closesIncompletePrefixAndReleasesBufferOnDeadline() {
        EmbeddedChannel channel = new EmbeddedChannel(new ProtocolDetector(config(19132, 100), () -> {}));
        ByteBuf buffer = Unpooled.wrappedBuffer(ascii("POS"));
        assertFalse(channel.writeInbound(buffer));
        channel.advanceTimeBy(100, TimeUnit.MILLISECONDS);
        channel.runScheduledPendingTasks();
        assertFalse(channel.isOpen());
        assertNull(channel.readInbound());
        channel.finishAndReleaseAll();
        assertEquals(0, buffer.refCnt());
    }

    @Test
    void relaysFragmentedHttpAndUsesSocketAddress() throws Exception {
        assertRelay(false);
    }

    @Test
    void relaysFragmentedHttpWithTrustedInboundProxyAddress() throws Exception {
        assertRelay(true);
    }

    private void assertRelay(boolean inboundProxy) throws Exception {
        byte[] body = new byte[2 * 1024 * 1024];
        Arrays.fill(body, (byte) 'H');
        try (ServerSocket target = new ServerSocket(0, 1, LOOPBACK);
             Listener listener = new Listener(config(target.getLocalPort(), 4000), inboundProxy);
             Socket client = listener.connect()) {
            if (inboundProxy) {
                client.getOutputStream().write(ascii("PROXY TCP4 192.0.2.1 192.0.2.2 4321 25565\r\n"));
            }
            // Force the first fragment through the real socket before completing the method.
            client.getOutputStream().write(REQUEST, 0, 2);
            target.setSoTimeout(150);
            assertThrows(java.net.SocketTimeoutException.class, target::accept);
            client.getOutputStream().write(REQUEST, 2, REQUEST.length - 2);
            client.shutdownOutput();
            target.setSoTimeout(3000);
            try (Socket upstream = target.accept()) {
                upstream.setSoTimeout(3000);
                String expected = inboundProxy ? "PROXY TCP4 192.0.2.1 192.0.2.2 4321 25565\r\n"
                        : ProtocolDetector.socketProxyLine((InetSocketAddress) client.getLocalSocketAddress(),
                                (InetSocketAddress) client.getRemoteSocketAddress());
                assertArrayEquals(ascii(expected), upstream.getInputStream().readNBytes(expected.length()));
                assertArrayEquals(REQUEST, upstream.getInputStream().readNBytes(REQUEST.length));
                assertEquals(-1, upstream.getInputStream().read());

                CompletableFuture<Void> writer = CompletableFuture.runAsync(() -> {
                    try {
                        upstream.getOutputStream().write(RESPONSE);
                        upstream.getOutputStream().write(body);
                        upstream.shutdownOutput();
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                });
                assertArrayEquals(RESPONSE, client.getInputStream().readNBytes(RESPONSE.length));
                assertArrayEquals(body, client.getInputStream().readNBytes(body.length));
                assertEquals(-1, client.getInputStream().read());
                writer.get(3, TimeUnit.SECONDS);
            }
        }
    }

    @Test
    void closesClientWhenUpstreamRefusesConnection() throws Exception {
        int port;
        try (ServerSocket unused = new ServerSocket(0, 1, LOOPBACK)) {
            port = unused.getLocalPort();
        }
        try (Listener listener = new Listener(config(port, 2000), false);
             Socket client = listener.connect()) {
            client.getOutputStream().write(REQUEST);
            assertEquals(-1, client.getInputStream().read());
        }
    }

    @Test
    void closesBothSocketsOnRelayIdleTimeout() throws Exception {
        try (ServerSocket target = new ServerSocket(0, 1, LOOPBACK);
             Listener listener = new Listener(
                     new MuxConfig(new InetSocketAddress(LOOPBACK, target.getLocalPort()), 1000, 2000, 300), false);
             Socket client = listener.connect()) {
            client.getOutputStream().write(REQUEST);
            target.setSoTimeout(3000);
            try (Socket upstream = target.accept()) {
                upstream.setSoTimeout(3000);
                assertEquals(-1, client.getInputStream().read());
                assertTrue(upstream.getInputStream().readAllBytes().length > REQUEST.length);
            }
        }
    }

    @Test
    void formatsIpv6ProxyV1Header() throws Exception {
        String line = ProtocolDetector.socketProxyLine(new InetSocketAddress("2001:db8::1", 1234),
                new InetSocketAddress("2001:db8::2", 25565));
        EmbeddedChannel channel = new EmbeddedChannel(new HAProxyMessageDecoder());
        try {
            assertTrue(channel.writeInbound(Unpooled.wrappedBuffer(ascii(line))));
            HAProxyMessage header = channel.readInbound();
            try {
                assertEquals("TCP6", header.proxiedProtocol().name());
                assertEquals(InetAddress.getByName("2001:db8::1"), InetAddress.getByName(header.sourceAddress()));
                assertEquals(1234, header.sourcePort());
                assertEquals(25565, header.destinationPort());
            } finally {
                header.release();
            }
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void shutdownRestoresInitializerAndClosesOnlyMuxChannels() throws Exception {
        FakeProxy proxy = new FakeProxy();
        ChannelInitializer<Channel> original = proxy.cm.holder.get();
        VelocityInjection wrapper = VelocityInjection.install(proxy, config(19132, 5000));
        EmbeddedChannel undecided = new EmbeddedChannel(wrapper);
        EmbeddedChannel java = new EmbeddedChannel(wrapper);
        try {
            assertTrue(java.writeInbound(Unpooled.wrappedBuffer(new byte[] {2, 0, 1})));
            assertArrayEquals(new byte[] {2, 0, 1}, bytes(java.readInbound()));
            wrapper.close();

            assertSame(original, proxy.cm.holder.get());
            assertFalse(undecided.isOpen());
            assertTrue(java.isOpen());
            EmbeddedChannel alreadyBound = new EmbeddedChannel(wrapper);
            try {
                assertNull(alreadyBound.pipeline().get(ProtocolDetector.class));
                assertNotNull(alreadyBound.pipeline().get("frame-decoder"));
            } finally {
                alreadyBound.finishAndReleaseAll();
            }
        } finally {
            undecided.finishAndReleaseAll();
            java.finishAndReleaseAll();
            wrapper.close();
        }
    }

    @Test
    void shutdownLeavesLaterInitializerInPlace() throws Exception {
        FakeProxy proxy = new FakeProxy();
        VelocityInjection wrapper = VelocityInjection.install(proxy, config(19132, 5000));
        var laterInitializer = new FakeHolder().get();
        proxy.cm.holder.set(laterInitializer);
        wrapper.close();
        assertSame(laterInitializer, proxy.cm.holder.get());
    }

    public static final class FakeProxy {
        private final FakeManager cm = new FakeManager();
    }

    public static final class FakeManager {
        private final FakeHolder holder = new FakeHolder();

        public FakeHolder getServerChannelInitializer() {
            return holder;
        }
    }

    public static final class FakeHolder {
        private ChannelInitializer<Channel> initializer = new ChannelInitializer<>() {
            @Override
            protected void initChannel(Channel channel) {
                channel.pipeline().addLast("legacy-ping-decoder", new ChannelInboundHandlerAdapter());
                channel.pipeline().addLast("frame-decoder", new ChannelInboundHandlerAdapter());
            }
        };

        public ChannelInitializer<Channel> get() {
            return initializer;
        }

        public void set(ChannelInitializer<Channel> initializer) {
            this.initializer = initializer;
        }
    }

    private static MuxConfig config(int port, int detectTimeout) {
        return new MuxConfig(new InetSocketAddress(LOOPBACK, port), 1000, detectTimeout, 5000);
    }

    private static byte[] ascii(String value) {
        return value.getBytes(StandardCharsets.US_ASCII);
    }

    private static byte[] bytes(ByteBuf buffer) {
        try {
            byte[] contents = new byte[buffer.readableBytes()];
            buffer.readBytes(contents);
            return contents;
        } finally {
            buffer.release();
        }
    }

    private static final class Listener implements AutoCloseable {
        private final MultiThreadIoEventLoopGroup group = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        private final Channel server;

        Listener(MuxConfig config, boolean inboundProxy) {
            server = new ServerBootstrap().group(group).channel(NioServerSocketChannel.class)
                    .childHandler(new ChannelInitializer<Channel>() {
                        @Override
                        protected void initChannel(Channel channel) {
                            if (inboundProxy) {
                                channel.pipeline().addLast(new HAProxyMessageDecoder());
                            }
                            channel.pipeline().addLast(new ProtocolDetector(config, () -> {}));
                            channel.pipeline().addLast(new ChannelInboundHandlerAdapter() {
                                @Override
                                public void channelRead(ChannelHandlerContext ctx, Object msg) {
                                    ReferenceCountUtil.release(msg);
                                    if (!(msg instanceof HAProxyMessage)) {
                                        ctx.close();
                                    }
                                }
                            });
                        }
                    }).bind(new InetSocketAddress(LOOPBACK, 0)).syncUninterruptibly().channel();
        }

        Socket connect() throws Exception {
            Socket socket = new Socket();
            socket.connect(server.localAddress(), 3000);
            socket.setSoTimeout(3000);
            return socket;
        }

        @Override
        public void close() {
            server.close().syncUninterruptibly();
            group.shutdownGracefully(0, 2, TimeUnit.SECONDS).syncUninterruptibly();
        }
    }
}
