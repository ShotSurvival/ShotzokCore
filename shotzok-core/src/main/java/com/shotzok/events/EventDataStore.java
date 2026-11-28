package com.shotzok.events;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;

final class EventDataStore {
    private final File presetsFile;
    private final File kitsFile;
    private final Logger logger;
    private final Map<String, EventPreset> presets = new LinkedHashMap<>();
    private final Map<String, EventKit> kits = new LinkedHashMap<>();
    private boolean presetsHealthy = true;
    private boolean kitsHealthy = true;

    EventDataStore(File pluginDataFolder, Logger logger) {
        File folder = new File(new File(pluginDataFolder, "data"), "events");
        this.presetsFile = new File(folder, "presets.yml");
        this.kitsFile = new File(folder, "kits.yml");
        this.logger = logger;
    }

    void load() {
        presets.clear();
        kits.clear();
        presetsHealthy = true;
        kitsHealthy = true;
        loadPresets();
        loadKits();
    }

    Collection<EventPreset> presets() {
        return presets.values().stream()
                .sorted(Comparator.comparing(EventPreset::name, String.CASE_INSENSITIVE_ORDER))
                .map(EventPreset::copy)
                .toList();
    }

    Collection<EventKit> kits() {
        return kits.values().stream()
                .sorted(Comparator.comparing(EventKit::name, String.CASE_INSENSITIVE_ORDER))
                .map(EventKit::copy)
                .toList();
    }

    EventPreset preset(String id) {
        EventPreset preset = presets.get(normalizeId(id));
        return preset == null ? null : preset.copy();
    }

    EventKit kit(String id) {
        EventKit kit = kits.get(normalizeId(id));
        return kit == null ? null : kit.copy();
    }

    EventPreset savePreset(EventPreset source) throws IOException {
        EventPreset preset = source.copy();
        if (preset.id().isBlank()) {
            preset.setId(uniqueId(preset.name(), presets.keySet()));
        }
        ensureHealthy(presetsHealthy, "presets");
        EventPreset previous = presets.put(preset.id(), preset);
        try {
            savePresets();
        } catch (IOException exception) {
            if (previous == null) presets.remove(preset.id());
            else presets.put(previous.id(), previous);
            throw exception;
        }
        return preset.copy();
    }

    EventKit saveKit(EventKit source) throws IOException {
        EventKit kit = source.copy();
        if (kit.id().isBlank()) {
            kit.setId(uniqueId(kit.name(), kits.keySet()));
        }
        ensureHealthy(kitsHealthy, "kits");
        EventKit previous = kits.put(kit.id(), kit);
        try {
            saveKits();
        } catch (IOException exception) {
            if (previous == null) kits.remove(kit.id());
            else kits.put(previous.id(), previous);
            throw exception;
        }
        return kit.copy();
    }

    boolean deletePreset(String id) throws IOException {
        ensureHealthy(presetsHealthy, "presets");
        EventPreset removed = presets.remove(normalizeId(id));
        if (removed == null) {
            return false;
        }
        try {
            savePresets();
        } catch (IOException exception) {
            presets.put(removed.id(), removed);
            throw exception;
        }
        return true;
    }

    boolean deleteKit(String id) throws IOException {
        String normalized = normalizeId(id);
        if (presets.values().stream().anyMatch(preset -> preset.kitId().equals(normalized))) {
            return false;
        }
        ensureHealthy(kitsHealthy, "kits");
        EventKit removed = kits.remove(normalized);
        if (removed == null) {
            return false;
        }
        try {
            saveKits();
        } catch (IOException exception) {
            kits.put(removed.id(), removed);
            throw exception;
        }
        return true;
    }

    SetView ids() {
        return new SetView(
                java.util.Set.copyOf(presets.keySet()),
                java.util.Set.copyOf(kits.keySet()));
    }

    private void loadPresets() {
        YamlConfiguration yaml = loadYaml(presetsFile, "event presets");
        if (yaml == null) {
            presetsHealthy = false;
            return;
        }
        ConfigurationSection root = yaml.getConfigurationSection("presets");
        if (root == null) return;
        for (String id : root.getKeys(false)) {
            String path = "presets." + id;
            EventPreset preset = new EventPreset(
                    id,
                    yaml.getString(path + ".name", id),
                    yaml.getString(path + ".world.theme", "plains"),
                    yaml.contains(path + ".world.seed") ? yaml.getLong(path + ".world.seed") : null,
                    yaml.getInt(path + ".border.start-radius", 500),
                    yaml.getInt(path + ".border.minimum-radius", 25),
                    yaml.getInt(path + ".border.shrink-delay-seconds", 120),
                    yaml.getInt(path + ".border.shrink-blocks", 25),
                    yaml.getInt(path + ".border.shrink-interval-seconds", 30),
                    yaml.getString(path + ".kit", ""),
                    yaml.getInt(path + ".players.minimum", 2),
                    yaml.getInt(path + ".players.maximum", 50),
                    yaml.getInt(path + ".players.maximum-winners", 1),
                    yaml.getInt(path + ".join-seconds", 300),
                    yaml.getBoolean(path + ".rules.allow-ender-pearls", false),
                    yaml.getBoolean(path + ".rules.allow-block-break", true),
                    yaml.getBoolean(path + ".rules.allow-block-place", true),
                    yaml.getInt(path + ".disconnect-grace-seconds", 60),
                    DisconnectPolicy.parse(yaml.getString(path + ".disconnect-policy", "ELIMINATE")),
                    yaml.getStringList(path + ".winner-commands"));
            presets.put(preset.id(), preset);
        }
    }

