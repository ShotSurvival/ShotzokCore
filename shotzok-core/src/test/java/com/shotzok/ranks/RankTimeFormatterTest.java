package com.shotzok.ranks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import org.junit.jupiter.api.Test;

final class RankTimeFormatterTest {
    private static final RankTimeFormatter.Format FORMAT =
            new RankTimeFormatter.Format(
                    2, " ", "%value%d", "%value%h", "%value%m", "%value%s");

    @Test
    void showsTheTwoLargestUsefulUnits() {
        assertEquals("30d 4h", RankTimeFormatter.format(
                Duration.ofDays(30).plusHours(4).plusMinutes(12), FORMAT));
        assertEquals("41m 12s", RankTimeFormatter.format(
                Duration.ofMinutes(41).plusSeconds(12), FORMAT));
        assertEquals("12s", RankTimeFormatter.format(
                Duration.ofSeconds(12), FORMAT));
    }

    @Test
    void clampsSubSecondAndNegativeDurationsToZero() {
        assertEquals("0s", RankTimeFormatter.format(
                Duration.ofMillis(900), FORMAT));
        assertEquals("0s", RankTimeFormatter.format(
                Duration.ofSeconds(-1), FORMAT));
    }

    @Test
    void rejectsUnitTemplatesWithoutValuePlaceholder() {
        assertThrows(IllegalArgumentException.class,
                () -> new RankTimeFormatter.Format(
                        2, " ", "days", "%value%h", "%value%m", "%value%s"));
    }
}
