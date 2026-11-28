package com.shotzok.analytics;

import static org.junit.jupiter.api.Assertions.*;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AnalyticsAlertsTest {
    static final Instant NOW = Instant.parse("2026-09-25T12:00:00Z");

    @Test void thresholdCrossingSendsOnceRecoverySendsOnceAndRaisingAgainRespectsCooldown() {
        var raised = new AnalyticsAlerts.Signal("bounce", true, Map.of("current", "60"));
        var first = AnalyticsAlerts.notices(List.of(raised), Map.of(), NOW, 3600000);
        assertEquals(1, first.size()); assertEquals("analytics-alert:bounce:1", first.getFirst().deliveryKey());
        var sent = Map.of("bounce", new AnalyticsStore.AlertState(true, 1, NOW.toEpochMilli()));
        assertTrue(AnalyticsAlerts.notices(List.of(raised), sent, NOW.plusSeconds(86400), 3600000).isEmpty());
        var healthy = new AnalyticsAlerts.Signal("bounce", false, Map.of());
        var recovered = AnalyticsAlerts.notices(List.of(healthy), sent, NOW.plusSeconds(60), 3600000);
        assertEquals(2, recovered.getFirst().revision()); assertFalse(recovered.getFirst().active());
        var recoveredState = Map.of("bounce", new AnalyticsStore.AlertState(false, 2, NOW.plusSeconds(60).toEpochMilli()));
        assertTrue(AnalyticsAlerts.notices(List.of(raised), recoveredState, NOW.plusSeconds(120), 3600000).isEmpty());
        assertEquals(3, AnalyticsAlerts.notices(List.of(raised), recoveredState, NOW.plusSeconds(3660), 3600000).getFirst().revision());
        assertTrue(AnalyticsAlerts.notices(List.of(), sent, NOW, 0).isEmpty(), "unknown data does not resolve an incident");
    }

    @Test void lowSamplesMissingHistoryAndDroppedEventsSuppressSignals() throws Exception {
        var settings = AnalyticsSettingsTest.shipped();
        assertTrue(AnalyticsAlerts.evaluate(report(1, 1, 1, NOW.minusSeconds(900000), 0), settings).isEmpty());
        assertTrue(AnalyticsAlerts.evaluate(report(30, 20, 1440, NOW.minusSeconds(100), 0), settings).isEmpty());
        assertTrue(AnalyticsAlerts.evaluate(report(30, 20, 1440, NOW.minusSeconds(900000), 1), settings).isEmpty());
    }

    @Test void bounceUsesPercentagePointsAndPopulationNeedsComparableCoverage() throws Exception {
        var settings = AnalyticsSettingsTest.shipped();
        var signals = AnalyticsAlerts.evaluate(report(30, 20, 1440, NOW.minusSeconds(900000), 0), settings);
        var bounce = signals.stream().filter(x -> x.key().equals("bounce")).findFirst().orElseThrow();
        assertTrue(bounce.active()); assertEquals("33.3", bounce.values().get("points"));
        assertTrue(signals.stream().filter(x -> x.key().equals("online")).findFirst().orElseThrow().active());
        var lowCoverage = AnalyticsAlerts.evaluate(report(30, 20, 35, NOW.minusSeconds(900000), 0), settings);
        assertFalse(lowCoverage.stream().anyMatch(x -> x.key().equals("online")), "35 samples cannot represent a full day");
    }

    private static AnalyticsReport report(int sessions, int bounces, int samples, Instant since, long dropped) {
        var period = new AnalyticsPeriod(AnalyticsPeriod.Kind.TODAY, "alerts", NOW.minusSeconds(86400).atZone(ZoneOffset.UTC), NOW.atZone(ZoneOffset.UTC),
                NOW.minusSeconds(8 * 86400).atZone(ZoneOffset.UTC), NOW.minusSeconds(7 * 86400).atZone(ZoneOffset.UTC), true);
        var current = new AnalyticsReport.Sessions(sessions, 1000, 1000, List.of(), bounces, sessions, bounces);
        var previous = new AnalyticsReport.Sessions(sessions, 1000, 1000, List.of(), sessions / 3, sessions, sessions / 3);
        var facts = new AnalyticsInsights(since, since, dropped, new AnalyticsInsights.Population(samples, 0, 0, 0, 0, 0, 10, 0, 0, 0), List.of(), List.of(), List.of(), List.of(), null, null);
        return new AnalyticsReport(period, NOW, AnalyticsReport.Players.EMPTY, AnalyticsReport.Players.EMPTY,
                new AnalyticsReport.Online(10, NOW, 5, samples), new AnalyticsReport.Online(20, NOW, 20, samples),
                current, previous, List.of(), null, null, null, null, List.of(), List.of(), null, facts);
    }
}
