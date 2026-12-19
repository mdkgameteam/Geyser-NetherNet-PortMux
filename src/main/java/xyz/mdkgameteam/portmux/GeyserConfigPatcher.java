package xyz.mdkgameteam.portmux;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class GeyserConfigPatcher {
    private static final Pattern MAPPING_LINE = Pattern.compile("^(\\s*)([A-Za-z0-9_.-]+|\"[^\"]+\"|'[^']+'):(?:[ \\t]+(.*))?$");
    private static final Pattern HOST_WITH_PORT = Pattern.compile("^[^:\\[\\]]+:\\d+$");
    private static final Pattern BRACKETED_IPV6_WITH_PORT = Pattern.compile("^\\[([^\\]]+)\\]:(\\d+)$");
    private static final Pattern BRACKETED_IPV6 = Pattern.compile("^\\[([^\\]]+)\\]$");

    public enum AdvertiseMode {
        PRESERVE,
        SET_LIST,
        CLEAR
    }

    public record PatchOptions(
            int javaPort,
            int preferredGeyserPort,
            boolean dualStack,
            boolean haproxyEnabled,
            boolean floodgateInstalled,
            boolean autoFloodgate,
            AdvertiseMode advertiseMode,
            List<String> advertiseAddresses
    ) {
    }

    public record PatchResult(
            boolean changed,
            int resolvedGeyserPort,
            List<String> changes,
            List<String> advertiseAddresses
    ) {
    }

    private record KeyFrame(int indent, String key) {
    }

    private record SplitValue(String value, String comment) {
    }

    private GeyserConfigPatcher() {
    }

    public static List<String> readAdvertiseAddresses(Path configPath) throws IOException {
        String content = Files.readString(configPath, StandardCharsets.UTF_8);
        return readAdvertiseAddressesFromContent(content);
    }

    public static List<String> readAdvertiseAddressesFromContent(String content) {
        String normalized = content.replace("\r\n", "\n");
        List<String> lines = Arrays.asList(normalized.split("\n", -1));
        Deque<KeyFrame> scanStack = new ArrayDeque<>();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            String trimmed = line.trim();
            if (isIgnorableLine(trimmed) || isListItemLine(trimmed)) {
                continue;
            }
            Matcher m = MAPPING_LINE.matcher(line);
            if (!m.matches()) {
                continue;
            }
            int indent = m.group(1).length();
            String key = unquote(m.group(2));
            String rest = m.group(3) != null ? m.group(3) : "";
            SplitValue sv = splitInlineComment(rest);
            String path = updateStackAndGetPath(scanStack, indent, key);

            if ("bedrock.signaling.advertise-addresses".equals(path) || "signaling.advertise-addresses".equals(path)) {
                List<String> items = readListItems(lines, i, indent, sv.value).items;
                return Collections.unmodifiableList(new ArrayList<>(items));
            }
        }
        return List.of();
    }

    public static PatchResult patchFile(Path configPath, PatchOptions options) throws IOException {
        String original = Files.readString(configPath, StandardCharsets.UTF_8);
        List<String> changes = new ArrayList<>();
        int[] resolvedPortOut = new int[]{19132};
        List<String> advertiseOut = new ArrayList<>();
        String patched = patchContent(original, options, changes, resolvedPortOut, advertiseOut);
        boolean changed = !patched.equals(original);

        if (changed) {
            Path backupPath = configPath.resolveSibling(configPath.getFileName().toString() + ".mdk-backup");
            if (!Files.exists(backupPath)) {
                Files.copy(configPath, backupPath);
            }
            Path tmpPath = configPath.resolveSibling(configPath.getFileName().toString() + ".tmp");
            Files.writeString(tmpPath, patched, StandardCharsets.UTF_8);
            try {
                Files.move(tmpPath, configPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmpPath, configPath, StandardCopyOption.REPLACE_EXISTING);
            }
        }

        return new PatchResult(changed, resolvedPortOut[0], changes, Collections.unmodifiableList(advertiseOut));
    }

    public static String patchContent(
            String content,
            PatchOptions options,
            List<String> changesOut,
            int[] resolvedPortOut
    ) {
        return patchContent(content, options, changesOut, resolvedPortOut, new ArrayList<>());
    }

    public static String patchContent(
            String content,
            PatchOptions options,
            List<String> changesOut,
            int[] resolvedPortOut,
            List<String> advertiseOut
    ) {
        String eol = content.contains("\r\n") ? "\r\n" : "\n";
        String normalized = content.replace("\r\n", "\n");
        List<String> lines = new ArrayList<>(Arrays.asList(normalized.split("\n", -1)));

        // Pass 1: inspect existing bedrock.port and advertise-addresses
        int currentBedrockPort = -1;
        List<String> existingAdvertise = new ArrayList<>();

        Deque<KeyFrame> scanStack = new ArrayDeque<>();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            String trimmed = line.trim();
            if (isIgnorableLine(trimmed) || isListItemLine(trimmed)) {
                continue;
            }
            Matcher m = MAPPING_LINE.matcher(line);
            if (!m.matches()) {
                continue;
            }
            int indent = m.group(1).length();
            String key = unquote(m.group(2));
            String rest = m.group(3) != null ? m.group(3) : "";
            SplitValue sv = splitInlineComment(rest);
            String path = updateStackAndGetPath(scanStack, indent, key);

            if ("bedrock.port".equals(path)) {
                Integer parsed = parsePort(unquote(sv.value));
                if (parsed != null) {
                    currentBedrockPort = parsed;
                }
            } else if ("bedrock.signaling.advertise-addresses".equals(path) || "signaling.advertise-addresses".equals(path)) {
                List<String> items = readListItems(lines, i, indent, sv.value).items;
                if (!items.isEmpty()) {
                    existingAdvertise = new ArrayList<>(items);
                }
            }
        }

        int javaPort = options.javaPort();
        int resolvedGeyserPort;
        if (options.preferredGeyserPort() > 0 && options.preferredGeyserPort() != javaPort) {
            resolvedGeyserPort = options.preferredGeyserPort();
        } else if (currentBedrockPort >= 1 && currentBedrockPort <= 65535 && currentBedrockPort != javaPort) {
            resolvedGeyserPort = currentBedrockPort;
        } else {
            resolvedGeyserPort = (javaPort == 19132) ? 19133 : 19132;
        }

        if (resolvedPortOut != null && resolvedPortOut.length > 0) {
            resolvedPortOut[0] = resolvedGeyserPort;
        }

        AdvertiseMode mode = options.advertiseMode() != null ? options.advertiseMode() : AdvertiseMode.PRESERVE;
        List<String> targetList = new ArrayList<>();
        if (mode == AdvertiseMode.SET_LIST && options.advertiseAddresses() != null) {
            for (String raw : options.advertiseAddresses()) {
                String formatted = validateAndFormatAddress(raw, javaPort);
                if (formatted != null && !containsIgnoreCase(targetList, formatted)) {
                    targetList.add(formatted);
                }
            }
        }

        List<String> finalAdvertise;
        boolean clearEffective = (mode == AdvertiseMode.CLEAR) || (mode == AdvertiseMode.SET_LIST && targetList.isEmpty());
        if (clearEffective) {
            finalAdvertise = List.of();
        } else if (mode == AdvertiseMode.SET_LIST) {
            finalAdvertise = Collections.unmodifiableList(targetList);
        } else {
            finalAdvertise = Collections.unmodifiableList(existingAdvertise);
        }

        boolean willHaveAdvertise = !finalAdvertise.isEmpty();

        if (advertiseOut != null) {
            advertiseOut.clear();
            advertiseOut.addAll(finalAdvertise);
        }

        // Pass 2: patch lines in-place preserving comments and unrelated formatting
        Deque<KeyFrame> stack = new ArrayDeque<>();
        int i = 0;
        while (i < lines.size()) {
            String line = lines.get(i);
            String trimmed = line.trim();
            if (isIgnorableLine(trimmed) || isListItemLine(trimmed)) {
                i++;
                continue;
            }
            Matcher m = MAPPING_LINE.matcher(line);
            if (!m.matches()) {
                i++;
                continue;
            }
            int indent = m.group(1).length();
            String rawKey = m.group(2);
            String key = unquote(rawKey);
            String rest = m.group(3) != null ? m.group(3) : "";
            SplitValue sv = splitInlineComment(rest);
            String path = updateStackAndGetPath(stack, indent, key);
            String indentStr = m.group(1);

            switch (path) {
                case "bedrock.address" -> {
                    if (options.dualStack()) {
                        String cur = unquote(sv.value);
                        if (cur.isEmpty() || "0.0.0.0".equals(cur)) {
                            replaceScalar(lines, i, indentStr, rawKey, "\"::\"", sv.comment);
                            recordChange(changesOut, path, cur.isEmpty() ? "(empty)" : cur, "::");
                        }
                    }
                }
                case "bedrock.port" -> {
                    String target = String.valueOf(resolvedGeyserPort);
                    if (replaceScalarIfNeeded(lines, i, indentStr, rawKey, sv, target, false)) {
                        recordChange(changesOut, path, unquote(sv.value), target);
                    }
                }
                case "bedrock.webrtc-port" -> {
                    if (javaPort > 0) {
                        String target = String.valueOf(javaPort);
                        if (replaceScalarIfNeeded(lines, i, indentStr, rawKey, sv, target, false)) {
                            recordChange(changesOut, path, unquote(sv.value), target);
                        }
                    }
                }
                case "bedrock.transport" -> {
                    String cur = unquote(sv.value).toLowerCase(Locale.ROOT);
                    if (!"nethernet".equals(cur) && !"both".equals(cur)) {
                        replaceScalar(lines, i, indentStr, rawKey, "nethernet", sv.comment);
                        recordChange(changesOut, path, unquote(sv.value), "nethernet");
                    }
                }
                case "bedrock.clone-remote-port" -> {
                    String cur = unquote(sv.value).toLowerCase(Locale.ROOT);
                    if (!"false".equals(cur)) {
                        replaceScalar(lines, i, indentStr, rawKey, "false", sv.comment);
                        recordChange(changesOut, path, unquote(sv.value), "false");
                    }
                }
                case "bedrock.signaling.mode", "signaling.mode" -> {
                    String cur = unquote(sv.value).toLowerCase(Locale.ROOT);
                    if (!"builtin".equals(cur) && !"hybrid".equals(cur)) {
                        replaceScalar(lines, i, indentStr, rawKey, "builtin", sv.comment);
                        recordChange(changesOut, path, unquote(sv.value), "builtin");
                    }
                }
                case "bedrock.signaling.stun-discovery", "signaling.stun-discovery" -> {
                    if (!willHaveAdvertise) {
                        String cur = unquote(sv.value).toLowerCase(Locale.ROOT);
                        if (!"true".equals(cur)) {
                            replaceScalar(lines, i, indentStr, rawKey, "true", sv.comment);
                            recordChange(changesOut, path, unquote(sv.value), "true");
                        }
                    }
                }
                case "bedrock.signaling.advertise-addresses", "signaling.advertise-addresses" -> {
                    if (clearEffective) {
                        int delta = replaceListEntries(lines, i, indent, indentStr, rawKey, sv, List.of());
                        if (delta != Integer.MIN_VALUE) {
                            recordChange(changesOut, path, "cleared", "[]");
                            i += delta;
                        }
                    } else if (mode == AdvertiseMode.SET_LIST) {
                        int delta = replaceListEntries(lines, i, indent, indentStr, rawKey, sv, targetList);
                        if (delta != Integer.MIN_VALUE) {
                            recordChange(changesOut, path, "set", String.join(", ", targetList));
                            i += delta;
                        }
                    }
                }
                case "java.auth-type" -> {
                    if (options.autoFloodgate() && options.floodgateInstalled()) {
                        String cur = unquote(sv.value).toLowerCase(Locale.ROOT);
                        if ("online".equals(cur)) {
                            replaceScalar(lines, i, indentStr, rawKey, "floodgate", sv.comment);
                            recordChange(changesOut, path, unquote(sv.value), "floodgate");
                        }
                    }
                }
                case "advanced.java.use-haproxy-protocol" -> {
                    String cur = unquote(sv.value).toLowerCase(Locale.ROOT);
                    if (!"false".equals(cur)) {
                        replaceScalar(lines, i, indentStr, rawKey, "false", sv.comment);
                        recordChange(changesOut, path, unquote(sv.value), "false");
                    }
                }
                case "advanced.bedrock.use-haproxy-protocol" -> {
                    String target = String.valueOf(options.haproxyEnabled());
                    String cur = unquote(sv.value).toLowerCase(Locale.ROOT);
                    if (!target.equals(cur)) {
                        replaceScalar(lines, i, indentStr, rawKey, target, sv.comment);
                        recordChange(changesOut, path, unquote(sv.value), target);
                    }
                }
                case "advanced.bedrock.haproxy-protocol-whitelisted-ips" -> {
                    if (options.haproxyEnabled()) {
                        int delta = ensureListEntries(lines, i, indent, indentStr, rawKey, sv, List.of("127.0.0.1", "::1"));
                        if (delta >= 0) {
                            recordChange(changesOut, path, "updated", "ensured 127.0.0.1 and ::1");
                            i += delta;
                        }
                    }
                }
                default -> {
                    // Leave unrelated keys untouched
                }
            }
            i++;
        }

        return String.join(eol, lines);
    }

    /**
     * Validates a host/IP with optional :port and returns normalized "host:port" (or "[ipv6]:port").
     * Returns null if invalid.
     */
    public static String validateAndFormatAddress(String rawInput, int defaultPort) {
        if (rawInput == null) {
            return null;
        }
        String host = rawInput.trim();
        if (host.isEmpty()) {
            return null;
        }
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            if (c <= 0x20 || c == 0x7F || c == '"' || c == '\'' || c == '#' || c == ';') {
                return null;
            }
        }

        if (host.startsWith("[")) {
            Matcher mPort = BRACKETED_IPV6_WITH_PORT.matcher(host);
            if (mPort.matches()) {
                String inner = mPort.group(1);
                Integer port = parsePort(mPort.group(2));
                if (inner.isEmpty() || !inner.contains(":") || port == null) {
                    return null;
                }
                return "[" + inner + "]:" + port;
            }
            Matcher mNoPort = BRACKETED_IPV6.matcher(host);
            if (mNoPort.matches()) {
                String inner = mNoPort.group(1);
                if (inner.isEmpty() || !inner.contains(":") || defaultPort < 1 || defaultPort > 65535) {
                    return null;
                }
                return "[" + inner + "]:" + defaultPort;
            }
            return null;
        }

        if (host.contains("[") || host.contains("]")) {
            return null;
        }

        int firstColon = host.indexOf(':');
        if (firstColon != -1 && host.indexOf(':', firstColon + 1) != -1) {
            // Bare IPv6 address
            if (defaultPort < 1 || defaultPort > 65535) {
                return null;
            }
            return "[" + host + "]:" + defaultPort;
        }

        if (firstColon != -1) {
            String hostPart = host.substring(0, firstColon);
            String portPart = host.substring(firstColon + 1);
            Integer port = parsePort(portPart);
            if (hostPart.isEmpty() || port == null || !HOST_WITH_PORT.matcher(host).matches()) {
                return null;
            }
            return hostPart + ":" + port;
        }

        if (defaultPort < 1 || defaultPort > 65535) {
            return null;
        }
        return host + ":" + defaultPort;
    }

    private record ListScan(List<String> items, int lastItemLineIndex, int itemIndent, boolean inline) {
    }

    private static ListScan readListItems(List<String> lines, int keyLineIndex, int keyIndent, String inlineValue) {
        String trimmedVal = inlineValue.trim();
        if (!trimmedVal.isEmpty()) {
            List<String> items = new ArrayList<>();
            if (trimmedVal.startsWith("[") && trimmedVal.endsWith("]")) {
                String inner = trimmedVal.substring(1, trimmedVal.length() - 1).trim();
                if (!inner.isEmpty()) {
                    for (String part : splitInlineList(inner)) {
                        String u = unquote(part.trim());
                        if (!u.isEmpty()) {
                            items.add(u);
                        }
                    }
                }
            }
            return new ListScan(items, keyLineIndex, keyIndent + 2, true);
        }

        List<String> items = new ArrayList<>();
        int lastItemLine = keyLineIndex;
        int detectedItemIndent = keyIndent + 2;

        for (int j = keyLineIndex + 1; j < lines.size(); j++) {
            String nextLine = lines.get(j);
            String nextTrim = nextLine.trim();
            if (isIgnorableLine(nextTrim)) {
                continue;
            }
            int nextIndent = countLeadingSpaces(nextLine);
            if (nextIndent < keyIndent) {
                break;
            }
            if (isListItemLine(nextTrim)) {
                if (items.isEmpty()) {
                    detectedItemIndent = nextIndent;
                }
                String itemBody = nextTrim.substring(1).trim();
                SplitValue itemSv = splitInlineComment(itemBody);
                String u = unquote(itemSv.value);
                if (!u.isEmpty()) {
                    items.add(u);
                }
                lastItemLine = j;
            } else {
                break;
            }
        }

        return new ListScan(items, lastItemLine, detectedItemIndent, false);
    }

    /**
     * Replaces the YAML list at keyLineIndex with exactEntries (or [] if empty).
     * Returns Integer.MIN_VALUE if no change was needed; otherwise returns the net line count delta (inserted - removed).
     */
    private static int replaceListEntries(
            List<String> lines,
            int keyLineIndex,
            int keyIndent,
            String keyIndentStr,
            String rawKey,
            SplitValue sv,
            List<String> exactEntries
    ) {
        ListScan scan = readListItems(lines, keyLineIndex, keyIndent, sv.value);
        if (listsEqualIgnoreCase(scan.items, exactEntries)) {
            return Integer.MIN_VALUE;
        }

        int removed = 0;
        if (!scan.inline && scan.lastItemLineIndex > keyLineIndex) {
            for (int j = scan.lastItemLineIndex; j > keyLineIndex; j--) {
                if (isListItemLine(lines.get(j).trim())) {
                    lines.remove(j);
                    removed++;
                }
            }
        }

        if (exactEntries.isEmpty()) {
            String suffix = sv.comment.isEmpty() ? "" : " " + sv.comment;
            lines.set(keyLineIndex, keyIndentStr + rawKey + ": []" + suffix);
            return -removed;
        }

        String headerLine = keyIndentStr + rawKey + ":" + (sv.comment.isEmpty() ? "" : " " + sv.comment);
        lines.set(keyLineIndex, headerLine);

        String itemIndentStr = " ".repeat(scan.itemIndent);
        int insertPos = keyLineIndex + 1;
        int inserted = 0;
        for (String item : exactEntries) {
            lines.add(insertPos++, itemIndentStr + "- " + quoteYaml(item));
            inserted++;
        }
        return inserted - removed;
    }

    /**
     * Ensures requiredEntries exist in the YAML list at keyLineIndex.
     * Returns -1 if no modification was made; otherwise returns the number of lines inserted.
     */
    private static int ensureListEntries(
            List<String> lines,
            int keyLineIndex,
            int keyIndent,
            String keyIndentStr,
            String rawKey,
            SplitValue sv,
            List<String> requiredEntries
    ) {
        ListScan scan = readListItems(lines, keyLineIndex, keyIndent, sv.value);
        List<String> missing = new ArrayList<>();
        for (String req : requiredEntries) {
            if (!containsIgnoreCase(scan.items, req)) {
                missing.add(req);
            }
        }
        if (missing.isEmpty()) {
            return -1;
        }

        String itemIndentStr = " ".repeat(scan.itemIndent);
        int inserted = 0;

        if (scan.inline) {
            String headerLine = keyIndentStr + rawKey + ":" + (sv.comment.isEmpty() ? "" : " " + sv.comment);
            lines.set(keyLineIndex, headerLine);

            List<String> allItems = new ArrayList<>(scan.items);
            allItems.addAll(missing);
            int insertPos = keyLineIndex + 1;
            for (String item : allItems) {
                lines.add(insertPos++, itemIndentStr + "- " + quoteYaml(item));
                inserted++;
            }
        } else {
            int insertPos = scan.lastItemLineIndex + 1;
            for (String item : missing) {
                lines.add(insertPos++, itemIndentStr + "- " + quoteYaml(item));
                inserted++;
            }
        }

        return inserted;
    }

    private static boolean replaceScalarIfNeeded(
            List<String> lines,
            int index,
            String indentStr,
            String rawKey,
            SplitValue sv,
            String target,
            boolean ignoreCase
    ) {
        String current = unquote(sv.value);
        boolean same = ignoreCase ? current.equalsIgnoreCase(target) : current.equals(target);
        if (same) {
            return false;
        }
        replaceScalar(lines, index, indentStr, rawKey, target, sv.comment);
        return true;
    }

    private static void replaceScalar(
            List<String> lines,
            int index,
            String indentStr,
            String rawKey,
            String newValue,
            String trailingComment
    ) {
        String suffix = trailingComment.isEmpty() ? "" : " " + trailingComment;
        lines.set(index, indentStr + rawKey + ": " + newValue + suffix);
    }

    private static String updateStackAndGetPath(Deque<KeyFrame> stack, int indent, String key) {
        while (!stack.isEmpty() && stack.peek().indent >= indent) {
            stack.pop();
        }
        stack.push(new KeyFrame(indent, key));
        List<String> parts = new ArrayList<>(stack.size());
        for (KeyFrame kf : stack) {
            parts.add(0, kf.key);
        }
        return String.join(".", parts);
    }

    private static boolean isIgnorableLine(String trimmed) {
        return trimmed.isEmpty() || trimmed.startsWith("#") || "---".equals(trimmed) || "...".equals(trimmed);
    }

    private static boolean isListItemLine(String trimmed) {
        return trimmed.equals("-") || trimmed.startsWith("- ") || trimmed.startsWith("-\t");
    }

    private static int countLeadingSpaces(String line) {
        int i = 0;
        while (i < line.length() && line.charAt(i) == ' ') {
            i++;
        }
        return i;
    }

    private static SplitValue splitInlineComment(String raw) {
        boolean inSingle = false;
        boolean inDouble = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\'' && !inDouble) {
                inSingle = !inSingle;
            } else if (c == '"' && !inSingle && (i == 0 || raw.charAt(i - 1) != '\\')) {
                inDouble = !inDouble;
            } else if (c == '#' && !inSingle && !inDouble) {
                if (i == 0 || Character.isWhitespace(raw.charAt(i - 1))) {
                    return new SplitValue(raw.substring(0, i).trim(), raw.substring(i).trim());
                }
            }
        }
        return new SplitValue(raw.trim(), "");
    }

    private static List<String> splitInlineList(String inner) {
        List<String> parts = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inSingle = false;
        boolean inDouble = false;
        for (int i = 0; i < inner.length(); i++) {
            char c = inner.charAt(i);
            if (c == '\'' && !inDouble) {
                inSingle = !inSingle;
                cur.append(c);
            } else if (c == '"' && !inSingle && (i == 0 || inner.charAt(i - 1) != '\\')) {
                inDouble = !inDouble;
                cur.append(c);
            } else if (c == ',' && !inSingle && !inDouble) {
                parts.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        if (cur.length() > 0) {
            parts.add(cur.toString());
        }
        return parts;
    }

    private static String unquote(String s) {
        String t = s.trim();
        if (t.length() >= 2) {
            if ((t.startsWith("\"") && t.endsWith("\"")) || (t.startsWith("'") && t.endsWith("'"))) {
                return t.substring(1, t.length() - 1);
            }
        }
        return t;
    }

    private static String quoteYaml(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static boolean containsIgnoreCase(List<String> list, String value) {
        for (String item : list) {
            if (item.equalsIgnoreCase(value)) {
                return true;
            }
        }
        return false;
    }

    private static boolean listsEqualIgnoreCase(List<String> a, List<String> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            if (!a.get(i).equalsIgnoreCase(b.get(i))) {
                return false;
            }
        }
        return true;
    }

    private static Integer parsePort(String s) {
        try {
            int p = Integer.parseInt(s);
            return (p >= 1 && p <= 65535) ? p : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static void recordChange(List<String> changesOut, String path, String from, String to) {
        if (changesOut != null) {
            changesOut.add(path + ": " + from + " -> " + to);
        }
    }
}
