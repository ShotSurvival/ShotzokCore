package com.shotzok.core;

import com.shotzok.core.gui.GuiConfigValidation;
import com.shotzok.core.sound.ConfiguredSoundAdapter;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import java.io.IOException;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.block.Biome;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/** Publication checks for the Phase C6 world and travel owner configs. */
public final class WorldTravelConfigValidation {
    private static final Set<String> LOCATION_FIELDS = Set.of(
            "x", "y", "z", "yaw", "pitch");

    private WorldTravelConfigValidation() {
    }

    public static YamlConfiguration spawn(YamlConfiguration candidate)
            throws IOException {
        location(candidate, "spawn", false);
        if (mapping(candidate, EndEntityExit.ROOT) != null) {
            optionalBoolean(candidate, EndEntityExit.ROOT + ".enabled");
            String path = EndEntityExit.ROOT + ".location";
            location(candidate, path, false);
            if (candidate.getBoolean(EndEntityExit.ROOT + ".enabled", false)
                    && !candidate.contains(path + ".x")) throw new IOException("Enabled End entity exit needs a complete location");
            messages(candidate, EndEntityExit.ROOT + ".messages");
            for (String field : List.of("x", "z"))
                if (candidate.contains(path + "." + field) && Math.abs(candidate.getDouble(path + "." + field)) > 29_999_984)
                    throw new IOException("End entity exit is outside supported world coordinates");
            for (String field : List.of("yaw", "pitch"))
                if (candidate.contains(path + "." + field) && !Float.isFinite((float) candidate.getDouble(path + "." + field)))
                    throw new IOException("Invalid End entity exit rotation");
        }
        nonNegativeInteger(candidate, "teleport.warmup-seconds");
        nonNegativeInteger(candidate, "teleport.cooldown-seconds");
        optionalBoolean(candidate, "teleport.cancel-on-damage");
        permissionRules(candidate, "teleport.cooldown-permissions", "seconds");
        sounds(candidate, "teleport.sounds");
        optionalBoolean(candidate, "first-join-spawn.enabled");
        messages(candidate, "messages");
        return candidate;
    }

    public static YamlConfiguration homes(YamlConfiguration candidate)
            throws IOException {
        nonNegativeInteger(candidate, "limits.default");
        permissionRules(candidate, "limits.permission-limits", "homes");
        optionalBoolean(candidate, "client-support.dialogs.enabled");
        nonNegativeInteger(candidate, "client-support.dialogs.minimum-protocol");
        nonNegativeInteger(candidate, "teleport.warmup-seconds");
        nonNegativeInteger(candidate, "teleport.cooldown-seconds");
        optionalBoolean(candidate, "teleport.cancel-on-damage");
        permissionRules(candidate, "teleport.cooldown-permissions", "seconds");
        sounds(candidate, "teleport.sounds");

        positiveInteger(candidate, "dialog.button-width");
        positiveInteger(candidate, "dialog.columns");
        textList(candidate, "dialog.delete-body");
        int size = candidate.contains("fallback-gui.size")
                ? GuiConfigValidation.inventorySize(candidate, "fallback-gui.size")
                : 27;
        if (candidate.contains("fallback-gui.home-slots")) {
            GuiConfigValidation.slots(candidate, "fallback-gui.home-slots", size);
        }
        for (String path : List.of(
                "fallback-gui.detail.teleport-slot",
                "fallback-gui.detail.rename-slot",
                "fallback-gui.detail.delete-slot",
                "fallback-gui.detail.back-slot",
                "fallback-gui.delete.confirm-slot",
                "fallback-gui.delete.cancel-slot")) {
            if (candidate.contains(path)) {
                GuiConfigValidation.slot(candidate, path, size);
            }
        }
        for (String path : List.of(
                "fallback-gui.home-material",
                "fallback-gui.new-home-material",
                "fallback-gui.teleport-material",
                "fallback-gui.rename-material",
                "fallback-gui.delete-material",
                "fallback-gui.back-material",
                "fallback-gui.filler.material",
                "locked-homes.item.material")) {
            if (candidate.contains(path)) {
                GuiConfigValidation.material(candidate, path);
            }
        }
        textList(candidate, "fallback-gui.rename-lore");
        textList(candidate, "locked-homes.item.lore");
        optionalBoolean(candidate, "fallback-gui.filler.enabled");
        optionalBoolean(candidate, "locked-homes.enabled");
        nonNegativeInteger(candidate, "locked-homes.display-slots");
        if (candidate.contains("locked-homes.sound")) {
            ConfiguredSoundAdapter.read(candidate, "locked-homes.sound");
        }
        messages(candidate, "messages");
        return candidate;
    }

