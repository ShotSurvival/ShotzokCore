package com.shotzok.modpanel;

import com.shotzok.core.StrictYamlConfigLoader;
import com.shotzok.core.text.ConfigText;
import com.shotzok.modpanel.ModPanelHolder.PunishmentType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import org.bukkit.configuration.ConfigurationSection;

/** Read-only snapshot. Never rewrites LiteBans' order-sensitive template IDs. */
public record LiteBansTemplates(Path source, String fingerprint, List<Preset> presets) {
    public record Preset(PunishmentType type, String id, String reason, String duration,
                         List<String> ladder, String permission) {
        public Preset { ladder = List.copyOf(ladder); }
    }

    public static LiteBansTemplates load(Path source) throws IOException {
        byte[] before = boundedBytes(source);
        var loaded = StrictYamlConfigLoader.load(source, 250_000);
        var config = loaded.yaml();
        // Bukkit interprets dots in keys as paths. Validate original keys before
        // traversing its configuration tree so an unsafe ID cannot be flattened.
        var raw = (java.util.Map<?, ?>) new org.yaml.snakeyaml.Yaml(
                new org.yaml.snakeyaml.constructor.SafeConstructor(new org.yaml.snakeyaml.LoaderOptions())).load(loaded.raw());
        for (String root : List.of("ban-templates", "mute-templates")) {
            if (!(raw.get(root) instanceof java.util.Map<?, ?> mapping)) throw new IOException("Missing template mapping: " + root);
            for (Object id : mapping.keySet())
                if (!(id instanceof String key) || !safeId(key)) throw new IOException("Unsafe template name in " + root);
        }
        byte[] after = boundedBytes(source);
        if (!java.util.Arrays.equals(before, after)) throw new IOException("Templates changed while reading");
        List<Preset> entries = new ArrayList<>();
        for (PunishmentType type : List.of(PunishmentType.BAN, PunishmentType.MUTE)) {
            String root = type == PunishmentType.BAN ? "ban-templates" : "mute-templates";
            ConfigurationSection section = config.getConfigurationSection(root);
            if (section == null) throw new IOException("Missing template mapping: " + root);
            if (section.getKeys(false).size() > 255) throw new IOException("Too many templates: " + root);
            for (String id : section.getKeys(false)) {
                if (!safeId(id)) throw new IOException("Unsafe template name in " + root);
                ConfigurationSection template = section.getConfigurationSection(id);
                if (template == null) throw new IOException("Template must be a mapping: " + id);
                String reason = ConfigText.plain(template.getString("reason", id.replace('-', ' ')));
                String duration = template.getString("duration", "");
                List<String> ladder = new ArrayList<>();
                var steps = template.getConfigurationSection("ladder");
                if (steps != null) {
                    // LiteBans stores the highest step first; display the first offense first.
                    for (String step : steps.getKeys(false)) {
                        if (!steps.isConfigurationSection(step)) throw new IOException("Invalid ladder: " + id);
                        ladder.addFirst(steps.getString(step + ".duration", duration));
                    }
                }
                entries.add(new Preset(type, id, reason, duration, ladder,
                        template.getString("permission", "")));
            }
        }
        return new LiteBansTemplates(source, hash(before), List.copyOf(entries));
    }

    public Preset find(PunishmentType type, String id) {
        return presets.stream().filter(p -> p.type() == type && p.id().equals(id)).findFirst().orElse(null);
    }

    public boolean unchanged() {
        try { return fingerprint.equals(hash(boundedBytes(source))); }
        catch (IOException e) { return false; }
    }

    static boolean safeId(String id) {
        return id != null && id.matches("[A-Za-z0-9_!#][A-Za-z0-9_!#/:-]{0,95}");
    }

    private static byte[] boundedBytes(Path path) throws IOException {
        if (Files.isSymbolicLink(path) || !Files.isRegularFile(path) || Files.size(path) > 1_000_000)
            throw new IOException("Templates must be a regular file under 1 MB");
        try (var stream = Files.newInputStream(path)) {
            byte[] bytes = stream.readNBytes(1_000_001);
            if (bytes.length > 1_000_000) throw new IOException("Templates exceed 1 MB");
            return bytes;
        }
    }

    private static String hash(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
