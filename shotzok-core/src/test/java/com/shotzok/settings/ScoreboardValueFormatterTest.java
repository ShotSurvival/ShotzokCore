package com.shotzok.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ScoreboardValueFormatterTest {
    @Test
    void formatsLargeKeyBalancesCompactly() {
        assertEquals("950", ScoreboardValueFormatter.compactNumber(950D));
        assertEquals("4.7k", ScoreboardValueFormatter.compactNumber(4_700D));
        assertEquals("2m", ScoreboardValueFormatter.compactNumber(2_000_000D));
    }

    @Test
    void formatsPlaytimeWithoutUnnecessaryParts() {
        assertEquals("45m", ScoreboardValueFormatter.playtime(45 * 60 * 20));
        assertEquals("1d 21h", ScoreboardValueFormatter.playtime(45 * 60 * 60 * 20));
        assertEquals("2h 30m", ScoreboardValueFormatter.playtime(150 * 60 * 20));
    }

    @Test
    void formatsDayBoundaryAndLargeOfflineStatisticsConsistently() {
        assertEquals("0m", ScoreboardValueFormatter.playtime(-1));
        assertEquals("23h 59m", ScoreboardValueFormatter.playtime((24 * 60 - 1) * 60 * 20));
        assertEquals("1d", ScoreboardValueFormatter.playtime(24 * 60 * 60 * 20));
        assertEquals("1d 1m", ScoreboardValueFormatter.playtime((24 * 60 + 1) * 60 * 20));
        assertEquals("2d 3h 12m", ScoreboardValueFormatter.playtime((51L * 60 + 12) * 60 * 20));
        assertEquals("2000d", ScoreboardValueFormatter.playtime(2000L * 24 * 60 * 60 * 20));
    }
}