    private void loadKits() {
        YamlConfiguration yaml = loadYaml(kitsFile, "event kits");
        if (yaml == null) {
            kitsHealthy = false;
            return;
        }
        ConfigurationSection root = yaml.getConfigurationSection("kits");
        if (root == null) return;
        for (String id : root.getKeys(false)) {
            String path = "kits." + id;
            EventKit kit = new EventKit(
                    id,
                    yaml.getString(path + ".name", id),
                    itemArray(yaml.getList(path + ".storage"), 36),
                    itemArray(yaml.getList(path + ".armor"), 4),
                    yaml.getItemStack(path + ".offhand"));
            kits.put(normalizeId(id), kit);
        }
    }

    private void savePresets() throws IOException {
        YamlConfiguration yaml = new YamlConfiguration();
        for (EventPreset preset : presets.values()) {
            String path = "presets." + preset.id();
            yaml.set(path + ".name", preset.name());
            yaml.set(path + ".world.theme", preset.themeId());
            yaml.set(path + ".world.seed", preset.seed());
            yaml.set(path + ".border.start-radius", preset.startRadius());
            yaml.set(path + ".border.minimum-radius", preset.minimumRadius());
            yaml.set(path + ".border.shrink-delay-seconds", preset.shrinkDelaySeconds());
            yaml.set(path + ".border.shrink-blocks", preset.shrinkBlocks());
            yaml.set(path + ".border.shrink-interval-seconds", preset.shrinkIntervalSeconds());
            yaml.set(path + ".kit", preset.kitId());
            yaml.set(path + ".players.minimum", preset.minimumPlayers());
            yaml.set(path + ".players.maximum", preset.maximumPlayers());
            yaml.set(path + ".players.maximum-winners", preset.maximumWinners());
            yaml.set(path + ".join-seconds", preset.joinSeconds());
            yaml.set(path + ".rules.allow-ender-pearls", preset.allowEnderPearls());
            yaml.set(path + ".rules.allow-block-break", preset.allowBlockBreak());
            yaml.set(path + ".rules.allow-block-place", preset.allowBlockPlace());
            yaml.set(path + ".disconnect-grace-seconds", preset.disconnectGraceSeconds());
            yaml.set(path + ".disconnect-policy", preset.disconnectPolicy().name());
            yaml.set(path + ".winner-commands", preset.winnerCommands());
        }
        atomicSave(yaml, presetsFile);
    }

    private void saveKits() throws IOException {
        YamlConfiguration yaml = new YamlConfiguration();
        for (EventKit kit : kits.values()) {
            String path = "kits." + kit.id();
            yaml.set(path + ".name", kit.name());
            yaml.set(path + ".storage", Arrays.asList(kit.storage()));
            yaml.set(path + ".armor", Arrays.asList(kit.armor()));
            yaml.set(path + ".offhand", kit.offhand());
        }
        atomicSave(yaml, kitsFile);
    }

    private void atomicSave(YamlConfiguration yaml, File target) throws IOException {
        File parent = target.getParentFile();
        if (parent != null) Files.createDirectories(parent.toPath());
        File temporary = new File(parent, target.getName() + "." + UUID.randomUUID() + ".tmp");
        yaml.save(temporary);
        try {
            Files.move(temporary.toPath(), target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary.toPath());
        }
    }

    private YamlConfiguration loadYaml(File file, String description) {
        YamlConfiguration yaml = new YamlConfiguration();
        if (!file.isFile()) return yaml;
        try {
            yaml.load(file);
            return yaml;
        } catch (IOException | InvalidConfigurationException exception) {
            logger.severe("Could not load " + description + " from " + file + ": " + exception.getMessage());
            return null;
        }
    }

    private void ensureHealthy(boolean healthy, String description) throws IOException {
        if (!healthy) {
            throw new IOException("Refusing to overwrite malformed " + description + " data");
        }
    }

    private static ItemStack[] itemArray(List<?> source, int size) {
        ItemStack[] result = new ItemStack[size];
        if (source == null) return result;
        for (int index = 0; index < Math.min(size, source.size()); index++) {
            Object value = source.get(index);
            if (value instanceof ItemStack item) result[index] = item.clone();
        }
        return result;
    }

    private static String uniqueId(String name, Collection<String> existing) {
        String base = normalizeId(name).replaceAll("[^a-z0-9_-]", "-").replaceAll("-+", "-");
        base = base.replaceAll("^-|-$", "");
        if (base.isBlank()) base = "event";
        String candidate = base;
        int suffix = 2;
        while (existing.contains(candidate)) candidate = base + "-" + suffix++;
        return candidate;
    }

    private static String normalizeId(String id) {
        return id == null ? "" : id.trim().toLowerCase(Locale.ROOT);
    }

    record SetView(java.util.Set<String> presets, java.util.Set<String> kits) {
    }
}
