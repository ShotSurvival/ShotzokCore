package com.shotzok.challenges;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

class ChallengeScheduleTest {
    private final ChallengeSchedule schedule = new ChallengeSchedule(ZoneId.of("Europe/Brussels"), LocalTime.MIDNIGHT);

    @Test
    void usesBrusselsCalendarDate() {
        assertEquals("2026-07-12", schedule.cycleId(Instant.parse("2026-07-11T22:30:00Z")));
    }

    @Test
    void calculatesNextMidnightAcrossDaylightSavingTime() {
        assertEquals(Instant.parse("2026-03-29T22:00:00Z"), schedule.nextReset(Instant.parse("2026-03-29T10:00:00Z")));
    }
}
