package xyz.mdkgameteam.portmux;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

record MuxConfig(InetSocketAddress target, int connectTimeoutMillis, int detectTimeoutMillis,
                 int idleTimeoutMillis) {
    static MuxConfig load(Path directory) throws IOException {
        Files.createDirectories(directory);
        Path path = directory.resolve("config.properties");
        if (Files.notExists(path)) {
            Files.writeString(path, """
                    signaling-host=127.0.0.1
                    signaling-port=19132
                    connect-timeout-ms=5000
                    detect-timeout-ms=10000
                    idle-timeout-ms=60000
                    """);
        }
        Properties properties = new Properties();
        try (var reader = Files.newBufferedReader(path)) {
            properties.load(reader);
        }
        String host = properties.getProperty("signaling-host", "127.0.0.1").strip();
        if (host.isEmpty()) {
            throw new IllegalArgumentException("signaling-host must not be empty");
        }
        // Resolve at startup, outside the Netty event loop.
        InetAddress address = InetAddress.getByName(host);
        if (address.isAnyLocalAddress() || address.isMulticastAddress()) {
            throw new IllegalArgumentException("signaling-host must be a unicast destination");
        }
        int port = number(properties, "signaling-port", 19132, 65535);
        return new MuxConfig(new InetSocketAddress(address, port),
                number(properties, "connect-timeout-ms", 5000, Integer.MAX_VALUE),
                number(properties, "detect-timeout-ms", 10000, Integer.MAX_VALUE),
                number(properties, "idle-timeout-ms", 60000, Integer.MAX_VALUE));
    }

    private static int number(Properties properties, String key, int fallback, int max) {
        int value = Integer.parseInt(properties.getProperty(key, Integer.toString(fallback)).strip());
        if (value < 1 || value > max) {
            throw new IllegalArgumentException(key + " must be between 1 and " + max);
        }
        return value;
    }
}
