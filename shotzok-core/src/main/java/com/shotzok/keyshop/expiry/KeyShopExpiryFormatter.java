package com.shotzok.keyshop.expiry;

import java.util.Objects;

/**
 * Turns a remaining duration into the short text shown in the countdown line.
 *
 * <p>Two units at most, largest first: {@code 23h 41m}, {@code 41m 12s},
 * {@code 12s}. Seconds are deliberately hidden while hours remain, because a
 * tooltip that only refreshes when the client is sent the slot would otherwise
 * advertise a precision it does not have.
 */
public final class KeyShopExpiryFormatter {
    private static final long SECOND_MILLIS = 1_000L;
    private static final long MINUTE_MILLIS = 60L * SECOND_MILLIS;
    private static final long HOUR_MILLIS = 60L * MINUTE_MILLIS;
    private static final long DAY_MILLIS = 24L * HOUR_MILLIS;

    private KeyShopExpiryFormatter() {
    }

    /**
     * The unit suffixes appended to each number. Owner-configurable display
     * text ({@code timed-gear.expiry-line.units.*} in keyshop.yml); it only
     * ever reaches the outbound packet, never an item's real lore.
     */
    public record Units(String day, String hour, String minute, String second) {
        public static final Units DEFAULT = new Units("d", "h", "m", "s");

        public Units {
            Objects.requireNonNull(day, "day");
            Objects.requireNonNull(hour, "hour");
            Objects.requireNonNull(minute, "minute");
            Objects.requireNonNull(second, "second");
        }
    }

    /**
     * @param remainingMillis milliseconds left; a negative or zero value is
     *                        already spent and renders as {@code 0s}
     */
    public static String format(long remainingMillis) {
        return format(remainingMillis, Units.DEFAULT);
    }

    /** {@link #format(long)} with owner-configured unit suffixes. */
    public static String format(long remainingMillis, Units units) {
        Units unit = units == null ? Units.DEFAULT : units;
        if (remainingMillis <= 0L) {
            return "0" + unit.second();
        }
        long days = remainingMillis / DAY_MILLIS;
        long hours = remainingMillis % DAY_MILLIS / HOUR_MILLIS;
        long minutes = remainingMillis % HOUR_MILLIS / MINUTE_MILLIS;
        long seconds = remainingMillis % MINUTE_MILLIS / SECOND_MILLIS;
        if (days > 0L) {
            return hours > 0L
                    ? days + unit.day() + " " + hours + unit.hour()
                    : days + unit.day();
        }
        if (hours > 0L) {
            return minutes > 0L
                    ? hours + unit.hour() + " " + minutes + unit.minute()
                    : hours + unit.hour();
        }
        if (minutes > 0L) {
            return seconds > 0L
                    ? minutes + unit.minute() + " " + seconds + unit.second()
                    : minutes + unit.minute();
        }
        return seconds + unit.second();
    }
}
