package com.shotzok.advancementxp.config;

import com.shotzok.core.message.ConfiguredMessage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;

public final class PluginConfig {
    private final FileConfiguration config;
    private final int maxLevel;
    private final int defaultAdvancementXp;
    private final List<String> ignoredAdvancements;
    private final AdvancementKeyRewards keyRewards;
    private final Map<Integer, Long> explicitLevelXp;
    private final Map<String, Integer> advancementRewards;
    private final Map<Integer, RewardDefinition> levelRewards;
    private final RewardDefinition defaultLevelReward;

    public PluginConfig(FileConfiguration config) {
        this(config, AdvancementKeyRewards.disabled());
    }

    public PluginConfig(
            FileConfiguration config,
            AdvancementKeyRewards keyRewards
    ) {
        this.config = Objects.requireNonNull(config, "config");
        this.keyRewards = Objects.requireNonNull(keyRewards, "keyRewards");
        this.maxLevel = Math.max(1, config.getInt("settings.max-level", 100));
        this.defaultAdvancementXp = Math.max(0, config.getInt("settings.default-advancement-xp", 25));
        this.ignoredAdvancements = config.getStringList("settings.ignore-advancements");
        this.explicitLevelXp = loadIntegerLongMap("level-xp.levels");
        this.advancementRewards = loadAdvancementRewards();
        this.levelRewards = loadLevelRewards();
        this.defaultLevelReward = loadReward("level-rewards.default");
    }

    public int maxLevel() {
        return maxLevel;
    }

    public int defaultAdvancementXp() {
        return defaultAdvancementXp;
    }

    public boolean isIgnoredAdvancement(String key) {
        if (keyRewards.enabled()) {
            return keyRewards.isIgnored(key);
        }
        for (String ignored : ignoredAdvancements) {
            if (ignored.endsWith("/") && key.startsWith(ignored)) {
                return true;
            }
            if (key.equalsIgnoreCase(ignored)) {
                return true;
            }
        }
        return false;
    }

    public int xpForAdvancement(String key) {
        String normalized = key.toLowerCase(Locale.ROOT);
        Integer configured = advancementRewards.get(normalized);
        if (configured != null) {
            return Math.max(0, configured);
        }
        return normalized.startsWith("minecraft:") ? defaultAdvancementXp : 0;
    }

    public int keysForAdvancement(String key) {
        return keyRewards.keysFor(key);
    }

    public boolean keyRewardsEnabled() {
        return keyRewards.enabled();
    }

    public ConfiguredMessage advancementRewardMessage() {
        return keyRewards.rewardMessage();
    }

    public long xpForNextLevel(int level) {
        if (level >= maxLevel) {
            return 0L;
        }
        Long explicit = explicitLevelXp.get(level);
        if (explicit != null) {
            return Math.max(1L, explicit);
        }
        double base = config.getDouble("level-xp.formula.base", 100D);
        double increase = config.getDouble("level-xp.formula.increase-per-level", 25D);
        double multiplier = config.getDouble("level-xp.formula.multiplier", 1D);
        double linear = base + (Math.max(1, level) - 1D) * increase;
        double scaled = linear * Math.pow(Math.max(0D, multiplier), Math.max(0, level - 1));
        return Math.max(1L, Math.round(scaled));
    }

    public RewardDefinition rewardForLevel(int level) {
        return levelRewards.getOrDefault(level, defaultLevelReward);
    }

    public String rewardDisplay(int level) {
        RewardDefinition reward = rewardForLevel(level);
        return reward.display().isBlank() ? "&7No reward" : reward.display();
    }

    public boolean hasReward(int level) {
        RewardDefinition reward = rewardForLevel(level);
        return reward != null && !reward.commands().isEmpty();
    }

    public String string(String path, String fallback) {
        return config.getString(path, fallback);
    }

    public List<String> stringList(String path) {
        return config.getStringList(path);
    }

    public int integer(String path, int fallback) {
        return config.getInt(path, fallback);
    }

    public double decimal(String path, double fallback) {
        return config.getDouble(path, fallback);
    }

    public List<Integer> integerList(String path) {
        return config.getIntegerList(path);
    }

    public List<Map<?, ?>> mapList(String path) {
        return config.getMapList(path);
    }

    public List<String> keys(String path) {
        ConfigurationSection section = config.getConfigurationSection(path);
        return section == null ? List.of() : new ArrayList<>(section.getKeys(false));
    }

    public boolean bool(String path, boolean fallback) {
        return config.getBoolean(path, fallback);
    }

    public Material material(String path, Material fallback) {
        String raw = config.getString(path);
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        Material material = Material.matchMaterial(raw);
        return material == null ? fallback : material;
    }

    private Map<Integer, Long> loadIntegerLongMap(String path) {
        Map<Integer, Long> values = new HashMap<>();
        ConfigurationSection section = config.getConfigurationSection(path);
        if (section == null) {
            return values;
        }
        for (String key : section.getKeys(false)) {
            try {
                values.put(Integer.parseInt(key), section.getLong(key));
            } catch (NumberFormatException ignored) {
                // Invalid config keys are ignored and the formula is used instead.
            }
        }
        return values;
    }

    private Map<String, Integer> loadAdvancementRewards() {
        Map<String, Integer> values = new HashMap<>();
        ConfigurationSection section = config.getConfigurationSection("advancement-xp.rewards");
        if (section == null) {
            return values;
        }
        for (String key : section.getKeys(false)) {
            values.put(key.toLowerCase(Locale.ROOT), Math.max(0, section.getInt(key)));
        }
        return values;
    }

    private Map<Integer, RewardDefinition> loadLevelRewards() {
        Map<Integer, RewardDefinition> values = new HashMap<>();
        ConfigurationSection section = config.getConfigurationSection("level-rewards.levels");
        if (section == null) {
            return values;
        }
        for (String key : section.getKeys(false)) {
            try {
                values.put(Integer.parseInt(key), loadReward("level-rewards.levels." + key));
            } catch (NumberFormatException ignored) {
                // Invalid config keys are ignored.
            }
        }
        return values;
    }

    private RewardDefinition loadReward(String path) {
        String display = config.getString(path + ".display", "");
        List<String> commands = new ArrayList<>(config.getStringList(path + ".commands"));
        return new RewardDefinition(display == null ? "" : display, commands);
    }
}
