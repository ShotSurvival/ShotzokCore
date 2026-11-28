package com.shotzok.advancementxp.config;

import com.shotzok.core.message.ConfiguredMessage;
import com.shotzok.core.message.ConfiguredMessageAdapter;
import com.shotzok.core.message.MessageDelivery;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/** Semantically validated Advancement Key reward values. */
public final class AdvancementKeyRewards {
    private static final String ACTIVE_REWARDS = "advancement-keys.rewards";
    private static final String LEGACY_REWARDS = "advancement-xp.rewards";

    private final boolean enabled;
    private final int defaultKeys;
    private final List<String> ignoredAdvancements;
    private final Map<String, Integer> rewards;
    private final Map<String, Integer> rewardLookup;
    private final ConfiguredMessage rewardMessage;

    private AdvancementKeyRewards(
            boolean enabled,
            int defaultKeys,
            List<String> ignoredAdvancements,
            Map<String, Integer> rewards,
            ConfiguredMessage rewardMessage
    ) {
        this.enabled = enabled;
        this.defaultKeys = defaultKeys;
        this.ignoredAdvancements = List.copyOf(ignoredAdvancements);
        this.rewards = Collections.unmodifiableMap(
                new LinkedHashMap<>(rewards));
        Map<String, Integer> normalized = new LinkedHashMap<>();
        rewards.forEach((key, value) ->
                normalized.put(key.toLowerCase(Locale.ROOT), value));
        this.rewardLookup = Collections.unmodifiableMap(normalized);
        this.rewardMessage = Objects.requireNonNull(
                rewardMessage,
                "rewardMessage");
    }

    public static AdvancementKeyRewards disabled() {
        return new AdvancementKeyRewards(
                false,
                0,
                List.of(),
                Map.of(),
                new ConfiguredMessage("", MessageDelivery.DISABLED));
    }

    public static AdvancementKeyRewards fromActive(YamlConfiguration yaml)
            throws IOException {
        Objects.requireNonNull(yaml, "yaml");
        int schemaVersion = requiredNonNegativeInteger(yaml, "schema-version");
        if (schemaVersion != 1) {
            throw new IOException("Advancement Key schema-version must be 1.");
        }
        int defaultKeys = requiredNonNegativeInteger(
                yaml,
                "settings.default-advancement-keys");
        List<String> ignored = validatedStringList(
                yaml,
                "settings.ignore-advancements");
        Map<String, Integer> rewards = validatedRewardTable(
                yaml,
                ACTIVE_REWARDS);
        ConfiguredMessage message = yaml.contains(
                "messages.advancement-reward")
                ? ConfiguredMessageAdapter.read(
                        yaml,
                        "messages.advancement-reward",
                        MessageDelivery.ACTION_BAR)
                : defaultRewardMessage();
        return new AdvancementKeyRewards(
                true,
                defaultKeys,
                ignored,
                rewards,
                message);
    }

    public static AdvancementKeyRewards fromLegacy(YamlConfiguration yaml)
            throws IOException {
        Objects.requireNonNull(yaml, "yaml");
        int defaultXp = requiredNonNegativeInteger(
                yaml,
                "settings.default-advancement-xp");
        List<String> ignored = validatedStringList(
                yaml,
                "settings.ignore-advancements");
        Map<String, Integer> legacyRewards = validatedRewardTable(
                yaml,
                LEGACY_REWARDS);
        Map<String, Integer> converted = new LinkedHashMap<>();
        legacyRewards.forEach((key, xp) ->
                converted.put(key, legacyXpToKeys(xp)));
        return new AdvancementKeyRewards(
                true,
                legacyXpToKeys(defaultXp),
                ignored,
                converted,
                defaultRewardMessage());
    }

    public boolean enabled() {
        return enabled;
    }

    public int keysFor(String advancement) {
        if (!enabled || advancement == null) {
            return 0;
        }
        String normalized = advancement.toLowerCase(Locale.ROOT);
        Integer configured = rewardLookup.get(normalized);
        if (configured != null) {
            return configured;
        }
        return normalized.startsWith("minecraft:") ? defaultKeys : 0;
    }

    public boolean isIgnored(String advancement) {
        if (!enabled || advancement == null) {
            return false;
        }
        for (String ignored : ignoredAdvancements) {
            if (ignored.endsWith("/") && advancement.startsWith(ignored)) {
                return true;
            }
            if (advancement.equalsIgnoreCase(ignored)) {
                return true;
            }
        }
        return false;
    }

    public ConfiguredMessage rewardMessage() {
        return rewardMessage;
    }

    public YamlConfiguration toActiveYaml() {
        if (!enabled) {
            throw new IllegalStateException(
                    "Disabled Advancement Key rewards cannot be serialized.");
        }
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("schema-version", 1);
        yaml.set("settings.default-advancement-keys", defaultKeys);
        yaml.set("settings.ignore-advancements", ignoredAdvancements);
        rewards.forEach((key, keys) ->
                yaml.set(ACTIVE_REWARDS + "." + key, keys));
        yaml.set("messages.advancement-reward.text", rewardMessage.text());
        yaml.set(
                "messages.advancement-reward.delivery",
                rewardMessage.delivery().name());
        return yaml;
    }

    private static ConfiguredMessage defaultRewardMessage() {
        return new ConfiguredMessage(
                "&a+%keys% Keys &7for completing an advancement!",
                MessageDelivery.ACTION_BAR);
    }

    private static Map<String, Integer> validatedRewardTable(
            YamlConfiguration yaml,
            String path
    ) throws IOException {
        ConfigurationSection section = yaml.getConfigurationSection(path);
        if (section == null || section.getValues(false).isEmpty()) {
            throw new IOException(path + " must be a non-empty reward mapping.");
        }
        Map<String, Integer> values = new LinkedHashMap<>();
        Map<String, String> normalizedKeys = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry
                : section.getValues(false).entrySet()) {
            String key = entry.getKey();
            if (key == null || key.isBlank()) {
                throw new IOException(path + " contains a blank reward key.");
            }
            String normalized = key.toLowerCase(Locale.ROOT);
            if (normalizedKeys.putIfAbsent(normalized, key) != null) {
                throw new IOException(path
                        + " contains duplicate case-insensitive reward keys.");
            }
            values.put(key, requiredNonNegativeInteger(entry.getValue(), path));
        }
        return values;
    }

    private static int requiredNonNegativeInteger(
            YamlConfiguration yaml,
            String path
    ) throws IOException {
        if (!yaml.contains(path)) {
            throw new IOException(path + " is required.");
        }
        return requiredNonNegativeInteger(
                yaml.get(path),
                "Advancement Key config");
    }

    private static int requiredNonNegativeInteger(
            Object raw,
            String label
    ) throws IOException {
        if (raw instanceof Integer value && value >= 0) {
            return value;
        }
        if (raw instanceof Long value
                && value >= 0L
                && value <= Integer.MAX_VALUE) {
            return value.intValue();
        }
        throw new IOException(label
                + " value must be a non-negative 32-bit integer.");
    }

    private static List<String> validatedStringList(
            YamlConfiguration yaml,
            String path
    ) throws IOException {
        Object raw = yaml.get(path);
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> values)) {
            throw new IOException(path + " must be a string list.");
        }
        List<String> result = new ArrayList<>();
        for (Object value : values) {
            if (!(value instanceof String text) || text.isBlank()) {
                throw new IOException(path
                        + " must contain only non-blank strings.");
            }
            result.add(text);
        }
        return result;
    }

    static int legacyXpToKeys(int xp) {
        return xp <= 0 ? 0 : Math.max(1, Math.round(xp / 10.0F));
    }
}