    public static YamlConfiguration doubleJump(YamlConfiguration candidate)
            throws IOException {
        optionalBoolean(candidate, "enabled");
        nonNegativeInteger(candidate, "cooldown-millis");
        ConfigurationSection regions = mapping(candidate, "regions");
        if (regions != null) {
            for (String id : regions.getKeys(false)) {
                if (!id.matches("[a-z0-9_-]{1,64}")) {
                    throw new IOException("Invalid double-jump region identifier: " + id);
                }
                cuboid(candidate, "regions." + id);
            }
        }
        ConfigurationSection tiers = mapping(candidate, "tiers");
        if (tiers != null) {
            for (String id : tiers.getKeys(false)) {
                String root = "tiers." + id;
                optionalBoolean(candidate, root + ".enabled");
                optionalText(candidate, root + ".permission");
                integer(candidate, root + ".priority");
                finite(candidate, root + ".forward-strength");
                finite(candidate, root + ".upward-strength");
            }
        }
        if (candidate.contains("effects.sound")) {
            ConfiguredSoundAdapter.read(candidate, "effects.sound");
        }
        optionalBoolean(candidate, "effects.particles.enabled");
        nonNegativeInteger(candidate, "effects.particles.count");
        if (candidate.contains("effects.particles.particle")) {
            String particle = requiredText(candidate, "effects.particles.particle");
            try {
                Particle.valueOf(particle);
            } catch (IllegalArgumentException exception) {
                throw new IOException("Invalid double-jump particle: " + particle, exception);
            }
        }
        messages(candidate, "messages");
        return candidate;
    }

    public static YamlConfiguration events(YamlConfiguration candidate)
            throws IOException {
        integer(candidate, "config-version");
        if (candidate.getInt("config-version", 0) < 1) {
            throw new IOException("events.yml config-version is unsupported.");
        }
        positiveInteger(candidate, "limits.maximum-name-length");
        nonNegativeInteger(candidate, "world-generation.preload-chunk-radius");
        integer(candidate, "world-generation.time");
        nonNegativeInteger(candidate, "world-generation.border-warning-distance");
        integerList(candidate, "join.countdown-broadcast-seconds", 0);
        positiveInteger(candidate, "live.countdown-seconds");
        integerList(candidate, "live.countdown-sound-seconds", 0);
        optionalBoolean(candidate, "live.smooth-border");
        nonNegativeNumber(candidate, "live.border-damage-per-block");
        nonNegativeNumber(candidate, "live.border-safe-zone");
        boundedEventInteger(candidate, "combat.kill-credit-seconds", 1, 300);
        boundedEventInteger(candidate, "ground-removal.blocks-per-tick", 256, 65536);
        boundedEventInteger(candidate, "celebration.duration-seconds", 0, 60);
        boundedEventInteger(candidate, "celebration.fireworks.color", 0, 0xFFFFFF);
        optionalBoolean(candidate, "celebration.fireworks.enabled");
        for (String path : List.of("combat.kills-actionbar", "celebration.title", "celebration.subtitle", "celebration.actionbar")) {
            if (candidate.contains(path)) requiredText(candidate, path);
        }
        textList(candidate, "pre-game.allowed-commands");
        textList(candidate, "live.allowed-commands");
        textList(candidate, "defaults.winner-commands");
        eventDefaults(candidate);
        if (candidate.contains("menus.tournament-builder.first-to.slot")) {
            integer(candidate, "menus.tournament-builder.first-to.slot");
            int slot = candidate.getInt(
                    "menus.tournament-builder.first-to.slot");
            if (slot < 0 || slot >= 27
                    || Set.of(11, 13, 15, 18, 22).contains(slot)) {
                throw new IOException(
                        "Tournament first-to slot must be an unused slot from 0-26.");
            }
        }

        ConfigurationSection themes = mapping(candidate, "world-themes");
        if (themes != null) {
            for (String id : themes.getKeys(false)) {
                theme(candidate, "world-themes." + id);
            }
        }
        validateMenuValues(candidate);
        sounds(candidate, "sounds");
        messages(candidate, "messages");
        return candidate;
    }

