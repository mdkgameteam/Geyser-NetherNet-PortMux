package xyz.mdkgameteam.portmux;

import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.logging.Level;

public class MDKPortMuxPlugin extends JavaPlugin implements CommandExecutor, TabCompleter {
    private static final String ACCEPTOR_HANDLER_NAME = "mdk-port-mux-acceptor";
    private static final String INSPECTOR_HANDLER_NAME = "mdk-port-mux-inspector";
    private static final int MAX_RETRIES = 15;
    private static final int MAX_GEYSER_CONFIG_RETRIES = 6;

    private final List<Channel> injectedChannels = new ArrayList<>();
    private int retryCount = 0;
    private int geyserConfigRetries = 0;
    private boolean configLoaded = false;
    private boolean patchedBeforeGeyserLoad = false;
    private boolean ipv6Available = false;

    private String geyserHost = "127.0.0.1";
    private int configuredGeyserPort = 0;
    private volatile int geyserPort = 19132;
    private int connectTimeoutMs = 3000;
    private boolean haproxyEnabled = true;
    private boolean detectHttp = true;
    private boolean detectTls = true;
    private boolean debug = false;

    private boolean autoConfigureGeyser = true;
    private boolean dualStack = false;
    private boolean autoFloodgate = true;
    private List<String> managedAdvertiseAddresses = new ArrayList<>();
    private List<String> configuredAdvertiseAddresses = List.of();

    @Override
    public void onLoad() {
        loadPluginConfig();
        ipv6Available = canBindIpv6Any();

        int javaPort = Bukkit.getPort();
        geyserPort = resolveDefaultGeyserPort(javaPort);

        if (autoConfigureGeyser) {
            Path geyserConfig = getGeyserConfigPath();
            if (Files.isRegularFile(geyserConfig)) {
                // Runs BEFORE Geyser-Spigot.onLoad() reads config.yml into memory!
                GeyserConfigPatcher.AdvertiseMode mode = managedAdvertiseAddresses.isEmpty()
                        ? GeyserConfigPatcher.AdvertiseMode.PRESERVE
                        : GeyserConfigPatcher.AdvertiseMode.SET_LIST;
                autoConfigureGeyserConfig(geyserConfig, false, mode, managedAdvertiseAddresses);
                patchedBeforeGeyserLoad = true;
            }
        }
    }

    @Override
    public void onEnable() {
        if (!configLoaded) {
            loadPluginConfig();
            ipv6Available = canBindIpv6Any();
            geyserPort = resolveDefaultGeyserPort(Bukkit.getPort());
        }

        PluginCommand cmd = getCommand("mdkportmux");
        if (cmd != null) {
            cmd.setExecutor(this);
            cmd.setTabCompleter(this);
        }

        getLogger().info("Inicializando MDKPortMux v" + getDescription().getVersion()
                + " (Multiplexor Dual-Stack Java/Bedrock)...");

        if (dualStack && !ipv6Available) {
            getLogger().warning("[Dual-Stack] IPv6 no esta disponible en este host; usando 0.0.0.0 (solo IPv4).");
        }

        if (autoConfigureGeyser && !patchedBeforeGeyserLoad) {
            Path geyserConfig = getGeyserConfigPath();
            if (Files.isRegularFile(geyserConfig)) {
                // Geyser-Spigot.onLoad() just generated AND loaded default config into memory
                GeyserConfigPatcher.AdvertiseMode mode = managedAdvertiseAddresses.isEmpty()
                        ? GeyserConfigPatcher.AdvertiseMode.PRESERVE
                        : GeyserConfigPatcher.AdvertiseMode.SET_LIST;
                autoConfigureGeyserConfig(geyserConfig, true, mode, managedAdvertiseAddresses);
            } else {
                Bukkit.getScheduler().runTaskLater(this, this::waitAndPatchGeyserConfig, 40L);
            }
        }

        // Wait 1 tick to ensure ServerConnection has finished binding listening sockets
        Bukkit.getScheduler().runTask(this, this::inject);
    }

