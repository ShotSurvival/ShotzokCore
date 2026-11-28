package com.shotzok.advancementxp.config;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guards the design rule that levels 1-75 must be fully reachable using
 * advancement XP alone. If the bundled level formula or reward table drifts
 * out of balance, this fails the build instead of silently soft-capping players.
 */
class AdvancementXpBudgetTest {
    private static final int REACHABLE_LEVEL = 75;

    @Test
    void advancementPoolCoversLevel75() {
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(new InputStreamReader(
                getClass().getResourceAsStream("/advancement-xp.yml"), StandardCharsets.UTF_8));
        PluginConfig config = new PluginConfig(yaml);

        long needed = 0;
        for (int level = 1; level < REACHABLE_LEVEL; level++) {
            needed += config.xpForNextLevel(level);
        }

        ConfigurationSection rewards = yaml.getConfigurationSection("advancement-xp.rewards");
        assertNotNull(rewards, "advancement-xp.rewards section is missing");
        long available = 0;
        for (String key : rewards.getKeys(false)) {
            available += Math.max(0, rewards.getInt(key));
        }

        assertTrue(available >= needed, "Advancement XP pool (" + available
                + ") no longer covers the cumulative cost of level " + REACHABLE_LEVEL
                + " (" + needed + "). Rebalance the formula or the reward table.");
    }
}
