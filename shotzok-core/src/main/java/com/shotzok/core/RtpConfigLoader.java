package com.shotzok.core;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

final class RtpConfigLoader {
    static final String RESOURCE_NAME = "rtp-portals.yml";
    static final int CURRENT_VERSION = 3;
    private static final List<String> COMMAND_MESSAGES = List.of(
            "player-only",
            "disabled",
            "no-permission",
            "usage",
            "busy",
            "unavailable",
            "cooldown",
            "warmup",
            "searching",
            "cancelled-movement",
            "cancelled-damage",
            "cancelled",
            "failed",
            "success");

    private final Path file;
    private final OwnerConfigLoader configLoader;

    RtpConfigLoader(ShotzokCorePlugin plugin) {
        this.file = plugin.getDataFolder().toPath().resolve(RESOURCE_NAME);
        this.configLoader = new OwnerConfigLoader(
                plugin,
                OwnerConfigProfile.RTP,
                RtpConfigLoader::migrate);
    }

    RtpLoadedConfig load() throws IOException {
        return configLoader.loadInitialValidated(this::decode);
    }

    Path file() {
        return file;
    }

    RtpLoadedConfig updatePortals(OwnerConfigLoader.ConfigMutation mutation)
            throws IOException {
        return configLoader.updateTopLevelSectionsValidated(
                List.of("portals"),
                mutation,
                this::decode);
    }

    private RtpLoadedConfig decode(YamlConfiguration yaml) throws IOException {
        return new RtpLoadedConfig(parse(yaml), yaml);
    }

    static void migrate(
            YamlConfiguration current,
            YamlConfiguration defaults
    ) throws IOException {
        int version = current.contains("config-version")
                ? integer(current, "config-version", 1)
                : 1;
        if (version < 1 || version > CURRENT_VERSION) {
            throw new IOException("Unsupported rtp-portals.yml config-version: " + version);
        }
        if (version == CURRENT_VERSION) {
            return;
        }
        boolean commandAddedByMigration = false;
        if (version < 2) {
            boolean commandMissing = !current.contains("command");
            commandAddedByMigration = commandMissing;
            for (String path : List.of(
                    "command",
                    "engine",
                    "cooldown-store",
                    "defaults.cancel-on-damage",
                    "messages.busy",
                    "messages.unavailable",
                    "messages.cancelled-damage",
                    "messages.cancelled-timeout")) {
                if (!current.contains(path) && defaults.contains(path)) {
                    current.set(path, defaults.get(path));
                }
            }
            if (commandMissing) {
                current.set(
                        "command.target-center-x",
                        integer(current, "defaults.target-center-x", 0));
                current.set(
                        "command.target-center-z",
                        integer(current, "defaults.target-center-z", 0));
                current.set(
                        "command.target-size",
                        integer(current, "defaults.target-size", 200));
                current.set(
                        "command.min-y",
                        integer(current, "defaults.min-y", -64));
                current.set(
                        "command.max-y",
                        integer(current, "defaults.max-y", 320));
                current.set(
                        "command.warmup-seconds",
                        integer(current, "defaults.warmup-seconds", 0));
                current.set(
                        "command.cooldown-seconds",
                        integer(current, "defaults.cooldown-seconds", 60));
            }
            if (current.contains("defaults.search-attempts")) {
                current.set(
                        "engine.search-attempts",
                        integer(current, "defaults.search-attempts", 48));
            }
            if (current.contains("defaults.trigger-debounce-seconds")) {
                current.set(
                        "engine.trigger-debounce-seconds",
                        integer(current, "defaults.trigger-debounce-seconds", 3));
            }
        }
        if (version < 3) {
            if (current.isConfigurationSection("defaults")
                    && !current.contains("defaults.minimum-distance-from-center")) {
                current.set(
                        "defaults.minimum-distance-from-center",
                        defaults.getInt("defaults.minimum-distance-from-center", 0));
            }
            if (current.isConfigurationSection("command")
                    && (!current.contains("command.minimum-distance-from-center")
                    || commandAddedByMigration)) {
                int targetSize = integer(current, "command.target-size", 200);
                int shippedMinimum = defaults.getInt(
                        "command.minimum-distance-from-center", 0);
                current.set(
                        "command.minimum-distance-from-center",
                        Math.min(shippedMinimum, Math.max(0, targetSize / 2)));
            }
        }
        current.set("config-version", CURRENT_VERSION);
    }

