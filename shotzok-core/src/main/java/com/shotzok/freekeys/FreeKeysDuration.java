package com.shotzok.freekeys;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class FreeKeysDuration {
    private static final Pattern DURATION = Pattern.compile("([0-9]+)\\s*([smhdw])", Pattern.CASE_INSENSITIVE);
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private FreeKeysDuration() {
    }

    static long parseMillis(String input) {
        if (input == null) {
            return -1L;
        }
        Matcher matcher = DURATION.matcher(input.trim());
        if (!matcher.matches()) {
            return -1L;
        }
        try {
            long amount = Long.parseLong(matcher.group(1));
            long multiplier = switch (matcher.group(2).toLowerCase(Locale.ROOT)) {
                case "s" -> 1_000L;
                case "m" -> 60_000L;
                case "h" -> 3_600_000L;
                case "d" -> 86_400_000L;
                case "w" -> 604_800_000L;
                default -> -1L;
            };
            return amount <= 0L ? -1L : Math.multiplyExact(amount, multiplier);
        } catch (ArithmeticException | NumberFormatException exception) {
            return -1L;
        }
    }

    static long parseStartMillis(String input, long nowMillis, ZoneId zone) {
        if (input == null || input.isBlank() || input.trim().equalsIgnoreCase("now")) {
            return nowMillis;
        }
        long delay = parseMillis(input);
        if (delay > 0L) {
            try {
                return Math.addExact(nowMillis, delay);
            } catch (ArithmeticException exception) {
                return -1L;
            }
        }
        try {
            return LocalDateTime.parse(input.trim(), DATE_TIME)
                    .atZone(zone)
                    .toInstant()
                    .toEpochMilli();
        } catch (DateTimeParseException exception) {
            return -1L;
        }
    }

    static String formatSeconds(long seconds) {
        if (seconds <= 0L) {
            return "Disabled";
        }
        long days = seconds / 86_400L;
        long hours = (seconds % 86_400L) / 3_600L;
        long minutes = (seconds % 3_600L) / 60L;
        if (days > 0L) {
            return days + "d " + hours + "h";
        }
        if (hours > 0L) {
            return hours + "h " + minutes + "m";
        }
        return Math.max(1L, minutes) + "m";
    }

    static String formatMillis(long millis) {
        return formatElapsedSeconds(Math.max(0L, millis / 1_000L));
    }

    static String formatElapsedSeconds(long seconds) {
        long safeSeconds = Math.max(0L, seconds);
        long days = safeSeconds / 86_400L;
        long hours = (safeSeconds % 86_400L) / 3_600L;
        long minutes = (safeSeconds % 3_600L) / 60L;
        if (days > 0L) {
            return days + "d " + hours + "h";
        }
        if (hours > 0L) {
            return hours + "h " + minutes + "m";
        }
        return minutes + "m";
    }
}
