package xyz.mdkgameteam.portmux;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.ByteToMessageDecoder;
import io.netty.handler.codec.haproxy.HAProxyCommand;
import io.netty.handler.codec.haproxy.HAProxyMessage;
import io.netty.handler.codec.haproxy.HAProxyProxiedProtocol;
import io.netty.util.concurrent.ScheduledFuture;

import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.TimeUnit;

final class ProtocolDetector extends ByteToMessageDecoder {
    private static final String[] METHODS = {"GET ", "POST ", "OPTIONS ", "HEAD "};

    private final MuxConfig config;
    private final Runnable nativeConnection;
    private ScheduledFuture<?> timeout;
    private String proxyLine;

    ProtocolDetector(MuxConfig config, Runnable nativeConnection) {
        this.config = config;
        this.nativeConnection = nativeConnection;
    }

    @Override
    public void handlerAdded(ChannelHandlerContext ctx) {
        if (ctx.channel().isActive()) {
            scheduleTimeout(ctx);
        }
    }

    @Override
    public void channelActive(ChannelHandlerContext ctx) {
        scheduleTimeout(ctx);
        ctx.fireChannelActive();
    }

    private void scheduleTimeout(ChannelHandlerContext ctx) {
        // An accepted socket can be active before Netty fires channelActive.
        if (timeout == null) {
            timeout = ctx.executor().schedule(() -> ctx.close(), config.detectTimeoutMillis(), TimeUnit.MILLISECONDS);
        }
    }

    @Override
    protected void handlerRemoved0(ChannelHandlerContext ctx) {
        if (timeout != null) {
            timeout.cancel(false);
        }
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object message) throws Exception {
        if (message instanceof HAProxyMessage proxy && proxy.command() == HAProxyCommand.PROXY
                && (proxy.proxiedProtocol() == HAProxyProxiedProtocol.TCP4
                    || proxy.proxiedProtocol() == HAProxyProxiedProtocol.TCP6)) {
            proxyLine = proxyLine(proxy.proxiedProtocol().name(), proxy.sourceAddress(),
                    proxy.destinationAddress(), proxy.sourcePort(), proxy.destinationPort());
        }
        super.channelRead(ctx, message);
    }

    @Override
    protected void decode(ChannelHandlerContext ctx, ByteBuf buffer, List<Object> out) {
        if (!ctx.channel().isActive()) {
            buffer.skipBytes(buffer.readableBytes());
            return;
        }
        boolean partial = false;
        for (String method : METHODS) {
            int length = Math.min(method.length(), buffer.readableBytes());
            int index = 0;
            while (index < length && buffer.getUnsignedByte(buffer.readerIndex() + index) == method.charAt(index)) {
                index++;
            }
            if (index == method.length()) {
                String header = proxyLine == null ? socketProxyLine(
                        (InetSocketAddress) ctx.channel().remoteAddress(),
                        (InetSocketAddress) ctx.channel().localAddress()) : proxyLine;
                SignalRelay.install(ctx, config, header);
                // Netty forwards the decoder's unread cumulation to the newly installed relay.
                ctx.pipeline().remove(this);
                return;
            }
            partial |= index == length;
        }
        if (!partial) {
            nativeConnection.run();
            ctx.pipeline().remove(this);
        }
    }

    static String socketProxyLine(InetSocketAddress source, InetSocketAddress destination) {
        String protocol = source.getAddress().getAddress().length == 16 ? "TCP6" : "TCP4";
        return proxyLine(protocol, source.getAddress().getHostAddress(), destination.getAddress().getHostAddress(),
                source.getPort(), destination.getPort());
    }

    private static String proxyLine(String protocol, String source, String destination, int sourcePort,
                                    int destinationPort) {
        return "PROXY " + protocol + " " + source.split("%", 2)[0] + " " + destination.split("%", 2)[0]
                + " " + sourcePort + " " + destinationPort + "\r\n";
    }
}
