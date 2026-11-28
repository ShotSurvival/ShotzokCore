package com.shotzok.configdesign;

import com.shotzok.core.StrictYamlConfigLoader;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

public final class C1ConfigTestSupport {
    private C1ConfigTestSupport() {
    }

    public static byte[] resource(String name) throws Exception {
        try (InputStream input = C1ConfigTestSupport.class
                .getClassLoader().getResourceAsStream(name)) {
            if (input == null) {
                throw new AssertionError("Missing test resource: " + name);
            }
            if (name.endsWith(".gz")) {
                try (GZIPInputStream gzip = new GZIPInputStream(input)) {
                    return gzip.readAllBytes();
                }
            }
            return input.readAllBytes();
        }
    }

    public static byte[] productionTemplate(String name) throws Exception {
        return Files.readAllBytes(repositoryRoot()
                .resolve("production-configs")
                .resolve(name));
    }

    public static YamlConfiguration parse(String name, byte[] bytes)
            throws Exception {
        return StrictYamlConfigLoader.parse(
                name,
                new String(bytes, StandardCharsets.UTF_8)).yaml();
    }

    public static Map<String, Object> leaves(ConfigurationSection config) {
        Map<String, Object> values = new LinkedHashMap<>();
        for (String path : config.getKeys(true)) {
            if (!config.isConfigurationSection(path)) {
                values.put(path, config.get(path));
            }
        }
        return values;
    }

    public static Map<String, Object> subtree(
            ConfigurationSection config,
            String root
    ) {
        Map<String, Object> values = new LinkedHashMap<>();
        String prefix = root + ".";
        for (Map.Entry<String, Object> entry : leaves(config).entrySet()) {
            if (entry.getKey().startsWith(prefix)) {
                values.put(entry.getKey(), entry.getValue());
            }
        }
        return values;
    }

    public static void canonicalizeMessages(
            YamlConfiguration source,
            boolean tpa
    ) {
        ConfigurationSection messages = source.getConfigurationSection("messages");
        if (messages == null) {
            throw new AssertionError("Missing messages section");
        }
        Set<String> controls = tpa
                ? Set.of("use-actionbar", "prefix")
                : Set.of("prefix");
        for (String key : List.copyOf(messages.getKeys(false))) {
            if (controls.contains(key)) {
                continue;
            }
            String text = messages.getString(key);
            source.set("messages." + key, null);
            source.set("messages." + key + ".text", text);
            source.set(
                    "messages." + key + ".delivery",
                    tpa && Set.of("incoming-tpa", "incoming-tpahere").contains(key)
                            ? "CHAT"
                            : tpa ? "ACTION_BAR" : "CHAT");
        }
    }

    public static void canonicalizeLore(
            YamlConfiguration source,
            boolean tpa
    ) {
        for (String path : List.copyOf(source.getKeys(true))) {
            if (!path.endsWith(".lore") || !(source.get(path) instanceof List<?> raw)) {
                continue;
            }
            List<String> normalized = raw.stream()
                    .filter(java.util.Objects::nonNull)
                    .map(String::valueOf)
                    .map(line -> tpa
                            && path.startsWith("composer-fallback.")
                            && line.isEmpty() ? " " : line)
                    .toList();
            source.set(path, normalized);
        }
    }

    public static String sha256(byte[] bytes) throws Exception {
        return java.util.HexFormat.of().withUpperCase()
                .formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static Path repositoryRoot() {
        Path working = Path.of("").toAbsolutePath().normalize();
        for (Path candidate : List.of(working, working.resolve("..").normalize())) {
            if (Files.isRegularFile(candidate.resolve("docs/CONFIG-DESIGN.md"))) {
                return candidate;
            }
        }
        throw new AssertionError("Repository root is unavailable");
    }
}
