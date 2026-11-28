package xyz.mdkgameteam.portmux;

import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;

import java.lang.reflect.Method;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

final class VelocityInjection extends ChannelInitializer<Channel> implements AutoCloseable {
    private final Object holder;
    private final Method get;
    private final Method set;
    private final Method initialize;
    private final ChannelInitializer<?> original;
    private final MuxConfig config;
    private final Set<Channel> channels = ConcurrentHashMap.newKeySet();
    private volatile boolean enabled = true;

    private VelocityInjection(Object holder, MuxConfig config) throws ReflectiveOperationException {
        this.holder = holder;
        this.config = config;
        get = holder.getClass().getMethod("get");
        set = holder.getClass().getMethod("set", ChannelInitializer.class);
        original = (ChannelInitializer<?>) get.invoke(holder);
        initialize = ChannelInitializer.class.getDeclaredMethod("initChannel", Channel.class);
        initialize.setAccessible(true);
    }

    static VelocityInjection install(Object proxy, MuxConfig config) throws ReflectiveOperationException {
        var managerField = proxy.getClass().getDeclaredField("cm");
        managerField.setAccessible(true);
        Object manager = managerField.get(proxy);
        Object holder = manager.getClass().getMethod("getServerChannelInitializer").invoke(manager);
        VelocityInjection wrapper = new VelocityInjection(holder, config);
        wrapper.set.invoke(holder, wrapper);
        return wrapper;
    }

    @Override
    protected void initChannel(Channel channel) throws Exception {
        initialize.invoke(original, channel);
        if (!enabled || channel.pipeline().get("legacy-ping-decoder") == null
                || channel.pipeline().get("frame-decoder") == null) {
            return;
        }
        channels.add(channel);
        channel.closeFuture().addListener(future -> channels.remove(channel));
        if (!enabled) {
            channel.close();
            return;
        }
        // After a configured inbound PROXY decoder, before legacy and VarInt framing.
        channel.pipeline().addBefore("legacy-ping-decoder", "mdk-portmux",
                new ProtocolDetector(config, () -> channels.remove(channel)));
    }

    @Override
    public void close() throws ReflectiveOperationException {
        enabled = false;
        try {
            if (get.invoke(holder) == this) {
                set.invoke(holder, original);
            }
        } finally {
            // Already-bound listeners can retain the wrapper. The disabled wrapper only delegates.
            channels.forEach(Channel::close);
            channels.clear();
        }
    }
}
