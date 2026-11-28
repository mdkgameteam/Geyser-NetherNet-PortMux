package xyz.mdkgameteam.portmux;

import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelOption;
import io.netty.channel.socket.ChannelInputShutdownEvent;
import io.netty.channel.socket.DuplexChannel;
import io.netty.handler.timeout.IdleStateEvent;
import io.netty.handler.timeout.IdleStateHandler;
import io.netty.util.ReferenceCountUtil;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.TimeUnit;

final class SignalRelay {
    private static final int MAX_PENDING_BYTES = 1024 * 1024;

    private final Queue<ByteBuf> pending = new ArrayDeque<>();
    private final Leg client = new Leg();
    private final Leg upstream = new Leg();
    private Channel upstreamChannel;
    private int pendingBytes;
    private boolean connected;
    private boolean closed;

    static void install(ChannelHandlerContext detector, MuxConfig config, String proxyLine) {
        var relay = new SignalRelay();
        Channel channel = detector.channel();
        channel.config().setAutoRead(false);
        channel.config().setOption(ChannelOption.ALLOW_HALF_CLOSURE, true);
        var pipeline = detector.pipeline();
        if (pipeline.get("read-timeout") != null) {
            pipeline.remove("read-timeout");
        }
        pipeline.addAfter(detector.name(), "mdk-portmux-idle", idle(config));
        pipeline.addAfter("mdk-portmux-idle", "mdk-portmux-relay", relay.client);
        var local = (InetSocketAddress) channel.localAddress();
        if (local.getPort() == config.target().getPort()
                && (local.getAddress().equals(config.target().getAddress())
                    || config.target().getAddress().isLoopbackAddress())) {
            relay.close();
            return;
        }
        relay.connect(config, proxyLine);
    }

    private static IdleStateHandler idle(MuxConfig config) {
        return new IdleStateHandler(0, 0, config.idleTimeoutMillis(), TimeUnit.MILLISECONDS);
    }

    private void connect(MuxConfig config, String proxyLine) {
        Channel channel = client.context.channel();
        try {
            // Use the same transport and event loop as the accepted socket.
            var future = new Bootstrap()
                    .group(channel.eventLoop())
                    .channel(channel.getClass())
                    .option(ChannelOption.AUTO_READ, false)
                    .option(ChannelOption.ALLOW_HALF_CLOSURE, true)
                    .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, config.connectTimeoutMillis())
                    .handler(upstream)
                    .connect(config.target());
            upstreamChannel = future.channel();
            future.addListener((ChannelFutureListener) result -> {
                if (closed || !result.isSuccess()) {
                    close();
                    return;
                }
                upstreamChannel.pipeline().addBefore(upstream.context.name(), "mdk-portmux-idle", idle(config));
                connected = true;
                upstream.write(Unpooled.copiedBuffer(proxyLine, StandardCharsets.US_ASCII));
                while (!pending.isEmpty()) {
                    upstream.write(pending.remove());
                }
                pendingBytes = 0;
                upstream.context.flush();
                if (client.inputClosed) {
                    upstream.shutdownOutput();
                }
                client.updateReads(upstream);
                upstream.updateReads(client);
            });
        } catch (RuntimeException e) {
            close();
        }
    }

    private void close() {
        if (closed) {
            return;
        }
        closed = true;
        while (!pending.isEmpty()) {
            pending.remove().release();
        }
        client.context.close();
        if (upstreamChannel != null) {
            upstreamChannel.close();
        }
    }

    private final class Leg extends ChannelInboundHandlerAdapter {
        private ChannelHandlerContext context;
        private boolean inputClosed;
        private boolean outputClosed;

        private Leg peer() {
            return this == client ? upstream : client;
        }

        @Override
        public void handlerAdded(ChannelHandlerContext ctx) {
            context = ctx;
        }

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object message) {
            if (closed || !(message instanceof ByteBuf bytes)) {
                ReferenceCountUtil.release(message);
                return;
            }
            if (connected) {
                peer().write(bytes);
            } else if (bytes.readableBytes() <= MAX_PENDING_BYTES - pendingBytes) {
                pendingBytes += bytes.readableBytes();
                pending.add(bytes);
            } else {
                bytes.release();
                close();
            }
        }

        private void write(ByteBuf bytes) {
            // Writing from the relay context bypasses Velocity's outbound Minecraft encoders.
            context.write(bytes).addListener(future -> {
                if (!future.isSuccess()) {
                    close();
                }
            });
        }

        @Override
        public void channelReadComplete(ChannelHandlerContext ctx) {
            if (connected && !closed) {
                peer().context.flush();
            }
        }

        @Override
        public void channelWritabilityChanged(ChannelHandlerContext ctx) {
            if (connected && !closed) {
                peer().updateReads(this);
            }
        }

        private void updateReads(Leg destination) {
            if (!closed && !inputClosed) {
                context.channel().config().setAutoRead(destination.context.channel().isWritable());
            }
        }

        @Override
        public void userEventTriggered(ChannelHandlerContext ctx, Object event) {
            if (event instanceof IdleStateEvent) {
                close();
            } else if (event == ChannelInputShutdownEvent.INSTANCE) {
                inputClosed = true;
                ctx.channel().config().setAutoRead(false);
                if (connected && !closed) {
                    peer().shutdownOutput();
                }
            } else {
                ctx.fireUserEventTriggered(event);
            }
        }

        private void shutdownOutput() {
            context.writeAndFlush(Unpooled.EMPTY_BUFFER).addListener(flushed -> {
                if (!flushed.isSuccess()) {
                    close();
                    return;
                }
                ((DuplexChannel) context.channel()).shutdownOutput().addListener(shutdown -> {
                    outputClosed = true;
                    if (!shutdown.isSuccess() || peer().outputClosed) {
                        close();
                    }
                });
            });
        }

        @Override
        public void channelInactive(ChannelHandlerContext ctx) {
            close();
            ctx.fireChannelInactive();
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            close();
        }
    }
}