    private static void boundedEventInteger(YamlConfiguration candidate, String path, int minimum, int maximum) throws IOException {
        integer(candidate, path);
        if (candidate.contains(path) && (candidate.getLong(path) < minimum || candidate.getLong(path) > maximum)) {
            throw new IOException(path + " must be between " + minimum + " and " + maximum);
        }
    }

    private static void cuboid(YamlConfiguration candidate, String root)
            throws IOException {
        if (mapping(candidate, root) == null) {
            throw new IOException("Region must be a mapping: " + root);
        }
        optionalBoolean(candidate, root + ".enabled");
        if (requiredText(candidate, root + ".world").isBlank()) {
            throw new IOException("Region world must not be blank: " + root);
        }
        for (String path : List.of(
                ".min.x", ".min.y", ".min.z",
                ".max.x", ".max.y", ".max.z")) {
            if (!candidate.contains(root + path)) {
                throw new IOException("Region coordinate is required: " + root + path);
            }
            integer(candidate, root + path);
        }
    }

    private static void location(
            YamlConfiguration candidate,
            String root,
            boolean required
    ) throws IOException {
        ConfigurationSection location = mapping(candidate, root);
        if (location == null) {
            if (required) {
                throw new IOException("Missing location: " + root);
            }
            return;
        }
        if (location.getKeys(false).isEmpty()) {
            return;
        }
        if (requiredText(candidate, root + ".world").isBlank()) {
            throw new IOException("Location world must not be blank: " + root);
        }
        for (String field : LOCATION_FIELDS) {
            finite(candidate, root + "." + field);
        }
    }

    private static void theme(YamlConfiguration candidate, String root)
            throws IOException {
        if (mapping(candidate, root) == null) {
            throw new IOException("Event world theme must be a mapping: " + root);
        }
        requiredText(candidate, root + ".name");
        material(requiredText(candidate, root + ".material"),
                root + ".material", true);
        String biome = requiredText(candidate, root + ".biome");
        if (!biome.matches("(?:[A-Za-z0-9_.-]+:)?[A-Za-z0-9_./-]+")) {
            throw new IOException("Invalid event biome identifier: " + biome);
        }
        NamespacedKey biomeKey = biome.contains(":")
                ? NamespacedKey.fromString(biome.toLowerCase(java.util.Locale.ROOT))
                : NamespacedKey.minecraft(biome.toLowerCase(java.util.Locale.ROOT));
        boolean declaredVanilla = !biome.contains(":")
                && java.util.Arrays.stream(Biome.class.getFields())
                .map(Field::getName)
                .anyMatch(biome::equalsIgnoreCase);
        if (biomeKey == null || (!declaredVanilla
                && RegistryAccess.registryAccess()
                .getRegistry(RegistryKey.BIOME).get(biomeKey) == null)) {
            throw new IOException("Unknown event biome identifier: " + biome);
        }
        integer(candidate, root + ".base-y");
        textList(candidate, root + ".lore");
        Object rawLayers = candidate.get(root + ".layers");
        if (!(rawLayers instanceof List<?> layers) || layers.isEmpty()) {
            throw new IOException("Event theme layers must not be empty: " + root);
        }
        for (Object rawLayer : layers) {
            if (!(rawLayer instanceof Map<?, ?> layer)
                    || !(layer.get("material") instanceof String name)
                    || !(layer.get("height") instanceof Number height)
                    || !Double.isFinite(height.doubleValue())
                    || height.doubleValue() != height.longValue()
                    || height.longValue() <= 0) {
                throw new IOException("Invalid event theme layer: " + root);
            }
            material(name, root + ".layers.material", false);
        }
        int baseY = candidate.getInt(root + ".base-y");
        long height = layers.stream()
                .map(Map.class::cast)
                .map(layer -> (Number) layer.get("height"))
                .mapToLong(Number::longValue)
                .sum();
        long surface = (long) baseY + height - 1L;
        if (surface < -60L || surface > 300L) {
            throw new IOException("Event theme surface must be between Y -60 and Y 300: " + root);
        }
    }