    private RtpConfigurationSnapshot parse(YamlConfiguration yaml) throws IOException {
        boolean enabled = bool(yaml, "enabled", true);
        RtpSafetySnapshot safety = new RtpSafetySnapshot(
                integer(yaml, "safety.minimum-teleport-y", 65),
                bool(yaml, "safety.avoid-leaves", true),
                unsafeGround(yaml));
        int attempts = integer(yaml, "engine.search-attempts", 48);
        int timeout = integer(yaml, "engine.timeout-seconds", 30);
        int capacity = integer(yaml, "engine.maximum-concurrent-requests", 32);
        int debounce = integer(yaml, "engine.trigger-debounce-seconds", 3);
        // Code default only (not in the shipped file): true keeps generating
        // unexplored candidates; false probes pregenerated terrain only.
        boolean generateChunks = bool(yaml, "engine.generate-chunks", true);
        int busy = integer(yaml, "cooldown-store.busy-timeout-millis", 5_000);
        int queue = integer(yaml, "cooldown-store.queue-capacity", 256);
        int cleanup = integer(yaml, "cooldown-store.cleanup-interval-minutes", 30);
        RtpCommandSnapshot command = command(yaml);
        List<RtpPortalDefinition> portals = portals(yaml);
        try {
            return new RtpConfigurationSnapshot(
                    enabled,
                    command,
                    safety,
                    portals,
                    attempts,
                    timeout,
                    capacity,
                    debounce,
                    busy,
                    queue,
                    cleanup,
                    generateChunks,
                    new RtpRankBenefits(
                            yaml.contains("rank-benefits.permission") ? requiredString(yaml, "rank-benefits.permission")
                                    : RtpRankBenefits.DEFAULTS.permission(),
                            integer(yaml, "rank-benefits.non-rank-cooldown-seconds", 60)));
        } catch (IllegalArgumentException exception) {
            throw new IOException("Unsafe RTP engine configuration: "
                    + exception.getMessage(), exception);
        }
    }

