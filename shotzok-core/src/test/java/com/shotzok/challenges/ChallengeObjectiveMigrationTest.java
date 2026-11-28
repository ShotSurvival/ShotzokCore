package com.shotzok.challenges;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class ChallengeObjectiveMigrationTest {
    @Test
    void migratesLegacyDefaultObjectivesToCollect() {
        YamlConfiguration config = new YamlConfiguration();
        config.set(
                "definitions.farming.wheat.objective",
                "Harvest %target% wheat");
        config.set(
                "definitions.mining.cobblestone.objective",
                "Mine %target% cobblestone");

        assertTrue(ChallengeObjectiveMigration.migrate(config));
        assertEquals(
                "Collect %target% wheat",
                config.getString("definitions.farming.wheat.objective"));
        assertEquals(
                "Collect %target% cobblestone",
                config.getString("definitions.mining.cobblestone.objective"));
    }

    @Test
    void preservesOwnerCustomizedObjectives() {
        YamlConfiguration config = new YamlConfiguration();
        config.set(
                "definitions.mining.cobblestone.objective",
                "&eGather %target% generator cobble");

        assertFalse(ChallengeObjectiveMigration.migrate(config));
        assertEquals(
                "&eGather %target% generator cobble",
                config.getString("definitions.mining.cobblestone.objective"));
    }
}
