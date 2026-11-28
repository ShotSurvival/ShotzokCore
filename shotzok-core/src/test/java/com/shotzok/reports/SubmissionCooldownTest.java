package com.shotzok.reports;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class SubmissionCooldownTest {
    @Test
    void countsRemainingSecondsAndExpires() {
        SubmissionCooldown cooldown = new SubmissionCooldown();
        UUID player = UUID.randomUUID();
        cooldown.start(player, 1_000L, 60);

        assertEquals(60, cooldown.remainingSeconds(player, 1_000L));
        assertEquals(1, cooldown.remainingSeconds(player, 60_001L));
        assertEquals(0, cooldown.remainingSeconds(player, 61_000L));
    }
}
