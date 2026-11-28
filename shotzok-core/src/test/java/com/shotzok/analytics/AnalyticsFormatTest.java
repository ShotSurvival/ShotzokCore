package com.shotzok.analytics;

import static com.shotzok.analytics.AnalyticsStoreTest.ZONE;
import static com.shotzok.analytics.AnalyticsStoreTest.local;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.updatebook.UpdateReview;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

class AnalyticsFormatTest {
    @Test
    void deltasShowDirectionAndWholePercentages() throws Exception {
        AnalyticsSettings.Format format = AnalyticsSettingsTest.shipped().format();
        assertEquals("▲ 50%", AnalyticsFormat.delta(format, 150, 100));
        assertEquals("▼ 25%", AnalyticsFormat.delta(format, 75, 100));
        assertEquals("= 0%", AnalyticsFormat.delta(format, 1000, 1001), "rounds to 0%");
        assertEquals("▲ new", AnalyticsFormat.delta(format, 5, 0));
        assertEquals("", AnalyticsFormat.delta(format, 0, 0));
        assertEquals("▲ 1,900%", AnalyticsFormat.delta(format, 20, 1));
    }

    @Test
    void theSparklineScalesToTheBusiestHourAndMarksMissingHours() throws Exception {
        AnalyticsSettings.Format format = AnalyticsSettingsTest.shipped().format();
        Instant hour = local(2026, 9, 24, 0, 0);
        List<AnalyticsReport.HourPoint> points = List.of(
                new AnalyticsReport.HourPoint(hour, 0.0),
                new AnalyticsReport.HourPoint(hour.plusSeconds(3600), 7.0),
                new AnalyticsReport.HourPoint(hour.plusSeconds(7200), null),
                new AnalyticsReport.HourPoint(hour.plusSeconds(10800), 3.5));
        assertEquals("▁█·▅", AnalyticsFormat.sparkline(format, points));
        assertEquals("▁▁", AnalyticsFormat.sparkline(format, List.of(
                new AnalyticsReport.HourPoint(hour, 0.0), new AnalyticsReport.HourPoint(hour, 0.0))));
    }

    @Test
    void moneyAndDurationsUseTheConfiguredFormat() throws Exception {
        AnalyticsSettings.Format format = AnalyticsSettingsTest.shipped().format();
        assertEquals("$1.2K", AnalyticsFormat.money(format, 123_456));
        assertEquals("-$5", AnalyticsFormat.money(format, -500));
        assertEquals("2h 5m", AnalyticsFormat.duration(format, Duration.ofMinutes(125).toMillis()));
        assertEquals("1,000h 0m", AnalyticsFormat.duration(format, Duration.ofHours(1000).toMillis()));
    }

    @Test
    void reportValuesCoverEverySectionAndMarkUnknownEconomy() throws Exception {
        AnalyticsSettings settings = AnalyticsSettingsTest.shipped();
        Map<String, String> values = AnalyticsFormat.values(report(true), settings);
        assertEquals("Thu 24 Sep 2026", values.get("period"));
        assertEquals("12", values.get("unique"));
        assertEquals("▲ 20%", values.get("unique_delta"));
        assertEquals("50%", values.get("day_one"));
        assertEquals("n/a", values.get("day_seven"), "an empty cohort has no percentage");
        assertEquals("21:00", values.get("peak_time"));
        assertEquals("$250", values.get("sell"));
        assertEquals("▲ 150%", values.get("sell_delta"));
        assertEquals("+$20", values.get("supply_change"));
        assertEquals("1. Seller_1: $200", values.get("top_sellers").lines().findFirst().orElseThrow());
        assertEquals("Sell: 30 ▲ 50%\nAuction House: 4 ▲ new", values.get("features"));
        assertEquals("Sell 30, Auction House 4", values.get("features_inline"));
        assertEquals("4.5", values.get("review_average"));
        assertEquals("5★ 1 · 4★ 1 · 3★ 0 · 2★ 0 · 1★ 0", values.get("review_distribution"));
        assertEquals(24, values.get("sparkline").codePointCount(0, values.get("sparkline").length()));

        Map<String, String> offline = AnalyticsFormat.values(report(false), settings);
        assertEquals("n/a", offline.get("sell"));
        assertEquals("", offline.get("sell_delta"));
        assertEquals("n/a", offline.get("top_sellers"));
        assertEquals("", offline.get("review_edition"));
    }

    @Test
    void theChatSummaryInsertsValuesLiterallyAndSkipsBlankLines() throws Exception {
        AnalyticsSettings settings = AnalyticsSettingsTest.shipped();
        List<Component> lines = ShotzokAnalyticsModule.summary(report(true), settings);
        assertEquals(settings.chat().lines().size(), lines.size());
        String text = String.join("\n", lines.stream().map(PlainTextComponentSerializer.plainText()::serialize).toList());
        assertTrue(text.contains("Players: 12 ▲ 20%"), text);
        assertTrue(text.contains("Reviews <red>edition:"), "values are never parsed as formatting");
        assertFalse(text.contains("%unique%"));
    }

