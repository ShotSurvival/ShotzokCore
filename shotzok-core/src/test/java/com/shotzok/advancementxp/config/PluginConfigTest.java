package com.shotzok.advancementxp.config;

import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PluginConfigTest {

    @Test
    void formulaScalesLinearlyWithDefaults() {
        YamlConfiguration yaml = new YamlConfiguration();
        PluginConfig config = new PluginConfig(yaml);

        // Defaults: base 100, +25 per level, multiplier 1.
        assertEquals(100, config.xpForNextLevel(1));
        assertEquals(125, config.xpForNextLevel(2));
        assertEquals(150, config.xpForNextLevel(3));
    }

    @Test
    void explicitLevelXpOverridesFormula() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("level-xp.levels.2", 999L);
        PluginConfig config = new PluginConfig(yaml);

        assertEquals(100, config.xpForNextLevel(1));
        assertEquals(999, config.xpForNextLevel(2));
    }

    @Test
    void xpForNextLevelIsZeroAtOrAboveMaxLevel() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("settings.max-level", 5);
        PluginConfig config = new PluginConfig(yaml);

        assertEquals(0, config.xpForNextLevel(5));
        assertEquals(0, config.xpForNextLevel(6));
    }

    @Test
    void hasRewardRequiresConfiguredCommands() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("level-rewards.levels.2.display", "&aSomething");
        yaml.set("level-rewards.levels.2.commands", List.of("give %player% diamond 1"));
        yaml.set("level-rewards.levels.3.display", "&7Display only, no commands");
        PluginConfig config = new PluginConfig(yaml);

        assertTrue(config.hasReward(2));
        assertFalse(config.hasReward(3));
        assertFalse(config.hasReward(4));
    }

    @Test
    void ignoredAdvancementsMatchExactAndPrefix() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("settings.ignore-advancements", List.of("minecraft:recipes/", "minecraft:story/root"));
        PluginConfig config = new PluginConfig(yaml);

        assertTrue(config.isIgnoredAdvancement("minecraft:recipes/misc/charcoal"));
        assertTrue(config.isIgnoredAdvancement("minecraft:story/root"));
        assertFalse(config.isIgnoredAdvancement("minecraft:story/mine_stone"));
    }

    @Test
    void xpForAdvancementUsesOverrideOrDefault() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("settings.default-advancement-xp", 25);
        yaml.set("advancement-xp.rewards.minecraft:end/kill_dragon", 500);
        PluginConfig config = new PluginConfig(yaml);

        assertEquals(500, config.xpForAdvancement("minecraft:end/kill_dragon"));
        assertEquals(25, config.xpForAdvancement("minecraft:story/mine_stone"));
    }

    @Test
    void customNamespacesRequireAnExplicitReward() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("settings.default-advancement-xp", 25);
        yaml.set("advancement-xp.rewards.custom:quests/approved", 40);
        PluginConfig config = new PluginConfig(yaml);

        assertEquals(0, config.xpForAdvancement("custom:quests/unlisted"));
        assertEquals(40, config.xpForAdvancement("custom:quests/approved"));
    }

    @Test
    void advancementKeysUseOnlySemanticallyValidatedValues() throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("schema-version", 1);
        yaml.set("settings.default-advancement-keys", 3);
        yaml.set("advancement-keys.rewards.minecraft:story/mine_stone", 5);
        yaml.set("advancement-keys.rewards.minecraft:end/kill_dragon", 99);
        yaml.set("advancement-keys.rewards.minecraft:story/disabled", 0);
        PluginConfig config = new PluginConfig(
                yaml,
                AdvancementKeyRewards.fromActive(yaml));

        assertEquals(5, config.keysForAdvancement("minecraft:story/mine_stone"));
        assertEquals(99, config.keysForAdvancement("minecraft:end/kill_dragon"));
        assertEquals(0, config.keysForAdvancement("minecraft:story/disabled"));
        assertEquals(3, config.keysForAdvancement("minecraft:adventure/sleep_in_bed"));
        assertEquals(0, config.keysForAdvancement("custom:unconfigured"));
    }

    @Test
    void unvalidatedConfigCannotFallBackToLegacyOrDefaultKeys() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("settings.default-advancement-xp", 25);
        yaml.set("settings.default-advancement-keys", 3);
        yaml.set("advancement-xp.rewards.minecraft:story/mine_stone", 45);
        PluginConfig config = new PluginConfig(yaml);

        assertFalse(config.keyRewardsEnabled());
        assertEquals(0, config.keysForAdvancement(
                "minecraft:story/mine_stone"));
        assertEquals(0, config.keysForAdvancement(
                "minecraft:adventure/sleep_in_bed"));
    }
}
