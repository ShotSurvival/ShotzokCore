package com.shotzok.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;

class SettingsMessageDefaultsTest {
    @Test
    void ignoreCommandFallbacksAreHumanReadable() {
        for (String key : new String[] {
                "ignore-usage", "unignore-usage", "ignore-player-not-found",
                "ignore-player-ambiguous", "ignore-self", "ignored",
                "unignored", "already-ignored", "not-ignored",
                "ignore-save-failed"
        }) {
            String message = ShotzokSettingsPlugin.defaultMessage(key);
            assertFalse(message.isBlank(), key);
            assertFalse(message.equals(key), key);
        }
    }

    @Test
    void unknownInternalKeyIsNeverEchoedToPlayers() {
        assertEquals("", ShotzokSettingsPlugin.defaultMessage(
                "missing-internal-key"));
    }
}
