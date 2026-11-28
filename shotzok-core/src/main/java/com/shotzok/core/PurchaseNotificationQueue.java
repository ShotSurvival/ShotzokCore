package com.shotzok.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Store-purchase notifications queued for players who were offline, kept in
 * {@code data/purchase-notifications.yml}.
 *
 * <p>Entries are keyed by UUID when the name resolves, otherwise by an
 * escaped name. A raw lower-cased name was a YAML path: the Bedrock name
 * {@code .noah} became {@code pending..noah} and shared a slot with the Java
 * player {@code noah}. Escaped keys never contain a dot and never equal a
 * Java name, so the two stay apart.
 *
 * <p>The file is read once and then served from memory, so a join no longer
 * parses YAML on the main thread, and every change is written atomically.
 */
public final class PurchaseNotificationQueue {
    private static final String BY_UUID = "players";
    private static final String BY_NAME = "names";
    private static final String LEGACY = "pending";

    private final Path file;
    private final Logger logger;
    private YamlConfiguration data;

    public PurchaseNotificationQueue(Path file, Logger logger) {
        this.file = file;
        this.logger = logger;
    }

    /** Adds a message, trimming the oldest so at most {@code maximum} remain. */
    public void queue(UUID playerId, String playerName, String message, int maximum) {
        YamlConfiguration current = data();
        String path = playerId != null
                ? BY_UUID + "." + playerId
                : BY_NAME + "." + nameKey(playerName);
        List<String> queued = new ArrayList<>(current.getStringList(path + ".messages"));
        int limit = Math.max(1, maximum);
        if (queued.size() >= limit) {
            queued = new ArrayList<>(queued.subList(queued.size() - limit + 1, queued.size()));
        }
        queued.add(message);
        current.set(path + ".name", playerName);
        current.set(path + ".messages", queued);
        save();
    }

    /** Removes and returns everything queued for this player, UUID entries first. */
    public List<String> take(UUID playerId, String playerName) {
        YamlConfiguration current = data();
        List<String> messages = new ArrayList<>();
        boolean changed = false;
        for (String path : List.of(
                BY_UUID + "." + playerId,
                BY_NAME + "." + nameKey(playerName))) {
            if (!current.contains(path)) {
                continue;
            }
            messages.addAll(current.getStringList(path + ".messages"));
            current.set(path, null);
            changed = true;
        }
        if (changed) {
            save();
        }
        return messages;
    }

    /**
     * Lower-cased name with every character outside {@code [a-z0-9_]}
     * written as {@code -xxxx} (its UTF-16 code in hex). Java names are
     * unchanged; {@code .noah} becomes {@code -002enoah}.
     */
    static String nameKey(String playerName) {
        String lower = playerName == null ? "" : playerName.toLowerCase(Locale.ROOT);
        StringBuilder key = new StringBuilder(lower.length() + 8);
        for (int index = 0; index < lower.length(); index++) {
            char character = lower.charAt(index);
            if ((character >= 'a' && character <= 'z')
                    || (character >= '0' && character <= '9')
                    || character == '_') {
                key.append(character);
            } else {
                key.append('-').append(String.format(Locale.ROOT, "%04x", (int) character));
            }
        }
        return key.toString();
    }

    private YamlConfiguration data() {
        if (data != null) {
            return data;
        }
        YamlConfiguration loaded = new YamlConfiguration();
        if (Files.isRegularFile(file)) {
            try {
                loaded.loadFromString(Files.readString(file, StandardCharsets.UTF_8));
            } catch (Exception exception) {
                Path aside = file.resolveSibling(
                        file.getFileName() + ".corrupt-" + System.currentTimeMillis());
                try {
                    Files.move(file, aside);
                    logger.severe("Could not read " + file.getFileName() + " ("
                            + exception.getMessage() + "); moved it to "
                            + aside.getFileName() + " and started an empty queue.");
                } catch (IOException moveFailure) {
                    logger.severe("Could not read " + file.getFileName() + " ("
                            + exception.getMessage() + ") or move it aside ("
                            + moveFailure.getMessage() + "); queued notifications are unavailable.");
                }
                loaded = new YamlConfiguration();
            }
        }
        migrateLegacy(loaded);
        data = loaded;
        return data;
    }

    /**
     * Moves entries from the old {@code pending.<lower name>} layout to escaped
     * name keys, using the stored display name. (Bukkit resolved the empty
     * segment in {@code pending..noah} to the section itself, which is how the
     * Bedrock and Java entries ended up sharing one slot.)
     */
    private static void migrateLegacy(YamlConfiguration loaded) {
        ConfigurationSection legacy = loaded.getConfigurationSection(LEGACY);
        if (legacy == null) {
            return;
        }
        List<ConfigurationSection> entries = new ArrayList<>();
        collectLegacyEntries(legacy, entries);
        for (ConfigurationSection entry : entries) {
            String name = entry.getString("name", entry.getName());
            String path = BY_NAME + "." + nameKey(name);
            List<String> merged = new ArrayList<>(loaded.getStringList(path + ".messages"));
            merged.addAll(entry.getStringList("messages"));
            loaded.set(path + ".name", name);
            loaded.set(path + ".messages", merged);
        }
        loaded.set(LEGACY, null);
    }

    private static void collectLegacyEntries(
            ConfigurationSection section, List<ConfigurationSection> entries) {
        // getValues, not getConfigurationSection(key): an empty key would
        // resolve to this section again and recurse forever.
        for (Object value : section.getValues(false).values()) {
            if (!(value instanceof ConfigurationSection child)) {
                continue;
            }
            if (child.isList("messages")) {
                entries.add(child);
            } else {
                collectLegacyEntries(child, entries);
            }
        }
    }

    private void save() {
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            AtomicConfigWriter.writeUtf8(file, data.saveToString());
        } catch (IOException exception) {
            logger.warning("Could not save purchase notifications: " + exception.getMessage());
        }
    }
}
