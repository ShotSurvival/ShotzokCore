package com.shotzok.analytics;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * One reporting window {@code [start, end)} and the equal window before it,
 * used for the deltas.
 *
 * <p>Days are calendar days in the configured zone, so a daily period is 23 or
 * 25 hours long across a daylight-saving change. The previous window of a
 * whole-day period is the same number of calendar days earlier; the previous
 * window of a period that ends now (today, 7d, 30d) is shifted back by the same
 * number of calendar days and covers the same time of day.
 */
public record AnalyticsPeriod(
        Kind kind,
        String key,
        ZonedDateTime start,
        ZonedDateTime end,
        ZonedDateTime previousStart,
        ZonedDateTime previousEnd,
        boolean endsNow
) {
    public enum Kind {
        TODAY("today"),
        YESTERDAY("yesterday"),
        LAST_7_DAYS("7d"),
        LAST_30_DAYS("30d"),
        DAILY_REPORT("daily"),
        WEEKLY_REPORT("weekly");

        private final String id;

        Kind(String id) {
            this.id = id;
        }

        /** The analytics.yml period name and command choice. */
        public String id() {
            return id;
        }
    }

    /** The command choices, in the order Discord and tab completion show them. */
    public static final List<String> CHOICES = List.of("today", "yesterday", "7d", "30d");
    public static final String DEFAULT_CHOICE = "7d";

    public AnalyticsPeriod {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(end, "end");
        Objects.requireNonNull(previousStart, "previousStart");
        Objects.requireNonNull(previousEnd, "previousEnd");
        if (end.isBefore(start) || previousEnd.isBefore(previousStart)) {
            throw new IllegalArgumentException("period ends before it starts");
        }
    }

    public ZoneId zone() {
        return start.getZone();
    }

    public LocalDate firstDay() {
        return start.toLocalDate();
    }

    /** The last calendar day inside the period. */
    public LocalDate lastDay() {
        if (endsNow) {
            return end.toLocalDate();
        }
        return end.toLocalDate().minusDays(1).isBefore(start.toLocalDate())
                ? start.toLocalDate()
                : end.toLocalDate().minusDays(1);
    }

    /** True for single-day periods, which get an hourly online chart. */
    public boolean hourlyChart() {
        return kind == Kind.TODAY || kind == Kind.YESTERDAY || kind == Kind.DAILY_REPORT;
    }

    public Duration length() {
        return Duration.between(start, end);
    }

    /** A command choice (today, yesterday, 7d, 30d) at {@code now}. */
    public static Optional<AnalyticsPeriod> forChoice(String choice, Instant now, ZoneId zone) {
        String normalized = choice == null ? DEFAULT_CHOICE : choice.strip().toLowerCase(Locale.ROOT);
        ZonedDateTime current = now.atZone(zone);
        ZonedDateTime today = current.toLocalDate().atStartOfDay(zone);
        return switch (normalized) {
            case "today" -> Optional.of(rolling(Kind.TODAY, today, current, 1));
            case "yesterday" -> Optional.of(days(Kind.YESTERDAY, "yesterday",
                    current.toLocalDate().minusDays(1), 1, zone));
            case "7d" -> Optional.of(rolling(Kind.LAST_7_DAYS,
                    current.toLocalDate().minusDays(6).atStartOfDay(zone), current, 7));
            case "30d" -> Optional.of(rolling(Kind.LAST_30_DAYS,
                    current.toLocalDate().minusDays(29).atStartOfDay(zone), current, 30));
            default -> Optional.empty();
        };
    }

    /** The daily report of one calendar day. */
    public static AnalyticsPeriod daily(LocalDate day, ZoneId zone) {
        return days(Kind.DAILY_REPORT, "daily:" + day, day, 1, zone);
    }

    /** The weekly report of the 7 days starting on {@code firstDay}. */
    public static AnalyticsPeriod weekly(LocalDate firstDay, ZoneId zone) {
        return days(Kind.WEEKLY_REPORT, "weekly:" + firstDay, firstDay, 7, zone);
    }

    private static AnalyticsPeriod days(Kind kind, String key, LocalDate first, int days, ZoneId zone) {
        ZonedDateTime start = first.atStartOfDay(zone);
        ZonedDateTime end = first.plusDays(days).atStartOfDay(zone);
        return new AnalyticsPeriod(kind, key, start, end,
                first.minusDays(days).atStartOfDay(zone), start, false);
    }

    private static AnalyticsPeriod rolling(Kind kind, ZonedDateTime start, ZonedDateTime now, int days) {
        ZonedDateTime previousStart = start.toLocalDate().minusDays(days).atStartOfDay(start.getZone());
        // Same elapsed time into the earlier window, capped at the current window start.
        ZonedDateTime previousEnd = previousStart.plus(Duration.between(start, now));
        if (previousEnd.isAfter(start)) {
            previousEnd = start;
        }
        return new AnalyticsPeriod(kind, kind.id(), start, now, previousStart, previousEnd, true);
    }
}
