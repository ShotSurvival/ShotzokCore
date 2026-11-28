package com.shotzok.advancementxp;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

final class AdvancementQuestRemovalTest {

    @Test
    void removesArchivedQuestDefaultsWithoutTouchingChallenges() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("daily-quests.enabled", true);
        config.set("gui.quests-slot", 4);
        config.set("gui.quests-item.name", "Daily Quests");
        config.set("rebirth.xp-multiplier.sources.daily-quests", true);
        config.set("rebirth.xp-multiplier.sources.challenges", true);

        assertTrue(AdvancementXpPlugin.removeArchivedQuestDefaults(
                config,
                "advancement-xp.yml"));
        assertFalse(config.contains("daily-quests"));
        assertFalse(config.contains("gui.quests-slot"));
        assertFalse(config.contains("gui.quests-item"));
        assertFalse(config.contains("rebirth.xp-multiplier.sources.daily-quests"));
        assertTrue(config.getBoolean("rebirth.xp-multiplier.sources.challenges"));
    }

    @Test
    void bundledAdvancementConfigsExposeNoQuestRoutesOrMessages() {
        YamlConfiguration config = resource("advancement-xp.yml");
        YamlConfiguration messages = resource("advancement-xp-messages.yml");

        assertFalse(config.contains("daily-quests"));
        assertFalse(config.contains("gui.quests-slot"));
        assertFalse(config.contains("gui.quests-item"));
        assertFalse(config.contains("rebirth.xp-multiplier.sources.daily-quests"));
        assertTrue(config.contains("challenges.claim-actionbar"));
        assertFalse(messages.getKeys(false).stream()
                .anyMatch(key -> key.startsWith("quest-admin-")));
    }

    private YamlConfiguration resource(String name) {
        InputStream input = getClass().getClassLoader().getResourceAsStream(name);
        assertTrue(input != null);
        return YamlConfiguration.loadConfiguration(
                new InputStreamReader(input, StandardCharsets.UTF_8));
    }
}