    private static void eventDefaults(YamlConfiguration candidate)
            throws IOException {
        for (String path : List.of(
                "defaults.border.start-radius",
                "defaults.border.minimum-radius",
                "defaults.border.shrink-blocks",
                "defaults.border.shrink-interval-seconds",
                "defaults.players.minimum",
                "defaults.players.maximum",
                "defaults.players.maximum-winners",
                "defaults.join-seconds")) {
            positiveInteger(candidate, path);
        }
        nonNegativeInteger(candidate, "defaults.border.shrink-delay-seconds");
        nonNegativeInteger(candidate, "defaults.disconnect-grace-seconds");
        for (String path : List.of(
                "defaults.rules.allow-ender-pearls",
                "defaults.rules.allow-block-break",
                "defaults.rules.allow-block-place")) {
            optionalBoolean(candidate, path);
        }
        if (candidate.contains("defaults.disconnect-policy")) {
            String policy = requiredText(candidate, "defaults.disconnect-policy");
            if (!Set.of("ELIMINATE", "GRACE").contains(policy)) {
                throw new IOException("Invalid default event disconnect policy: " + policy);
            }
        }
        int start = candidate.getInt("defaults.border.start-radius", 500);
        int minimum = candidate.getInt("defaults.border.minimum-radius", 25);
        int minimumPlayers = candidate.getInt("defaults.players.minimum", 2);
        int maximumPlayers = candidate.getInt("defaults.players.maximum", 50);
        int winners = candidate.getInt("defaults.players.maximum-winners", 1);
        if (minimum >= start || start > 29_999_984
                || minimumPlayers < 2 || maximumPlayers < minimumPlayers
                || winners >= minimumPlayers || winners > maximumPlayers
                || candidate.getInt("defaults.join-seconds", 300) < 10
                || ("GRACE".equals(candidate.getString("defaults.disconnect-policy"))
                && candidate.getInt("defaults.disconnect-grace-seconds", 60) < 10)) {
            throw new IOException("Unsafe default event lifecycle values.");
        }
    }

    private static void validateMenuValues(YamlConfiguration candidate)
            throws IOException {
        ConfigurationSection menus = candidate.getConfigurationSection("menus");
        if (menus == null) {
            return;
        }
        for (String path : menus.getKeys(true)) {
            String full = "menus." + path;
            if (path.endsWith(".material") || path.equals("material")) {
                GuiConfigValidation.material(candidate, full);
            } else if (path.endsWith(".lore") || path.equals("lore")) {
                textList(candidate, full);
            }
        }
    }

    private static void permissionRules(
            YamlConfiguration candidate,
            String path,
            String valueKey
    ) throws IOException {
        Object raw = candidate.get(path);
        if (raw == null) {
            return;
        }
        if (!(raw instanceof List<?> rules)) {
            throw new IOException("Permission rules must be a list: " + path);
        }
        for (Object rawRule : rules) {
            if (!(rawRule instanceof Map<?, ?> rule)
                    || !(rule.get("permission") instanceof String permission)
                    || permission.isBlank()
                    || !(rule.get(valueKey) instanceof Number number)
                    || !Double.isFinite(number.doubleValue())
                    || number.doubleValue() != number.longValue()
                    || number.longValue() < 0) {
                throw new IOException("Invalid permission rule under " + path);
            }
        }
    }

    private static void sounds(YamlConfiguration candidate, String root)
            throws IOException {
        ConfigurationSection sounds = candidate.getConfigurationSection(root);
        if (sounds == null) {
            return;
        }
        for (String id : sounds.getKeys(false)) {
            ConfiguredSoundAdapter.read(candidate, root + "." + id);
        }
    }

