package com.shotzok.analytics;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Deterministic signal evaluation. Missing data never means recovery or zero. */
public final class AnalyticsAlerts {
    private AnalyticsAlerts() { }
    public record Signal(String key, boolean active, Map<String, String> values) { }
    public record Notice(String key, boolean active, long revision, Instant evaluatedAt, Map<String, String> values) {
        public String deliveryKey() { return "analytics-alert:" + key + ":" + revision; }
    }

    static List<Signal> evaluate(AnalyticsReport r, AnalyticsSettings s) {
        var rules = s.dashboard().alerts();
        var facts = r.insights();
        if (facts == null || r.period().previousStart().toInstant().isBefore(facts.detailsSince()) || facts.droppedEvents() > 0)
            return List.of();
        var signals = new ArrayList<Signal>();
        var current = r.sessions(); var previous = r.previousSessions();
        if (current.newSessions() >= rules.minimumSessions() && previous.newSessions() >= rules.minimumSessions()) {
            double now = 100.0 * current.newBounces() / current.newSessions();
            double before = 100.0 * previous.newBounces() / previous.newSessions();
            signals.add(new Signal("bounce", now - before >= rules.bounceIncreasePoints(), Map.of(
                    "current", AnalyticsDashboardFormat.decimal(now), "previous", AnalyticsDashboardFormat.decimal(before),
                    "points", AnalyticsDashboardFormat.decimal(now - before), "samples", Integer.toString(current.newSessions()))));
        }
        double expected = Math.max(1, r.period().length().toMinutes());
        double previousExpected = Math.max(1, java.time.Duration.between(r.period().previousStart(), r.period().previousEnd()).toMinutes());
        if (r.online().samples() >= rules.minimumSamples() && r.previousOnline().samples() >= rules.minimumSamples()
                && r.online().samples() / expected >= 0.8 && r.previousOnline().samples() / previousExpected >= 0.8
                && r.previousOnline().average() > 0) {
            double drop = 100.0 * (r.previousOnline().average() - r.online().average()) / r.previousOnline().average();
            signals.add(new Signal("online", drop >= rules.onlineDropPercent(), Map.of("current", AnalyticsDashboardFormat.decimal(r.online().average()),
                    "previous", AnalyticsDashboardFormat.decimal(r.previousOnline().average()), "drop", AnalyticsDashboardFormat.decimal(drop),
                    "samples", Long.toString(r.online().samples()))));
        }
        // Network lag: the mean per-minute p95 ping. Minutes from before ping collection, or with
        // nobody online, are unknown and neither raise nor resolve the alert.
        var ping = facts.ping(); var previousPing = facts.previousPing();
        if (ping.measured() && previousPing.measured()
                && ping.sampled() >= rules.minimumSamples() && previousPing.sampled() >= rules.minimumSamples()) {
            double increase = ping.meanP95Ms() - previousPing.meanP95Ms();
            signals.add(new Signal("ping", ping.meanP95Ms() >= rules.pingP95Ms() && increase >= rules.pingIncreaseMs(), Map.of(
                    "current", AnalyticsDashboardFormat.decimal(ping.meanP95Ms()),
                    "previous", AnalyticsDashboardFormat.decimal(previousPing.meanP95Ms()),
                    "increase", AnalyticsDashboardFormat.decimal(increase), "samples", Long.toString(ping.sampled()))));
        }
        if (facts.money() != null && facts.previousMoney() != null && facts.previousMoney().createdCents() > 0) {
            long currentMoney = facts.money().createdCents(), previousMoney = facts.previousMoney().createdCents();
            double increase = 100.0 * (currentMoney - previousMoney) / previousMoney;
            signals.add(new Signal("money", currentMoney >= rules.minimumCreatedCents() && increase >= rules.moneyIncreasePercent(),
                    Map.of("current", AnalyticsDashboardFormat.money(currentMoney, s), "previous", AnalyticsDashboardFormat.money(previousMoney, s),
                            "increase", AnalyticsDashboardFormat.decimal(increase))));
        }
        return List.copyOf(signals);
    }

    static List<Notice> notices(List<Signal> signals, Map<String, AnalyticsStore.AlertState> sent,
                                Instant now, long cooldownMillis) {
        var notices = new ArrayList<Notice>();
        for (Signal signal : signals) {
            var previous = sent.get(signal.key());
            boolean active = previous != null && previous.active();
            if (active == signal.active()) continue;
            if (signal.active() && previous != null && now.toEpochMilli() - previous.sentMs() < cooldownMillis) continue;
            notices.add(new Notice(signal.key(), signal.active(), previous == null ? 1 : previous.revision() + 1, now, Map.copyOf(signal.values())));
        }
        return List.copyOf(notices);
    }
}
