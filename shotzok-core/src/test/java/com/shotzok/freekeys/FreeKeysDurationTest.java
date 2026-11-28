package com.shotzok.freekeys;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.ZoneId;
import org.junit.jupiter.api.Test;

class FreeKeysDurationTest {
    @Test
    void parsesSupportedDurationUnits() {
        assertEquals(30L * 60_000L, FreeKeysDuration.parseMillis("30m"));
        assertEquals(12L * 3_600_000L, FreeKeysDuration.parseMillis("12h"));
        assertEquals(3L * 86_400_000L, FreeKeysDuration.parseMillis("3d"));
        assertEquals(604_800_000L, FreeKeysDuration.parseMillis("1w"));
        assertEquals(-1L, FreeKeysDuration.parseMillis("tomorrow"));
    }

    @Test
    void parsesImmediateDelayAndCalendarStarts() {
        long now = 2_000_000_000_000L;
        assertEquals(now, FreeKeysDuration.parseStartMillis("now", now, ZoneId.of("Europe/Brussels")));
        assertEquals(now + 7_200_000L,
                FreeKeysDuration.parseStartMillis("2h", now, ZoneId.of("Europe/Brussels")));
        assertEquals(
                1_785_607_200_000L,
                FreeKeysDuration.parseStartMillis(
                        "2026-08-01 20:00",
                        now,
                        ZoneId.of("Europe/Brussels")));
    }

    @Test
    void distinguishesDisabledWindowsFromZeroPlaytime() {
        assertEquals("Disabled", FreeKeysDuration.formatSeconds(0L));
        assertEquals("0m", FreeKeysDuration.formatElapsedSeconds(0L));
        assertEquals("1h 0m", FreeKeysDuration.formatElapsedSeconds(3_600L));
    }
}
