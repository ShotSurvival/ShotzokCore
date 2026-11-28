package com.shotzok.ranks;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Bounded, owner-formatted remaining-time presentation for {@code /checkrank}. */
final class RankTimeFormatter {
    private RankTimeFormatter() {
    }

    static String format(Duration remaining, Format format) {
        Objects.requireNonNull(remaining, "remaining");
        Objects.requireNonNull(format, "format");
        long seconds = Math.max(0L, remaining.getSeconds());
        long days = seconds / 86_400L;
        seconds %= 86_400L;
        long hours = seconds / 3_600L;
        seconds %= 3_600L;
        long minutes = seconds / 60L;
        seconds %= 60L;

        List<String> parts = new ArrayList<>(4);
        add(parts, days, format.days());
        add(parts, hours, format.hours());
        add(parts, minutes, format.minutes());
        if (parts.isEmpty() || seconds > 0L) {
            add(parts, seconds, format.seconds());
        }
        if (parts.isEmpty()) {
            parts.add(format.seconds().replace("%value%", "0"));
        }
        return String.join(
                format.separator(),
                parts.subList(0, Math.min(format.maximumParts(), parts.size())));
    }

    private static void add(List<String> parts, long value, String template) {
        if (value > 0L) {
            parts.add(template.replace("%value%", Long.toString(value)));
        }
    }

    record Format(
            int maximumParts,
            String separator,
            String days,
            String hours,
            String minutes,
            String seconds
    ) {
        Format {
            if (maximumParts < 1 || maximumParts > 4) {
                throw new IllegalArgumentException(
                        "maximumParts must be between 1 and 4");
            }
            separator = Objects.requireNonNull(separator, "separator");
            days = unit(days, "days");
            hours = unit(hours, "hours");
            minutes = unit(minutes, "minutes");
            seconds = unit(seconds, "seconds");
        }

        private static String unit(String template, String name) {
            Objects.requireNonNull(template, name);
            if (!template.contains("%value%")) {
                throw new IllegalArgumentException(
                        name + " must contain %value%");
            }
            return template;
        }
    }
}