    @Override
    public void onDisable() {
        int removed = 0;
        for (Channel ch : injectedChannels) {
            if (ch != null && ch.pipeline().get(ACCEPTOR_HANDLER_NAME) != null) {
                try {
                    ch.pipeline().remove(ACCEPTOR_HANDLER_NAME);
                    removed++;
                } catch (Exception e) {
                    getLogger().log(Level.WARNING, "No se pudo desinyectar handler de canal: " + e.getMessage(), e);
                }
            }
        }
        injectedChannels.clear();
        if (removed > 0) {
            getLogger().info("MDKPortMux desinyectado limpiamente de " + removed + " canal(es).");
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (sender instanceof Player && !sender.hasPermission("mdkportmux.admin")) {
            sender.sendMessage("§cNo tienes permiso para usar este comando.");
            return true;
        }

        if (args.length == 0 || "help".equalsIgnoreCase(args[0])) {
            sendUsage(sender, label);
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        int javaPort = Bukkit.getPort();

        switch (sub) {
            case "status" -> {
                boolean effectiveDualStack = dualStack && ipv6Available;
                List<String> current = readLiveAdvertiseList();
                sender.sendMessage("§6=== MDKPortMux v" + getDescription().getVersion() + " ===");
                sender.sendMessage("§ePuerto Java/WebRTC: §f" + javaPort);
                sender.sendMessage("§ePuerto interno Geyser: §f" + geyserHost + ":" + geyserPort);
                sender.sendMessage("§eDual-Stack (::): §f" + (effectiveDualStack ? "activado (::)" : "0.0.0.0 (por defecto)"));
                sender.sendMessage("§eHAProxy: §f" + haproxyEnabled + " | HTTP: " + detectHttp + " | TLS: " + detectTls + " | Debug: " + debug);
                sendAdvertiseList(sender, current, label);
                return true;
            }
            case "list", "ips", "ls" -> {
                List<String> current = readLiveAdvertiseList();
                sendAdvertiseList(sender, current, label);
                return true;
            }
            case "add", "addip" -> {
                if (args.length < 2) {
                    sender.sendMessage("§cUso: /" + label + " add <ip-o-dominio>:<puerto>");
                    return true;
                }
                String formatted = GeyserConfigPatcher.validateAndFormatAddress(args[1], javaPort);
                if (formatted == null) {
                    sender.sendMessage("§cDireccion invalida: '" + args[1] + "'. Ejemplo: play.tudominio.com:13602");
                    return true;
                }
                List<String> updated = new ArrayList<>(readLiveAdvertiseList());
                if (containsIgnoreCase(updated, formatted)) {
                    sender.sendMessage("§e[MDKPortMux] Esa direccion ya esta en la lista: §f" + formatted);
                    sendAdvertiseList(sender, updated, label);
                    return true;
                }
                updated.add(formatted);
                saveAndApplyAdvertiseList(updated, GeyserConfigPatcher.AdvertiseMode.SET_LIST);
                sender.sendMessage("§a[MDKPortMux] Direccion agregada: §f" + formatted);
                sendAdvertiseList(sender, updated, label);
                sender.sendMessage("§eReinicia el servidor para que Geyser aplique los cambios.");
                return true;
            }
            case "remove", "del", "rm", "removeip" -> {
                if (args.length < 2) {
                    sender.sendMessage("§cUso: /" + label + " remove <ip:puerto | numero>");
                    return true;
                }
                List<String> updated = new ArrayList<>(readLiveAdvertiseList());
                if (updated.isEmpty()) {
                    sender.sendMessage("§e[MDKPortMux] advertise-addresses ya esta vacio (no hay nada que eliminar).");
                    return true;
                }
                String targetArg = args[1].trim();
                String removedEntry = null;

                // Try 1-based index first
                Integer index = parsePositiveIndex(targetArg);
                if (index != null) {
                    if (index < 1 || index > updated.size()) {
                        sender.sendMessage("§cNumero invalido: " + index + ". Usa un numero entre 1 y " + updated.size() + ".");
                        sendAdvertiseList(sender, updated, label);
                        return true;
                    }
                    removedEntry = updated.remove(index - 1);
                } else {
                    String formattedArg = GeyserConfigPatcher.validateAndFormatAddress(targetArg, javaPort);
                    for (int i = 0; i < updated.size(); i++) {
                        String entry = updated.get(i);
                        if (entry.equalsIgnoreCase(targetArg)
                                || (formattedArg != null && entry.equalsIgnoreCase(formattedArg))) {
                            removedEntry = updated.remove(i);
                            break;
                        }
                    }
                }

                if (removedEntry == null) {
                    sender.sendMessage("§cNo se encontro '" + targetArg + "' en la lista.");
                    sendAdvertiseList(sender, updated, label);
                    return true;
                }

                GeyserConfigPatcher.AdvertiseMode mode = updated.isEmpty()
                        ? GeyserConfigPatcher.AdvertiseMode.CLEAR
                        : GeyserConfigPatcher.AdvertiseMode.SET_LIST;
                saveAndApplyAdvertiseList(updated, mode);
                sender.sendMessage("§a[MDKPortMux] Direccion eliminada: §f" + removedEntry);
                sendAdvertiseList(sender, updated, label);
                sender.sendMessage("§eReinicia el servidor para que Geyser aplique los cambios.");
                return true;
            }
            case "clear", "clearip" -> {
                List<String> empty = new ArrayList<>();
                saveAndApplyAdvertiseList(empty, GeyserConfigPatcher.AdvertiseMode.CLEAR);
                sender.sendMessage("§a[MDKPortMux] advertise-addresses limpiado (vacio - STUN discovery activado).");
                sender.sendMessage("§eReinicia el servidor para que Geyser aplique los cambios.");
                return true;
            }
            case "setip" -> {
                if (args.length < 2) {
                    sender.sendMessage("§cUso: /" + label + " setip <ip-o-dominio>:<puerto>");
                    return true;
                }
                String formatted = GeyserConfigPatcher.validateAndFormatAddress(args[1], javaPort);
                if (formatted == null) {
                    sender.sendMessage("§cDireccion invalida: '" + args[1] + "'. Ejemplo: mc.tudominio.com:" + javaPort);
                    return true;
                }
                List<String> single = new ArrayList<>(List.of(formatted));
                saveAndApplyAdvertiseList(single, GeyserConfigPatcher.AdvertiseMode.SET_LIST);
                sender.sendMessage("§a[MDKPortMux] advertise-addresses reemplazado por: §f" + formatted);
                sender.sendMessage("§eReinicia el servidor para que Geyser aplique los cambios.");
                return true;
            }
            default -> {
                sendUsage(sender, label);
                return true;
            }
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (sender instanceof Player && !sender.hasPermission("mdkportmux.admin")) {
            return Collections.emptyList();
        }
        if (args.length == 1) {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            List<String> out = new ArrayList<>();
            for (String s : List.of("list", "add", "remove", "clear", "setip", "status", "help")) {
                if (s.startsWith(prefix)) {
                    out.add(s);
                }
            }
            return out;
        }
        if (args.length == 2) {
            String sub = args[0].toLowerCase(Locale.ROOT);
            String prefix = args[1].toLowerCase(Locale.ROOT);
            if ("add".equals(sub) || "addip".equals(sub) || "setip".equals(sub)) {
                return List.of("mc.tudominio.com:" + Bukkit.getPort());
            }
            if ("remove".equals(sub) || "del".equals(sub) || "rm".equals(sub) || "removeip".equals(sub)) {
                List<String> current = readLiveAdvertiseList();
                List<String> out = new ArrayList<>();
                for (int i = 0; i < current.size(); i++) {
                    String idxStr = String.valueOf(i + 1);
                    String entry = current.get(i);
                    if (idxStr.startsWith(prefix)) {
                        out.add(idxStr);
                    }
                    if (entry.toLowerCase(Locale.ROOT).startsWith(prefix)) {
                        out.add(entry);
                    }
                }
                return out;
            }
        }
        return Collections.emptyList();
    }

    private void sendUsage(CommandSender sender, String label) {
        sender.sendMessage("§6Uso de /" + label + ":");
        sender.sendMessage("§e  /" + label + " list §7- Ver las direcciones configuradas");
        sender.sendMessage("§e  /" + label + " add <ip-o-dominio>:<puerto> §7- Agregar una direccion");
        sender.sendMessage("§e  /" + label + " remove <ip:puerto | numero> §7- Eliminar una direccion");
        sender.sendMessage("§e  /" + label + " setip <ip-o-dominio>:<puerto> §7- Reemplazar toda la lista por una");
        sender.sendMessage("§e  /" + label + " clear §7- Vaciar la lista y volver a STUN");
        sender.sendMessage("§e  /" + label + " status §7- Muestra el estado actual");
    }

    private void sendAdvertiseList(CommandSender sender, List<String> list, String label) {
        if (list.isEmpty()) {
            sender.sendMessage("§eadvertise-addresses: §7vacio (usando STUN automatico)");
            sender.sendMessage("§7Usa §f/" + label + " add <ip-o-dominio>:<puerto> §7para agregar una.");
            return;
        }
        sender.sendMessage("§eadvertise-addresses (" + list.size() + "):");
        for (int i = 0; i < list.size(); i++) {
            sender.sendMessage("§7  " + (i + 1) + ". §f" + list.get(i));
        }
    }

    private List<String> readLiveAdvertiseList() {
        Path geyserConfig = getGeyserConfigPath();
        if (Files.isRegularFile(geyserConfig)) {
            try {
                List<String> live = GeyserConfigPatcher.readAdvertiseAddresses(geyserConfig);
                this.configuredAdvertiseAddresses = live;
                return live;
            } catch (Exception e) {
                getLogger().log(Level.WARNING, "No se pudo leer advertise-addresses de Geyser: " + e.getMessage());
            }
        }
        return configuredAdvertiseAddresses;
    }

    private void saveAndApplyAdvertiseList(List<String> newList, GeyserConfigPatcher.AdvertiseMode mode) {
        managedAdvertiseAddresses = new ArrayList<>(newList);
        getConfig().set("auto-configure-geyser.advertise-addresses", managedAdvertiseAddresses);
        if (getConfig().contains("auto-configure-geyser.public-host")) {
            getConfig().set("auto-configure-geyser.public-host", null);
        }
        saveConfig();

        Path geyserConfig = getGeyserConfigPath();
        if (Files.isRegularFile(geyserConfig)) {
            autoConfigureGeyserConfig(geyserConfig, false, mode, managedAdvertiseAddresses);
        } else {
            configuredAdvertiseAddresses = Collections.unmodifiableList(new ArrayList<>(managedAdvertiseAddresses));
        }
    }

    private void loadPluginConfig() {
        saveDefaultConfig();
        reloadConfig();
        FileConfiguration cfg = getConfig();

        String rawHost = cfg.getString("geyser.host", "127.0.0.1");
        if (rawHost == null || rawHost.trim().isEmpty()) {
            getLogger().warning("geyser.host invalido o vacio; usando 127.0.0.1");
            geyserHost = "127.0.0.1";
        } else {
            geyserHost = rawHost.trim();
        }

        int rawPort = cfg.getInt("geyser.port", 0);
        if (rawPort == 0) {
            configuredGeyserPort = 0;
        } else if (rawPort < 0 || rawPort > 65535) {
            getLogger().warning("geyser.port fuera de rango (" + rawPort + "); usando deteccion automatica (0)");
            configuredGeyserPort = 0;
        } else {
            configuredGeyserPort = rawPort;
        }

        int rawTimeout = cfg.getInt("geyser.connect-timeout-ms", 3000);
        if (rawTimeout < 500) {
            getLogger().warning("geyser.connect-timeout-ms menor a 500 (" + rawTimeout + "); usando 500");
            connectTimeoutMs = 500;
        } else {
            connectTimeoutMs = rawTimeout;
        }

        autoConfigureGeyser = cfg.getBoolean("auto-configure-geyser.enabled", true);
        dualStack = cfg.getBoolean("auto-configure-geyser.dual-stack", false);
        autoFloodgate = cfg.getBoolean("auto-configure-geyser.auto-floodgate", true);

        List<String> loadedAddresses = new ArrayList<>();
        List<String> cfgList = cfg.getStringList("auto-configure-geyser.advertise-addresses");
        for (String item : cfgList) {
            if (item != null && !item.trim().isEmpty() && !containsIgnoreCase(loadedAddresses, item.trim())) {
                loadedAddresses.add(item.trim());
            }
        }
        // Backwards compatibility with legacy public-host or MDK_PUBLIC_HOST env var
        if (loadedAddresses.isEmpty()) {
            String legacyHost = cfg.getString("auto-configure-geyser.public-host", "");
            if (legacyHost == null || legacyHost.trim().isEmpty()) {
                legacyHost = System.getenv("MDK_PUBLIC_HOST");
            }
            if (legacyHost != null && !legacyHost.trim().isEmpty()) {
                for (String part : legacyHost.split(",")) {
                    String trimmed = part.trim();
                    if (!trimmed.isEmpty() && !containsIgnoreCase(loadedAddresses, trimmed)) {
                        loadedAddresses.add(trimmed);
                    }
                }
            }
        }
        managedAdvertiseAddresses = loadedAddresses;

        haproxyEnabled = cfg.getBoolean("haproxy.enabled", true);
        detectHttp = cfg.getBoolean("detection.http", true);
        detectTls = cfg.getBoolean("detection.tls", true);
        debug = cfg.getBoolean("debug", false);
        configLoaded = true;
    }

    private boolean canBindIpv6Any() {
        try (ServerSocket socket = new ServerSocket()) {
            socket.bind(new InetSocketAddress(InetAddress.getByName("::"), 0));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private int resolveDefaultGeyserPort(int javaPort) {
        if (configuredGeyserPort > 0 && configuredGeyserPort != javaPort) {
            return configuredGeyserPort;
        }
        return (javaPort == 19132) ? 19133 : 19132;
    }

    private Path getGeyserConfigPath() {
        File pluginsDir = getDataFolder().getParentFile();
        return new File(new File(pluginsDir, "Geyser-Spigot"), "config.yml").toPath();
    }

    private boolean isFloodgatePresent() {
        if (Bukkit.getPluginManager().getPlugin("floodgate") != null) {
            return true;
        }
        File pluginsDir = getDataFolder().getParentFile();
        if (pluginsDir == null || !pluginsDir.isDirectory()) {
            return false;
        }
        File floodgateDir = new File(pluginsDir, "floodgate");
        if (floodgateDir.isDirectory()) {
            return true;
        }
        File[] files = pluginsDir.listFiles();
        if (files != null) {
            for (File f : files) {
                String name = f.getName().toLowerCase(Locale.ROOT);
                if (f.isFile() && name.contains("floodgate") && name.endsWith(".jar")) {
                    return true;
                }
            }
        }
        return false;
    }

    private void waitAndPatchGeyserConfig() {
        if (!isEnabled()) {
            return;
        }
        Path geyserConfig = getGeyserConfigPath();
        if (Files.isRegularFile(geyserConfig)) {
            GeyserConfigPatcher.AdvertiseMode mode = managedAdvertiseAddresses.isEmpty()
                    ? GeyserConfigPatcher.AdvertiseMode.PRESERVE
                    : GeyserConfigPatcher.AdvertiseMode.SET_LIST;
            autoConfigureGeyserConfig(geyserConfig, true, mode, managedAdvertiseAddresses);
            return;
        }
        geyserConfigRetries++;
        if (geyserConfigRetries < MAX_GEYSER_CONFIG_RETRIES) {
            Bukkit.getScheduler().runTaskLater(this, this::waitAndPatchGeyserConfig, 40L);
        } else {
            getLogger().info("No se detecto plugins/Geyser-Spigot/config.yml; instala Geyser-Spigot si deseas soporte Bedrock.");
        }
    }

    private void autoConfigureGeyserConfig(
            Path geyserConfig,
            boolean afterGeyserLoad,
            GeyserConfigPatcher.AdvertiseMode advertiseMode,
            List<String> advertiseList
    ) {
        try {
            boolean effectiveDualStack = dualStack && ipv6Available;
            GeyserConfigPatcher.PatchOptions options = new GeyserConfigPatcher.PatchOptions(
                    Bukkit.getPort(),
                    configuredGeyserPort,
                    effectiveDualStack,
                    haproxyEnabled,
                    isFloodgatePresent(),
                    autoFloodgate,
                    advertiseMode,
                    advertiseList
            );
            GeyserConfigPatcher.PatchResult result = GeyserConfigPatcher.patchFile(geyserConfig, options);
            this.geyserPort = result.resolvedGeyserPort();
            this.configuredAdvertiseAddresses = result.advertiseAddresses();

            if (result.changed()) {
                getLogger().info("[AutoConfig] Geyser-Spigot/config.yml actualizado (" + result.changes().size() + " cambio(s)):");
                for (String change : result.changes()) {
                    getLogger().info("  - " + change);
                }
                if (afterGeyserLoad) {
                    getLogger().warning("==========================================================");
                    getLogger().warning(" [MDKPortMux] Geyser fue auto-configurado por primera vez!");
                    getLogger().warning(" Reinicia el servidor UNA vez para activar el mismo puerto");
                    getLogger().warning(" (" + Bukkit.getPort() + ") y HAProxy en Geyser.");
                    getLogger().warning("==========================================================");
                } else {
                    getLogger().info("[AutoConfig] Aplicado ANTES de que Geyser lea su config (no requiere reinicio).");
                }
            } else {
                getLogger().info("[AutoConfig] Geyser-Spigot/config.yml ya esta optimizado para MDKPortMux (puerto interno "
                        + geyserPort + ").");
            }
        } catch (Exception e) {
            getLogger().log(Level.WARNING, "[AutoConfig] Error actualizando Geyser-Spigot/config.yml: " + e.getMessage(), e);
        }
    }

    private void printAdvertiseHintIfEmpty() {
        List<String> current = readLiveAdvertiseList();
        if (!current.isEmpty()) {
            return;
        }
        int javaPort = Bukkit.getPort();
        getLogger().info("=====================================================================");
        getLogger().info(" [MDKPortMux] advertise-addresses esta vacio (usando STUN automatico).");
        getLogger().info(" Si usas Playit/CGNAT o un dominio propio, puedes administrarlo con:");
        getLogger().info("   mdkportmux add <ip-o-dominio>:" + javaPort);
        getLogger().info("   mdkportmux remove <ip:puerto | numero>");
        getLogger().info("   mdkportmux list");
        getLogger().info("=====================================================================");
    }

    private void inject() {
        if (!isEnabled()) {
            return;
        }

        try {
            Object serverConnection = getServerConnection();
            if (serverConnection == null) {
                getLogger().severe("No se pudo encontrar ServerConnection de Paper!");
                return;
            }

            List<ChannelFuture> channels = getChannelFutures(serverConnection);
            if (channels.isEmpty()) {
                if (retryCount >= MAX_RETRIES) {
                    getLogger().severe("No se encontraron ChannelFutures abiertos tras " + MAX_RETRIES + " intentos.");
                    return;
                }
                retryCount++;
                getLogger().warning("No se encontraron ChannelFutures abiertos aun (intento "
                        + retryCount + "/" + MAX_RETRIES + "), reintentando en 1 segundo...");
                Bukkit.getScheduler().runTaskLater(this, this::inject, 20L);
                return;
            }

            int count = 0;
            for (ChannelFuture future : channels) {
                Channel ch = future.channel();
                if (ch.pipeline().get(ACCEPTOR_HANDLER_NAME) != null) {
                    continue;
                }
                ch.pipeline().addFirst(ACCEPTOR_HANDLER_NAME, new ChannelInboundHandlerAdapter() {
                    @Override
                    public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
                        if (msg instanceof Channel clientChannel) {
                            if (clientChannel.pipeline().get(INSPECTOR_HANDLER_NAME) == null) {
                                clientChannel.pipeline().addFirst(
                                        INSPECTOR_HANDLER_NAME,
                                        new MDKChannelInspector(
                                                geyserHost,
                                                geyserPort,
                                                connectTimeoutMs,
                                                haproxyEnabled,
                                                detectHttp,
                                                detectTls,
                                                debug,
                                                getLogger()
                                        )
                                );
                            }
                        }
                        super.channelRead(ctx, msg);
                    }
                });
                injectedChannels.add(ch);
                count++;
            }

            getLogger().info("Multiplexor inyectado con exito en " + count + " canal(es) de Paper!");
            getLogger().info("Destino Bedrock NetherNet -> " + geyserHost + ":" + geyserPort
                    + " (timeout=" + connectTimeoutMs + "ms, haproxy=" + haproxyEnabled
                    + ", http=" + detectHttp + ", tls=" + detectTls + ", debug=" + debug + ")");
            getLogger().info("Trafico Minecraft Java -> Pipeline nativo de Paper");

            printAdvertiseHintIfEmpty();
        } catch (Exception e) {
            getLogger().log(Level.SEVERE, "Error inyectando MDKPortMux: " + e.getMessage(), e);
        }
    }

    private Object getServerConnection() {
        try {
            Server server = Bukkit.getServer();
            Method getServerMethod = server.getClass().getMethod("getServer");
            Object mcServer = getServerMethod.invoke(server);

            // 1. Prefer Mojang-mapped getConnection() (0-arg) and verify it owns List<ChannelFuture>
            try {
                Method getConnection = mcServer.getClass().getMethod("getConnection");
                if (getConnection.getParameterCount() == 0) {
                    Object candidate = getConnection.invoke(mcServer);
                    if (candidate != null && hasChannelFutureListField(candidate.getClass())) {
                        return candidate;
                    }
                }
            } catch (NoSuchMethodException ignored) {
                // Fall back to reflection scan below
            }

            // 2. Fallback: scan 0-arg public methods whose return type mentions "Connection"
            for (Method m : mcServer.getClass().getMethods()) {
                if (m.getParameterCount() == 0 && m.getReturnType().getSimpleName().contains("Connection")) {
                    Object candidate = m.invoke(mcServer);
                    if (candidate != null && hasChannelFutureListField(candidate.getClass())) {
                        return candidate;
                    }
                }
            }

            // 3. Fallback: scan 0-arg declared methods across class hierarchy
            Class<?> c = mcServer.getClass();
            while (c != null && c != Object.class) {
                for (Method m : c.getDeclaredMethods()) {
                    if (m.getParameterCount() == 0 && m.getReturnType().getSimpleName().contains("Connection")) {
                        m.setAccessible(true);
                        Object candidate = m.invoke(mcServer);
                        if (candidate != null && hasChannelFutureListField(candidate.getClass())) {
                            return candidate;
                        }
                    }
                }
                c = c.getSuperclass();
            }
        } catch (Exception e) {
            getLogger().log(Level.WARNING, "Error al obtener ServerConnection: " + e.getMessage(), e);
        }
        return null;
    }

    private boolean hasChannelFutureListField(Class<?> cls) {
        Class<?> c = cls;
        while (c != null && c != Object.class) {
            for (Field f : c.getDeclaredFields()) {
                if (isChannelFutureListField(f)) {
                    return true;
                }
            }
            c = c.getSuperclass();
        }
        return false;
    }

    private boolean isChannelFutureListField(Field f) {
        if (!List.class.isAssignableFrom(f.getType())) {
            return false;
        }
        Type genericType = f.getGenericType();
        if (genericType instanceof ParameterizedType pt) {
            Type[] typeArgs = pt.getActualTypeArguments();
            return typeArgs.length > 0 && typeArgs[0].getTypeName().contains("ChannelFuture");
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private List<ChannelFuture> getChannelFutures(Object serverConnection) {
        if (serverConnection == null) {
            return Collections.emptyList();
        }
        Class<?> c = serverConnection.getClass();
        while (c != null && c != Object.class) {
            for (Field f : c.getDeclaredFields()) {
                if (isChannelFutureListField(f)) {
                    f.setAccessible(true);
                    try {
                        List<ChannelFuture> list = (List<ChannelFuture>) f.get(serverConnection);
                        if (list != null) {
                            return list;
                        }
                    } catch (Exception e) {
                        getLogger().log(Level.WARNING, "Error accediendo a ChannelFutures: " + e.getMessage(), e);
                    }
                }
            }
            c = c.getSuperclass();
        }
        return Collections.emptyList();
    }

    private static boolean containsIgnoreCase(List<String> list, String value) {
        for (String item : list) {
            if (item.equalsIgnoreCase(value)) {
                return true;
            }
        }
        return false;
    }

    private static Integer parsePositiveIndex(String s) {
        try {
            int n = Integer.parseInt(s);
            return n > 0 ? n : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}
