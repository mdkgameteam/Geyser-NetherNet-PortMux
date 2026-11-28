package xyz.mdkgameteam.portmux;

import com.google.inject.Inject;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyPreShutdownEvent;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ProxyServer;
import org.slf4j.Logger;

import java.nio.file.Path;

public final class MDKPortMuxPlugin {
    private final ProxyServer proxy;
    private final Logger logger;
    private final Path directory;
    private VelocityInjection injection;

    @Inject
    public MDKPortMuxPlugin(ProxyServer proxy, Logger logger, @DataDirectory Path directory) {
        this.proxy = proxy;
        this.logger = logger;
        this.directory = directory;
    }

    @Subscribe(priority = Short.MIN_VALUE)
    public void initialize(ProxyInitializeEvent event) {
        try {
            MuxConfig config = MuxConfig.load(directory);
            injection = VelocityInjection.install(proxy, config);
            logger.info("Forwarding NetherNet HTTP signaling to {}", config.target());
        } catch (Exception e) {
            logger.error("Could not enable MDKPortMux", e);
        }
    }

    @Subscribe
    public void shutdown(ProxyPreShutdownEvent event) {
        if (injection != null) {
            try {
                injection.close();
            } catch (ReflectiveOperationException e) {
                logger.error("Could not restore the Velocity channel initializer", e);
            }
            injection = null;
        }
    }
}