    @Test
    void sessionLengthMathUsesMedianBucketsAndAStrictBounceThreshold() {
        List<SessionLengths.Sample> samples = List.of(
                new SessionLengths.Sample(119_999, true), new SessionLengths.Sample(120_000, true),
                new SessionLengths.Sample(59_000, false), new SessionLengths.Sample(4 * 3_600_000L, false),
                new SessionLengths.Sample(300_000, false));
        AnalyticsReport.Sessions sessions = SessionLengths.summarize(samples, AnalyticsStoreTest.RULES);
        assertEquals(5, sessions.count());
        assertEquals(120_000L, sessions.medianMillis(), "odd count: the middle value");
        assertEquals((119_999L + 120_000L + 59_000L + 14_400_000L + 300_000L) / 5, sessions.averageMillis());
        assertEquals(List.of(1, 2, 1, 0, 0, 1), sessions.buckets(), "an edge value belongs to the bucket above it");
        assertEquals(2, sessions.bounces(), "exactly 120 s is not a bounce");
        assertEquals(2, sessions.newSessions());
        assertEquals(1, sessions.newBounces());

        AnalyticsReport.Sessions none = SessionLengths.summarize(List.of(), AnalyticsStoreTest.RULES);
        assertEquals(0, none.count());
        assertEquals(-1L, none.medianMillis());
        assertEquals(List.of(0, 0, 0, 0, 0, 0), none.buckets());
    }

    @Test
    void sessionValuesNameTheBucketsFromTheConfiguredEdges() throws Exception {
        AnalyticsSettings settings = AnalyticsSettingsTest.shipped();
        assertEquals(List.of("<1m", "1m-5m", "5m-15m", "15m-1h", "1h-3h", ">3h"),
                AnalyticsFormat.bucketLabels(settings.format(), settings.sessions().edges()));
        Map<String, String> values = AnalyticsFormat.values(report(true), settings);
        assertEquals("30%", values.get("bounce_rate"));
        assertEquals("50%", values.get("new_bounce_rate"));
        assertEquals("2/4", values.get("new_bounces") + "/" + values.get("new_sessions"));
        assertEquals("30m 0s", values.get("session_average"));
        assertEquals("10m 0s", values.get("session_median"));
        assertEquals("▲ 50%", values.get("session_average_delta"));
        assertEquals("<1m: 2 · 1m-5m: 3 · 5m-15m: 1 · 15m-1h: 2 · 1h-3h: 1 · >3h: 1", values.get("session_buckets"));
        assertEquals("2h 0m", AnalyticsFormat.sessionLength(settings.format(), 7_200_000L));
    }

    @Test
    void playerValuesShowOnlineOnlyWhenVisible() throws Exception {
        AnalyticsSettings settings = AnalyticsSettingsTest.shipped();
        PlayerSummary online = new PlayerSummary(UUID.randomUUID(), "Alpha", local(2026, 9, 1, 10, 0),
                local(2026, 9, 20, 10, 30), true, 3, 9_000_000L, 2_700_000L, 3_600_000L, 2);
        Map<String, String> values = AnalyticsFormat.playerValues(online, settings, ZONE);
        assertEquals("Online now", values.get("last_seen"));
        assertEquals("Tue 1 Sep 10:00", values.get("first_seen"));
        assertEquals("2h 30m", values.get("playtime"));
        assertEquals("45m 0s", values.get("average_session"));
        assertEquals("1h 0m", values.get("longest_session"));
        assertEquals("90", values.get("retention_days"));
        PlayerSummary never = new PlayerSummary(online.player(), "Alpha", online.firstSeen(), null, false, 0, 0, -1, 0, 0);
        Map<String, String> fresh = AnalyticsFormat.playerValues(never, settings, ZONE);
        assertEquals("Never", fresh.get("last_seen"));
        assertEquals("n/a", fresh.get("average_session"));
    }

    @Test
    void reviewSummariesCountOneEditionAndItsRatings() {
        Instant at = local(2026, 9, 24, 12, 0);
        List<UpdateReview> reviews = List.of(
                review("2026-09-27", 5, at), review("2026-09-27", 4, at.minusSeconds(86_400 * 3)),
                review("2026-09-27", 0, at), review("2026-08-01", 1, at.minusSeconds(86_400 * 30)));
        AnalyticsReport.Reviews summary = ReviewSummary.summarize(reviews, "2026-09-27",
                local(2026, 9, 24, 0, 0), local(2026, 9, 25, 0, 0));
        assertEquals(3, summary.count());
        assertEquals(2, summary.rated());
        assertEquals(4.5, summary.average(), 1e-9);
        assertEquals(List.of(0, 0, 0, 1, 1), summary.distribution());
        assertEquals(2, summary.inPeriod());
        assertEquals("2026-09-27", ReviewSummary.summarize(reviews, null, at, at).edition(),
                "without a configured edition the newest review's edition is used");
        assertEquals(null, ReviewSummary.summarize(List.of(), null, at, at));
        assertTrue(Double.isNaN(ReviewSummary.forEdition(List.of(), "x", at, at).average()));
    }

    static AnalyticsReport report(boolean economy) {
        return AnalyticsTestReports.report(economy);
    }

    private static UpdateReview review(String edition, int rating, Instant at) {
        return new UpdateReview("UR-" + UUID.randomUUID().toString().substring(0, 6), UUID.randomUUID(),
                "Player", edition, rating, "text", at, false, "");
    }
}
