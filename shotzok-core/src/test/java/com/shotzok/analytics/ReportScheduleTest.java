package com.shotzok.analytics;

import static com.shotzok.analytics.AnalyticsStoreTest.ZONE;
import static com.shotzok.analytics.AnalyticsStoreTest.local;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class ReportScheduleTest {
    private static final Instant LONG_AGO = local(2026, 1, 1, 0, 0);

    @Test
    void periodsAreCalendarDaysAcrossDaylightSavingChanges() {
        AnalyticsPeriod spring = AnalyticsPeriod.daily(LocalDate.of(2026, 3, 29), ZONE);
        assertEquals(Duration.ofHours(23), spring.length());
        assertEquals(Duration.ofHours(24), Duration.between(spring.previousStart(), spring.previousEnd()));
        assertEquals(Duration.ofHours(25), AnalyticsPeriod.daily(LocalDate.of(2026, 10, 25), ZONE).length());
        assertEquals("daily:2026-03-29", spring.key());

        AnalyticsPeriod week = AnalyticsPeriod.weekly(LocalDate.of(2026, 9, 14), ZONE);
        assertEquals("weekly:2026-09-14", week.key());
        assertEquals(LocalDate.of(2026, 9, 20), week.lastDay());
        assertEquals(local(2026, 9, 7, 0, 0), week.previousStart().toInstant());
        assertEquals(week.start(), week.previousEnd());
    }

    @Test
    void commandPeriodsEndNowAndCompareWithTheSameTimeEarlier() {
        Instant now = local(2026, 9, 25, 15, 0);
        AnalyticsPeriod today = AnalyticsPeriod.forChoice("today", now, ZONE).orElseThrow();
        assertEquals(local(2026, 9, 25, 0, 0), today.start().toInstant());
        assertEquals(now, today.end().toInstant());
        assertEquals(local(2026, 9, 24, 0, 0), today.previousStart().toInstant());
        assertEquals(local(2026, 9, 24, 15, 0), today.previousEnd().toInstant());
        assertTrue(today.hourlyChart());

        AnalyticsPeriod yesterday = AnalyticsPeriod.forChoice("YESTERDAY", now, ZONE).orElseThrow();
        assertEquals(local(2026, 9, 24, 0, 0), yesterday.start().toInstant());
        assertEquals(local(2026, 9, 25, 0, 0), yesterday.end().toInstant());

        AnalyticsPeriod week = AnalyticsPeriod.forChoice("7d", now, ZONE).orElseThrow();
        assertEquals(local(2026, 9, 19, 0, 0), week.start().toInstant());
        assertEquals(local(2026, 9, 12, 0, 0), week.previousStart().toInstant());
        assertEquals(local(2026, 9, 18, 15, 0), week.previousEnd().toInstant());
        assertTrue(!week.hourlyChart());

        AnalyticsPeriod month = AnalyticsPeriod.forChoice(null, now, ZONE).orElseThrow();
        assertEquals(AnalyticsPeriod.Kind.LAST_7_DAYS, month.kind(), "no choice means 7d");
        assertEquals(local(2026, 8, 27, 0, 0),
                AnalyticsPeriod.forChoice("30d", now, ZONE).orElseThrow().start().toInstant());
        assertEquals(Optional.empty(), AnalyticsPeriod.forChoice("forever", now, ZONE));

        // On the short spring day "today" still compares the same elapsed time.
        AnalyticsPeriod shortDay = AnalyticsPeriod.forChoice("today", local(2026, 3, 29, 15, 0), ZONE).orElseThrow();
        assertEquals(shortDay.length(), Duration.between(shortDay.previousStart(), shortDay.previousEnd()));
    }

    @Test
    void theDailyReportIsDueAtItsTimeAndCoversThePreviousDay() throws Exception {
        AnalyticsSettings settings = AnalyticsSettingsTest.shipped();
        assertEquals(List.of(), keys(settings, local(2026, 9, 24, 8, 59), Map.of()),
                "yesterday's 09:00 is more than 12 hours ago and today's is still ahead");
        assertEquals(List.of("daily:2026-09-23"), keys(settings, local(2026, 9, 24, 9, 0), Map.of()));
        assertEquals(List.of(), keys(settings, local(2026, 9, 24, 9, 1),
                Map.of("daily", "daily:2026-09-23")), "a restart does not send it again");
    }

    @Test
    void aMissedReportIsSentOnceInsideTheCatchUpWindowAndSkippedAfterIt() throws Exception {
        AnalyticsSettings settings = AnalyticsSettingsTest.shipped();
        assertEquals(List.of("daily:2026-09-23"), keys(settings, local(2026, 9, 24, 20, 59), Map.of()));
        assertEquals(List.of(), keys(settings, local(2026, 9, 24, 21, 1), Map.of()));

        AnalyticsSettings noCatchUp = with(yaml -> yaml.set("reports.catch-up-hours", 0));
        assertEquals(List.of("daily:2026-09-23"), keys(noCatchUp, local(2026, 9, 24, 9, 4), Map.of()));
        assertEquals(List.of(), keys(noCatchUp, local(2026, 9, 24, 9, 6), Map.of()));
    }

    @Test
    void theWeeklyReportCoversThePreviousSevenDays() throws Exception {
        AnalyticsSettings settings = AnalyticsSettingsTest.shipped();
        List<ReportSchedule.Due> due = ReportSchedule.due(settings, local(2026, 9, 28, 9, 10), Map.of(), LONG_AGO);
        assertEquals(List.of("daily:2026-09-27", "weekly:2026-09-21"), due.stream().map(ReportSchedule.Due::key).toList());
        ReportSchedule.Due weekly = due.get(1);
        assertEquals(ReportSchedule.WEEKLY, weekly.kind());
        assertEquals(local(2026, 9, 21, 0, 0), weekly.period().start().toInstant());
        assertEquals(local(2026, 9, 28, 0, 0), weekly.period().end().toInstant());
        assertEquals(local(2026, 9, 28, 9, 0), weekly.scheduledAt());
        assertEquals(List.of("daily:2026-09-26"), keys(settings, local(2026, 9, 27, 9, 30), Map.of()),
                "Sunday: last Monday's weekly report is long past");

        AnalyticsSettings off = with(yaml -> {
            yaml.set("reports.weekly.enabled", false);
            yaml.set("reports.daily.enabled", false);
        });
        assertEquals(List.of(), keys(off, local(2026, 9, 28, 9, 10), Map.of()));
    }

    @Test
    void periodsThatEndedBeforeCollectionStartedAreNeverSent() throws Exception {
        AnalyticsSettings settings = AnalyticsSettingsTest.shipped();
        List<ReportSchedule.Due> due = ReportSchedule.due(settings, local(2026, 9, 24, 9, 5), Map.of(),
                local(2026, 9, 24, 0, 30));
        assertEquals(List.of(), due);
        assertEquals(1, ReportSchedule.due(settings, local(2026, 9, 24, 9, 5), Map.of(),
                local(2026, 9, 23, 23, 0)).size(), "a partly covered day is still reported");
    }

    @Test
    void scheduledTimesInsideDaylightSavingGapsAndOverlapsFireOnce() throws Exception {
        AnalyticsSettings night = with(yaml -> {
            yaml.set("reports.daily.time", "02:30");
            yaml.set("reports.weekly.enabled", false);
        });
        // 29 March 2026: 02:00-03:00 does not exist; 02:30 moves to 03:30.
        assertEquals(List.of(), keys(night, local(2026, 3, 29, 3, 29), Map.of("daily", "daily:2026-03-27")));
        assertEquals(List.of("daily:2026-03-28"), keys(night, local(2026, 3, 29, 3, 30),
                Map.of("daily", "daily:2026-03-27")));
        // 25 October 2026: 02:30 happens twice; once sent, the second pass is the same key.
        Instant first = java.time.ZonedDateTime.of(2026, 10, 25, 2, 30, 0, 0, ZONE).toInstant();
        assertEquals(List.of("daily:2026-10-24"), keys(night, first, Map.of()));
        assertEquals(List.of(), keys(night, first.plus(Duration.ofHours(1)), Map.of("daily", "daily:2026-10-24")));
    }

    private static List<String> keys(AnalyticsSettings settings, Instant now, Map<String, String> sent) {
        return ReportSchedule.due(settings, now, sent, LONG_AGO).stream().map(ReportSchedule.Due::key).toList();
    }

    private static AnalyticsSettings with(java.util.function.Consumer<YamlConfiguration> change) throws Exception {
        YamlConfiguration yaml = AnalyticsSettingsTest.shippedYaml();
        change.accept(yaml);
        return AnalyticsSettings.decode(yaml);
    }
}
