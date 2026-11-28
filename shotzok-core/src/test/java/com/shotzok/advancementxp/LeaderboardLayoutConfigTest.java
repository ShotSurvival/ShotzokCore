package com.shotzok.advancementxp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.stream.IntStream;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

final class LeaderboardLayoutConfigTest {
    @Test
    void shippedTopGuiUsesFiveEntryRowsAndOneControlRow() {
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(
                new InputStreamReader(
                        getClass().getClassLoader().getResourceAsStream(
                                "advancement-xp.yml"),
                        StandardCharsets.UTF_8));

        assertEquals(54, yaml.getInt("top-gui.size"));
        assertEquals(
                IntStream.range(0, 45).boxed().toList(),
                yaml.getIntegerList("top-gui.slots"));
        assertEquals(45, yaml.getInt("top-gui.previous-slot"));
        assertEquals(49, yaml.getInt("top-gui.own-slot"));
        assertEquals(53, yaml.getInt("top-gui.next-slot"));
    }

    @Test
    void migratesOnlyTheExactLegacyThreeRowLayoutOnce() {
        YamlConfiguration legacy = new YamlConfiguration();
        legacy.set("top-gui.size", 27);
        legacy.set("top-gui.previous-slot", 18);
        legacy.set("top-gui.next-slot", 26);
        legacy.set("top-gui.own-slot", 22);
        legacy.set("top-gui.slots", java.util.List.of(10, 11, 12, 13, 14, 15, 16));

        assertTrue(AdvancementXpPlugin.migrateLegacyLeaderboardLayout(legacy));
        assertEquals(54, legacy.getInt("top-gui.size"));
        assertEquals(
                IntStream.range(0, 45).boxed().toList(),
                legacy.getIntegerList("top-gui.slots"));
        assertFalse(AdvancementXpPlugin.migrateLegacyLeaderboardLayout(legacy));
    }

    @Test
    void marksCustomizedLayoutWithoutOverwritingIt() {
        YamlConfiguration customized = new YamlConfiguration();
        customized.set("top-gui.size", 36);
        customized.set("top-gui.previous-slot", 27);
        customized.set("top-gui.next-slot", 35);
        customized.set("top-gui.own-slot", 31);
        customized.set("top-gui.slots", java.util.List.of(10, 11, 12));

        assertTrue(AdvancementXpPlugin.migrateLegacyLeaderboardLayout(customized));
        assertEquals(36, customized.getInt("top-gui.size"));
        assertEquals(java.util.List.of(10, 11, 12), customized.getIntegerList("top-gui.slots"));
    }
}
