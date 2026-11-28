package com.shotzok.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class EventPresetValidatorTest {
    @Test
    void acceptsCompletePreset() {
        assertTrue(EventPresetValidator.validate(validPreset(), Set.of("plains"), Set.of("starter")).isEmpty());
    }

    @Test
    void reportsMissingKitAndUnsafeLimits() {
        EventPreset preset = validPreset();
        preset.setKitId("missing");
        preset.setMinimumRadius(100);
        preset.setStartRadius(100);
        preset.setMaximumWinners(2);

        assertEquals(List.of("kit", "radius", "winners"),
                EventPresetValidator.validate(preset, Set.of("plains"), Set.of("starter")));
    }

    @Test
    void requiresWinnersBelowMinimumStartingPlayers() {
        EventPreset preset = validPreset();
        preset.setMinimumPlayers(3);
        preset.setMaximumWinners(3);

        assertEquals(List.of("winners"),
                EventPresetValidator.validate(preset, Set.of("plains"), Set.of("starter")));
    }

    private EventPreset validPreset() {
        return new EventPreset("", "Test Event", "plains", null,
                500, 25, 120, 25, 30, "starter",
                2, 50, 1, 300, false, true, true,
                60, DisconnectPolicy.ELIMINATE, List.of("give %player% diamond 1"));
    }
}
