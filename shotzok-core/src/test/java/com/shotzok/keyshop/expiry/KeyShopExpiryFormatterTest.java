package com.shotzok.keyshop.expiry;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class KeyShopExpiryFormatterTest {
    private static final long SECOND = 1_000L;
    private static final long MINUTE = 60L * SECOND;
    private static final long HOUR = 60L * MINUTE;
    private static final long DAY = 24L * HOUR;

    @Test
    void showsAtMostTwoUnitsLargestFirst() {
        assertEquals("23h 41m", KeyShopExpiryFormatter.format(23 * HOUR + 41 * MINUTE));
        assertEquals("41m 12s", KeyShopExpiryFormatter.format(41 * MINUTE + 12 * SECOND));
        assertEquals("12s", KeyShopExpiryFormatter.format(12 * SECOND));
        assertEquals("1d 2h", KeyShopExpiryFormatter.format(DAY + 2 * HOUR));
    }

    @Test
    void dropsAnEmptySmallerUnitInsteadOfPrintingZero() {
        assertEquals("2h", KeyShopExpiryFormatter.format(2 * HOUR));
        assertEquals("5m", KeyShopExpiryFormatter.format(5 * MINUTE));
        assertEquals("3d", KeyShopExpiryFormatter.format(3 * DAY));
    }

    @Test
    void secondsAreHiddenWhileHoursRemain() {
        /*
         * The tooltip only refreshes when the client is sent the slot again, so
         * a seconds counter next to an hours counter would advertise a
         * precision the projection cannot actually keep up with.
         */
        assertEquals("23h 59m", KeyShopExpiryFormatter.format(
                23 * HOUR + 59 * MINUTE + 59 * SECOND));
        assertEquals("1d 1h", KeyShopExpiryFormatter.format(
                DAY + HOUR + 59 * MINUTE + 59 * SECOND));
    }

    @Test
    void anythingAlreadySpentReadsAsZeroRatherThanNegative() {
        // Between the expiry instant and the next time something looks at the
        // item, the countdown is still on screen. It must not count upwards.
        assertEquals("0s", KeyShopExpiryFormatter.format(0L));
        assertEquals("0s", KeyShopExpiryFormatter.format(-1L));
        assertEquals("0s", KeyShopExpiryFormatter.format(-5 * DAY));
        assertEquals("0s", KeyShopExpiryFormatter.format(Long.MIN_VALUE));
    }

    @Test
    void aSubSecondRemainderStillReadsAsZeroSeconds() {
        assertEquals("0s", KeyShopExpiryFormatter.format(999L));
        assertEquals("1s", KeyShopExpiryFormatter.format(SECOND));
    }

    @Test
    void anAbsurdlyDistantExpiryStillFormats() {
        assertEquals("106751991167d 7h", KeyShopExpiryFormatter.format(Long.MAX_VALUE));
    }

    @Test
    void ownerUnitsReplaceTheShippedSuffixesAndDefaultsMatchThem() {
        KeyShopExpiryFormatter.Units dutch =
                new KeyShopExpiryFormatter.Units("d", "u", "m", "s");
        assertEquals("23u 41m", KeyShopExpiryFormatter.format(23 * HOUR + 41 * MINUTE, dutch));
        KeyShopExpiryFormatter.Units words =
                new KeyShopExpiryFormatter.Units(" days", " hours", " min", " sec");
        assertEquals("1 days 2 hours", KeyShopExpiryFormatter.format(DAY + 2 * HOUR, words));
        assertEquals("0 sec", KeyShopExpiryFormatter.format(0L, words));
        assertEquals(KeyShopExpiryFormatter.format(41 * MINUTE + 12 * SECOND),
                KeyShopExpiryFormatter.format(41 * MINUTE + 12 * SECOND,
                        KeyShopExpiryFormatter.Units.DEFAULT));
        assertEquals("12s", KeyShopExpiryFormatter.format(12 * SECOND, null));
    }

    @Test
    void theLineConfigRendersWithItsOwnUnits() {
        KeyShopExpiryLineConfig line = new KeyShopExpiryLineConfig(
                true, "Expires in %time%", "%blocks%",
                new KeyShopExpiryFormatter.Units("d", "u", "m", "s"));
        assertEquals("Expires in 2u",
                net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
                        .plainText().serialize(line.renderRemaining(2 * HOUR)));
        assertEquals(KeyShopExpiryFormatter.Units.DEFAULT,
                KeyShopExpiryLineConfig.defaults().units());
    }
}