    private static void messages(YamlConfiguration candidate, String root)
            throws IOException {
        ConfigurationSection messages = candidate.getConfigurationSection(root);
        if (messages == null) {
            return;
        }
        for (String key : messages.getKeys(false)) {
            Object value = messages.get(key);
            if (value instanceof String) {
                continue;
            }
            if (value instanceof List<?>) {
                textList(messages, key);
                continue;
            }
            throw new IOException("Message must be text or a text list: " + root + "." + key);
        }
    }

    private static void integerList(
            YamlConfiguration candidate,
            String path,
            int minimum
    ) throws IOException {
        Object raw = candidate.get(path);
        if (raw == null) {
            return;
        }
        if (!(raw instanceof List<?> values)) {
            throw new IOException("Expected an integer list: " + path);
        }
        for (Object value : values) {
            if (!(value instanceof Number number)
                    || !Double.isFinite(number.doubleValue())
                    || number.doubleValue() != number.longValue()
                    || number.longValue() < minimum) {
                throw new IOException("Invalid integer list entry: " + path);
            }
        }
    }

    private static void textList(ConfigurationSection candidate, String path)
            throws IOException {
        Object raw = candidate.get(path);
        if (raw == null) {
            return;
        }
        if (!(raw instanceof List<?> values)
                || values.stream().anyMatch(value -> !(value instanceof String))) {
            throw new IOException("Expected a text list: " + path);
        }
    }

    private static ConfigurationSection mapping(
            ConfigurationSection candidate,
            String path
    ) throws IOException {
        if (!candidate.contains(path)) {
            return null;
        }
        ConfigurationSection section = candidate.getConfigurationSection(path);
        if (section == null) {
            throw new IOException("Expected a mapping: " + path);
        }
        return section;
    }

    private static String requiredText(ConfigurationSection candidate, String path)
            throws IOException {
        if (!candidate.isString(path)) {
            throw new IOException("Expected text: " + path);
        }
        return candidate.getString(path, "");
    }

    private static void optionalText(ConfigurationSection candidate, String path)
            throws IOException {
        if (candidate.contains(path) && !candidate.isString(path)) {
            throw new IOException("Expected text: " + path);
        }
    }

    private static void optionalBoolean(ConfigurationSection candidate, String path)
            throws IOException {
        if (candidate.contains(path) && !candidate.isBoolean(path)) {
            throw new IOException("Expected a boolean: " + path);
        }
    }

    private static void positiveInteger(ConfigurationSection candidate, String path)
            throws IOException {
        integer(candidate, path);
        if (candidate.contains(path) && candidate.getLong(path) <= 0) {
            throw new IOException("Expected a positive integer: " + path);
        }
    }

    private static void nonNegativeInteger(ConfigurationSection candidate, String path)
            throws IOException {
        integer(candidate, path);
        if (candidate.contains(path) && candidate.getLong(path) < 0) {
            throw new IOException("Expected a non-negative integer: " + path);
        }
    }

    private static void integer(ConfigurationSection candidate, String path)
            throws IOException {
        if (!candidate.contains(path)) {
            return;
        }
        Object raw = candidate.get(path);
        if (!(raw instanceof Number number)
                || !Double.isFinite(number.doubleValue())
                || number.doubleValue() != number.longValue()) {
            throw new IOException("Expected an integer: " + path);
        }
    }

    private static void nonNegativeNumber(ConfigurationSection candidate, String path)
            throws IOException {
        finite(candidate, path);
        if (candidate.contains(path) && candidate.getDouble(path) < 0D) {
            throw new IOException("Expected a non-negative number: " + path);
        }
    }

    private static void finite(ConfigurationSection candidate, String path)
            throws IOException {
        if (!candidate.contains(path)) {
            throw new IOException("Missing finite number: " + path);
        }
        Object raw = candidate.get(path);
        if (!(raw instanceof Number number) || !Double.isFinite(number.doubleValue())) {
            throw new IOException("Expected a finite number: " + path);
        }
    }

    private static void material(String name, String path, boolean item)
            throws IOException {
        Material material = Material.matchMaterial(name);
        if (material == null || material.isAir()
                || (item && !material.isItem())
                || (!item && !material.isBlock())) {
            throw new IOException("Invalid material: " + path);
        }
    }
}
