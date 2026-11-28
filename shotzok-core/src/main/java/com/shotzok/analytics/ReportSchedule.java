package com.shotzok.analytics;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Decides which automatic reports are due.
 *
 * <p>Only the most recent scheduled time of each report is ever considered.
 * It is due when that time has passed, no more than the catch-up window ago
 * (at least {@link AnalyticsSettings#MINIMUM_SEND_WINDOW}), its period key was
 * not already recorded as sent, and analytics was already collecting before
 * the period ended. So a restart never resends a report, a server that was
 * offline at 09:00 sends it once when it comes back inside the window, and a
 * report missed by more than the window is skipped rather than sent late.
 */
public final class ReportSchedule {
    public static final String DAILY = "daily";
    public static final String WEEKLY = "weekly";

    private ReportSchedule() {
    }

    /** One report to send: {@code kind} is daily or weekly. */
    public record Due(String kind, AnalyticsPeriod period, Instant scheduledAt) {
        public Due {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(period, "period");
            Objects.requireNonNull(scheduledAt, "scheduledAt");
        }

        /** The idempotency key, e.g. {@code daily:2026-09-24}. */
        public String key() {
            return period.key();
        }
    }

    public static List<Due> due(
            AnalyticsSettings settings,
            Instant now,
            Map<String, String> lastSent,
            Instant collectingSince
    ) {
        List<Due> result = new ArrayList<>();
        Duration window = settings.catchUp().compareTo(AnalyticsSettings.MINIMUM_SEND_WINDOW) < 0
                ? AnalyticsSettings.MINIMUM_SEND_WINDOW
                : settings.catchUp();
        for (Due candidate : latest(settings, now)) {
            if (Duration.between(candidate.scheduledAt(), now).compareTo(window) > 0) {
                continue;
            }
            if (candidate.key().equals(lastSent.get(candidate.kind()))) {
                continue;
            }
            if (collectingSince != null && !candidate.period().end().toInstant().isAfter(collectingSince)) {
                continue;
            }
            result.add(candidate);
        }
        return List.copyOf(result);
    }

    /** The most recent scheduled occurrence of each enabled report at or before {@code now}. */
    static List<Due> latest(AnalyticsSettings settings, Instant now) {
        List<Due> result = new ArrayList<>(2);
        latestDaily(settings, now).ifPresent(result::add);
        latestWeekly(settings, now).ifPresent(result::add);
        return result;
    }

    static Optional<Due> latestDaily(AnalyticsSettings settings, Instant now) {
        if (!settings.daily().enabled()) {
            return Optional.empty();
        }
        ZoneId zone = settings.zone();
        LocalDate date = now.atZone(zone).toLocalDate();
        ZonedDateTime scheduled = ZonedDateTime.of(date, settings.daily().time(), zone);
        if (scheduled.toInstant().isAfter(now)) {
            date = date.minusDays(1);
            scheduled = ZonedDateTime.of(date, settings.daily().time(), zone);
        }
        return Optional.of(new Due(DAILY, AnalyticsPeriod.daily(date.minusDays(1), zone),
                scheduled.toInstant()));
    }

    static Optional<Due> latestWeekly(AnalyticsSettings settings, Instant now) {
        AnalyticsSettings.Schedule weekly = settings.weekly();
        if (!weekly.enabled()) {
            return Optional.empty();
        }
        ZoneId zone = settings.zone();
        LocalDate date = now.atZone(zone).toLocalDate()
                .with(TemporalAdjusters.previousOrSame(weekly.day()));
        ZonedDateTime scheduled = ZonedDateTime.of(date, weekly.time(), zone);
        if (scheduled.toInstant().isAfter(now)) {
            date = date.minusWeeks(1);
            scheduled = ZonedDateTime.of(date, weekly.time(), zone);
        }
        return Optional.of(new Due(WEEKLY, AnalyticsPeriod.weekly(date.minusDays(7), zone),
                scheduled.toInstant()));
    }
}
