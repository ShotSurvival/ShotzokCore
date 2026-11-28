package com.shotzok.challenges.sell;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

class SellChallengeScheduleTest {
    private final SellChallengeSchedule schedule =
            new SellChallengeSchedule(
                    ZoneId.of("Europe/Brussels"),
                    LocalTime.MIDNIGHT);

    @Test
    void remainingTextKeepsTodaysDefaultAndHonoursAConfiguredFormat() {
        // 19:15Z is 21:15 in Brussels (CEST), 2h45m before the midnight reset.
        Instant instant = Instant.parse("2026-07-29T19:15:00Z");

        assertEquals("2h 45m", schedule.remaining(instant));
        assertEquals("2h 45m", schedule.remaining(instant, null));
        assertEquals("2h 45m", schedule.remaining(instant, " "));
        assertEquals("2u 45min",
                schedule.remaining(instant, "%hours%u %minutes%min"));
    }

    @Test
    void resetBoundaryUsesHalfOpenIntervals() {
        SellChallengeSchedule.Cycle before =
                schedule.cycle(Instant.parse("2026-07-29T21:59:59.999Z"));
        SellChallengeSchedule.Cycle after =
                schedule.cycle(Instant.parse("2026-07-29T22:00:00Z"));

        assertEquals("2026-07-29", before.id());
        assertEquals("2026-07-30", after.id());
        assertEquals(before.end(), after.start());
    }

    @Test
    void resetTimesInsideTheSpringGapOrAutumnOverlapNeverThrowAndStayContiguous() {
        for (LocalTime reset : new LocalTime[] {
                LocalTime.of(2, 30), LocalTime.of(2, 0), LocalTime.of(3, 0),
                LocalTime.MIDNIGHT}) {
            SellChallengeSchedule dst = new SellChallengeSchedule(
                    ZoneId.of("Europe/Brussels"), reset);
            for (String from : new String[] {"2026-03-27T00:00:00Z", "2026-10-23T00:00:00Z"}) {
                Instant instant = Instant.parse(from);
                SellChallengeSchedule.Cycle previous = dst.cycle(instant);
                // Every 5 minutes across four days, including both transitions.
                for (int step = 0; step < 4 * 24 * 12; step++) {
                    instant = instant.plusSeconds(300L);
                    SellChallengeSchedule.Cycle cycle = dst.cycle(instant);
                    assertTrue(!instant.isBefore(cycle.start()) && instant.isBefore(cycle.end()));
                    if (!cycle.id().equals(previous.id())) {
                        assertEquals(previous.end(), cycle.start());
                        assertEquals(java.time.LocalDate.parse(previous.id()).plusDays(1L),
                                java.time.LocalDate.parse(cycle.id()));
                    }
                    previous = cycle;
                }
            }
        }
        // 02:30 does not exist on 2026-03-29; that reset happens at 03:30 CEST.
        SellChallengeSchedule gap = new SellChallengeSchedule(
                ZoneId.of("Europe/Brussels"), LocalTime.of(2, 30));
        SellChallengeSchedule.Cycle inGap = gap.cycle(Instant.parse("2026-03-29T01:10:00Z"));
        assertEquals("2026-03-28", inGap.id());
        assertEquals(Instant.parse("2026-03-29T01:30:00Z"), inGap.end());
    }

    @Test
    void daylightSavingCyclesRemainContiguousAndExplicit() {
        SellChallengeSchedule.Cycle spring =
                schedule.cycle(Instant.parse("2026-03-29T12:00:00Z"));
        SellChallengeSchedule.Cycle autumn =
                schedule.cycle(Instant.parse("2026-10-25T12:00:00Z"));

        assertEquals(23L, java.time.Duration.between(
                spring.start(),
                spring.end()).toHours());
        assertEquals(25L, java.time.Duration.between(
                autumn.start(),
                autumn.end()).toHours());
        assertTrue(spring.start().isBefore(spring.end()));
        assertTrue(autumn.start().isBefore(autumn.end()));
    }
}