    private RtpCommandSnapshot command(YamlConfiguration yaml) throws IOException {
        Map<String, String> messages = new LinkedHashMap<>();
        Map<String, RtpMessageDelivery> delivery = new LinkedHashMap<>();
        messages.put("prefix", requiredString(yaml, "command.messages.prefix"));
        for (String key : COMMAND_MESSAGES) {
            messages.put(key, requiredString(yaml, "command.messages." + key));
            String raw = requiredString(yaml, "command.delivery." + key);
            try {
                delivery.put(
                        key,
                        RtpMessageDelivery.valueOf(raw.trim().toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException exception) {
                throw new IOException(
                        "Invalid RTP command delivery for '" + key
                                + "': expected ACTION_BAR, CHAT, or DISABLED.",
                        exception);
            }
        }
        RtpTargetProfile target;
        try {
            target = new RtpTargetProfile(
                    "command",
                    requiredString(yaml, "command.target-world"),
                    integer(yaml, "command.target-center-x", 0),
                    integer(yaml, "command.target-center-z", 0),
                    integer(yaml, "command.target-size", 200),
                    integer(yaml, "command.minimum-distance-from-center", 0),
                    integer(yaml, "command.min-y", -64),
                    integer(yaml, "command.max-y", 320),
                    integer(yaml, "command.warmup-seconds", 0),
                    integer(yaml, "command.cooldown-seconds", 60),
                    bool(yaml, "command.cancel-on-damage", true));
            return new RtpCommandSnapshot(
                    bool(yaml, "command.enabled", true),
                    requiredString(yaml, "command.permission"),
                    target,
                    messages,
                    delivery);
        } catch (IllegalArgumentException exception) {
            throw new IOException("Unsafe /rtp command configuration: "
                    + exception.getMessage(), exception);
        }
    }

    private List<RtpPortalDefinition> portals(YamlConfiguration yaml) throws IOException {
        ConfigurationSection section = yaml.getConfigurationSection("portals");
        if (section == null) {
            return List.of();
        }
        List<RtpPortalDefinition> loaded = new ArrayList<>();
        for (String id : section.getKeys(false)) {
            String path = "portals." + id;
            if (!bool(yaml, path + ".enabled", true)) {
                continue;
            }
            try {
                String sourceWorld = requiredString(yaml, path + ".source-world");
                String targetWorld = requiredString(yaml, path + ".target-world");
                int firstTargetY = integer(
                        yaml,
                        path + ".min-y",
                        integer(yaml, "defaults.min-y", -64));
                int secondTargetY = integer(
                        yaml,
                        path + ".max-y",
                        integer(yaml, "defaults.max-y", 320));
                RtpTargetProfile target = new RtpTargetProfile(
                        id,
                        targetWorld,
                        integer(
                                yaml,
                                path + ".target-center-x",
                                integer(yaml, "defaults.target-center-x", 0)),
                        integer(
                                yaml,
                                path + ".target-center-z",
                                integer(yaml, "defaults.target-center-z", 0)),
                        integer(
                                yaml,
                                path + ".target-size",
                                integer(yaml, "defaults.target-size", 200)),
                        integer(
                                yaml,
                                path + ".minimum-distance-from-center",
                                integer(yaml, "defaults.minimum-distance-from-center", 0)),
                        Math.min(firstTargetY, secondTargetY),
                        Math.max(firstTargetY, secondTargetY),
                        integer(
                                yaml,
                                path + ".warmup-seconds",
                                integer(yaml, "defaults.warmup-seconds", 0)),
                        integer(
                                yaml,
                                path + ".cooldown-seconds",
                                integer(yaml, "defaults.cooldown-seconds", 60)),
                        bool(
                                yaml,
                                path + ".cancel-on-damage",
                                bool(yaml, "defaults.cancel-on-damage", false)));
                loaded.add(new RtpPortalDefinition(
                        id,
                        sourceWorld,
                        integer(yaml, path + ".min.x", 0),
                        integer(yaml, path + ".min.y", 0),
                        integer(yaml, path + ".min.z", 0),
                        integer(yaml, path + ".max.x", 0),
                        integer(yaml, path + ".max.y", 0),
                        integer(yaml, path + ".max.z", 0),
                        string(
                                yaml,
                                path + ".permission",
                                permissionFor(yaml, id)),
                        target));
            } catch (IOException | IllegalArgumentException exception) {
                throw new IOException(
                        "Unsafe RTP portal '" + id + "': "
                                + exception.getMessage(),
                        exception);
            }
        }
        loaded.sort(Comparator.comparing(
                RtpPortalDefinition::id, String.CASE_INSENSITIVE_ORDER));
        return List.copyOf(loaded);
    }

    private static Set<Material> unsafeGround(YamlConfiguration yaml) throws IOException {
        if (!yaml.isList("safety.unsafe-ground")) {
            throw new IOException("safety.unsafe-ground must be a list.");
        }
        Set<Material> materials = new HashSet<>();
        for (String raw : yaml.getStringList("safety.unsafe-ground")) {
            Material material = Material.matchMaterial(raw);
            if (material == null) {
                throw new IOException("Unknown unsafe RTP material: " + raw);
            }
            materials.add(material);
        }
        return Set.copyOf(materials);
    }

    private static String permissionFor(YamlConfiguration yaml, String id)
            throws IOException {
        return string(
                yaml,
                "defaults.permission-template",
                "shotzokcore.rtpportal.use").replace("%id%", id);
    }

    private static String requiredString(YamlConfiguration yaml, String path)
            throws IOException {
        if (!yaml.isString(path)) {
            throw new IOException("RTP config value must be text: " + path);
        }
        String value = yaml.getString(path);
        if (value == null || value.isBlank() || value.length() > 1_024) {
            throw new IOException("RTP config text is empty or too long: " + path);
        }
        return value;
    }

    private static String string(
            YamlConfiguration yaml,
            String path,
            String fallback
    ) throws IOException {
        if (!yaml.contains(path)) {
            return fallback;
        }
        if (!yaml.isString(path)) {
            throw new IOException("RTP config value must be text: " + path);
        }
        String value = yaml.getString(path);
        if (value == null || value.length() > 1_024) {
            throw new IOException("RTP config text is invalid: " + path);
        }
        return value;
    }

    private static int integer(YamlConfiguration yaml, String path, int fallback)
            throws IOException {
        if (!yaml.contains(path)) {
            return fallback;
        }
        if (!yaml.isInt(path)) {
            throw new IOException("RTP config value must be an integer: " + path);
        }
        return yaml.getInt(path);
    }

    private static boolean bool(
            YamlConfiguration yaml,
            String path,
            boolean fallback
    ) throws IOException {
        if (!yaml.contains(path)) {
            return fallback;
        }
        if (!yaml.isBoolean(path)) {
            throw new IOException("RTP config value must be true/false: " + path);
        }
        return yaml.getBoolean(path);
    }

}
