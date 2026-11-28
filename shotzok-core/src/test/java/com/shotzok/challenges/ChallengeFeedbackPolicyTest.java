package com.shotzok.challenges;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

final class ChallengeFeedbackPolicyTest {
    @Test
    void removedOwnerMessageAndSoundAreDisabledWithoutRawFallbacks()
            throws Exception {
        YamlConfiguration yaml;
        try (var input = getClass().getClassLoader()
                .getResourceAsStream("challenges.yml")) {
            if (input == null) {
                throw new IllegalStateException(
                        "Packaged challenges.yml is unavailable.");
            }
            yaml = YamlConfiguration.loadConfiguration(
                    new InputStreamReader(input, StandardCharsets.UTF_8));
        }
        assertTrue(ShotzokChallengesPlugin.configuredMessage(
                yaml,
                "ready-to-claim").isPresent());
        assertTrue(ShotzokChallengesPlugin.configuredSoundEnabled(
                yaml,
                "sounds.ready"));

        yaml.set("messages.ready-to-claim", null);
        yaml.set("sounds.ready", null);

        assertTrue(ShotzokChallengesPlugin.configuredMessage(
                yaml,
                "ready-to-claim").isEmpty());
        assertFalse(ShotzokChallengesPlugin.configuredSoundEnabled(
                yaml,
                "sounds.ready"));
    }
}
