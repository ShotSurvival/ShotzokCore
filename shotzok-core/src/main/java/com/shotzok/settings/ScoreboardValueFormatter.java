package com.shotzok.settings;

import java.util.Locale;

public final class ScoreboardValueFormatter {
    private ScoreboardValueFormatter() {
    }

    public static String compactNumber(double value) {
        double absolute = Math.abs(value);
        if (absolute < 1_000D) {
            return wholeOrDecimal(value);
        }
        if (absolute < 1_000_000D) {
            return wholeOrDecimal(value / 1_000D) + "k";
        }
        if (absolute < 1_000_000_000D) {
            return wholeOrDecimal(value / 1_000_000D) + "m";
        }
        return wholeOrDecimal(value / 1_000_000_000D) + "b";
    }

    public static String playtime(int ticks) {
        return playtime((long) ticks);
    }

    /** Shared by scoreboard, online/offline profiles and playtime leaderboards. */
    public static String playtime(long ticks) {
        long minutes = Math.max(0L, ticks / 20L / 60L);
        if (minutes < 60L) {
            return minutes + "m";
        }
        long hours = minutes / 60L;
        long remainingMinutes = minutes % 60L;
        if (hours >= 24L) {
            long days = hours / 24L;
            long remainingHours = hours % 24L;
            return days + "d" + (remainingHours == 0L ? "" : " " + remainingHours + "h")
                    + (remainingMinutes == 0L ? "" : " " + remainingMinutes + "m");
        }
        return remainingMinutes == 0L ? hours + "h" : hours + "h " + remainingMinutes + "m";
    }

    private static String wholeOrDecimal(double value) {
        if (Math.abs(value - Math.rint(value)) < 0.05D) {
            return String.format(Locale.ROOT, "%.0f", value);
        }
        return String.format(Locale.ROOT, "%.1f", value);
    }
}
