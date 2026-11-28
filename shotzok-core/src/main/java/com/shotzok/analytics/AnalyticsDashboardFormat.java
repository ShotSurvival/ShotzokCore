package com.shotzok.analytics;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Plain, unescaped values shared by the chest menu, console and Discord. Renderers escape once. */
public final class AnalyticsDashboardFormat {
    private AnalyticsDashboardFormat() { }

    public static Map<String, String> values(AnalyticsReport report, AnalyticsSettings settings) {
        var v = new HashMap<>(AnalyticsFormat.values(report, settings));
        var cfg = settings.dashboard();
        String na = settings.format().unavailable();
        v.put("returning_players", Integer.toString(Math.max(0, report.players().unique() - report.players().newPlayers())));
        v.put("idle_seconds", Integer.toString(cfg.idleSeconds()));
        v.put("lag_threshold", decimal(cfg.lagMspt()));
        v.put("scope", cfg.text(cfg.excludeStaff() ? "scope-players" : "scope-all"));
        v.put("period_state", cfg.text(report.period().endsNow() ? "partial" : "complete"));
        for (String key : List.of("coverage", "details_since", "dropped", "bank_balance", "cash_backing", "cash_active",
                "cash_frozen", "cash_pending", "bounty_escrow", "total_money", "money_asof", "bank_accounts",
                "bank_median", "bank_top_share", "money_created", "money_destroyed", "money_flows", "market_prices",
                "durable_actions", "completed_actions", "opened_actions", "command_actions", "cohorts", "milestones",
                "markers", "active_minutes", "idle_minutes", "staff_minutes", "mspt", "lag_samples", "health_samples", "exits", "lag_exits",
                "ping_samples", "ping_mean", "ping_percentile", "ping_percentile_max", "ping_high_minutes", "ping_exits", "ping_exit_total",
                "ping_mean_previous", "ping_percentile_previous", "ping_percentile_change", "ping_high_minutes_previous")) v.put(key, na);
        v.put("ping_threshold", Integer.toString(cfg.highPingMs()));
        AnalyticsInsights facts = report.insights();
        if (facts != null) {
            ping(v, facts.ping(), facts.previousPing(), cfg, na);
            var p = facts.population();
            long length = Math.max(0, Duration.between(report.period().start(), report.period().end()).toMillis());
            v.put("coverage", length == 0 ? na : decimal(Math.min(100, p.samples() * 60_000.0 / length)));
            v.put("details_since", settings.format().dateTime().format(facts.detailsSince().atZone(settings.zone())));
            v.put("dropped", Long.toString(facts.droppedEvents()));
            v.put("health_samples", Long.toString(p.samples()));
            v.put("active_minutes", p.samples() == 0 ? na : Long.toString(p.active()));
            v.put("idle_minutes", p.samples() == 0 ? na : Long.toString(p.idle()));
            v.put("staff_minutes", p.samples() == 0 ? na : Long.toString(p.staff()));
            v.put("mspt", Double.isFinite(p.meanMspt()) ? decimal(p.meanMspt()) : na);
            v.put("lag_samples", p.samples() == 0 ? na : Long.toString(p.lagSamples()));
            v.put("exits", p.samples() == 0 ? na : Long.toString(p.exits()));
            v.put("lag_exits", p.samples() == 0 ? na : Long.toString(p.exitsNearLag()));
            var completed = new ArrayList<String>(); var opened = new ArrayList<String>(); var commands = new ArrayList<String>();
            for (var action : facts.actions()) {
                boolean command = action.key().endsWith("-command"), menu = action.key().endsWith("-opened");
                String label = command ? settings.features().label(action.key().substring(0, action.key().length() - 8)) : cfg.action(action.key());
                String line = AnalyticsFormat.fill(cfg.text("action-line"), Map.of("action", label, "count", Long.toString(action.count()),
                        "players", Integer.toString(action.players()), "repeat", Integer.toString(action.repeatPlayers())));
                (command ? commands : menu ? opened : completed).add(line);
            }
            v.put("completed_actions", lines(completed, cfg)); v.put("opened_actions", lines(opened, cfg)); v.put("command_actions", lines(commands, cfg));
            v.put("milestones", lines(facts.milestones().stream().map(m -> AnalyticsFormat.fill(cfg.text("milestone-line"), Map.of(
                    "action", cfg.action(m.key()), "reached", Integer.toString(m.reached()), "eligible", Integer.toString(m.eligible()),
                    "percent", rate(m.reached(), m.eligible(), na), "duration", m.medianMillis() < 0 ? na : AnalyticsFormat.duration(settings.format(), m.medianMillis())))).toList(), cfg));
            v.put("cohorts", lines(facts.cohorts().stream().map(c -> AnalyticsFormat.fill(cfg.text("cohort-line"), Map.of(
                    "week", c.week(), "players", Integer.toString(c.players()), "one", retention(c.dayOne(), cfg, na),
                    "seven", retention(c.daySeven(), cfg, na), "thirty", retention(c.dayThirty(), cfg, na)))).toList(), cfg));
            v.put("markers", lines(facts.markers().stream().map(m -> m.windowMillis() == 0 ? m.label() + ": " + cfg.text("collecting")
                    : AnalyticsFormat.fill(cfg.text("marker-line"), Map.of("label", m.label(),
                    "date", settings.format().dateTime().format(m.at().atZone(settings.zone())),
                    "before_players", Integer.toString(m.beforePlayers()), "after_players", Integer.toString(m.afterPlayers()),
                    "before_actions", Long.toString(m.beforeActions()), "after_actions", Long.toString(m.afterActions()),
                    "window", AnalyticsFormat.duration(settings.format(), m.windowMillis())))).toList(), cfg));
            var money = facts.money();
            if (money != null) {
                v.put("bank_balance", money(money.bankCents(), settings)); v.put("cash_backing", money(money.cashBackingCents(), settings));
                v.put("cash_active", money(money.activeCashCents(), settings)); v.put("cash_frozen", money(money.frozenCashCents(), settings));
                v.put("cash_pending", money(money.pendingCashCents(), settings)); v.put("bounty_escrow", money(money.bountyEscrowCents(), settings));
                v.put("total_money", money(money.totalCents(), settings));
                v.put("money_asof", settings.format().dateTime().format(money.capturedAt().atZone(settings.zone())));
                v.put("bank_accounts", Integer.toString(money.accounts())); v.put("bank_median", money.accounts() == 0 ? na : money(money.medianBankCents(), settings));
                v.put("bank_top_share", Double.isFinite(money.topTenPercentShare()) ? decimal(money.topTenPercentShare()) + "%" : na);
                v.put("money_created", money(money.createdCents(), settings)); v.put("money_destroyed", money(money.destroyedCents(), settings));
                v.put("money_flows", lines(money.flows().stream().map(f -> AnalyticsFormat.fill(cfg.text("flow-line"), Map.of(
                        "reason", cfg.reason(f.reason()), "created", money(f.createdCents(), settings), "destroyed", money(f.destroyedCents(), settings)))).toList(), cfg));
                v.put("durable_actions", lines(money.actions().stream().map(a -> AnalyticsFormat.fill(cfg.text("durable-line"), Map.of(
                        "action", cfg.action(a.key()), "count", Long.toString(a.completed()), "players", Integer.toString(a.players())))).toList(), cfg));
                v.put("market_prices", lines(money.market().stream().map(m -> AnalyticsFormat.fill(cfg.text("market-line"), Map.of(
                        "material", m.material(), "unit", money(Math.round(m.unitCents()), settings), "sales", Long.toString(m.sales()),
                        "quantity", Long.toString(m.quantity()), "delta", m.previousUnitCents() == null ? na : AnalyticsFormat.delta(settings.format(), m.unitCents(), m.previousUnitCents())))).toList(), cfg));
            }
        }
        v.put("coverage_note", AnalyticsFormat.fill(cfg.text("coverage"), v));
        v.put("highlights", highlights(report, settings, v));
        return Map.copyOf(v);
    }

    /** Unknown ping history (older samples, nobody online) stays n/a instead of reading as 0 ms. */
    private static void ping(Map<String, String> v, AnalyticsInsights.Ping now, AnalyticsInsights.Ping before,
                             AnalyticsDashboardSettings cfg, String na) {
        if (now.tracked() > 0) {
            v.put("ping_samples", Long.toString(now.sampled()));
            v.put("ping_high_minutes", Long.toString(now.highMinutes()));
            v.put("ping_exits", Long.toString(now.exitsNearPing()));
            v.put("ping_exit_total", Long.toString(now.exits()));
        }
        v.put("ping_mean", ms(now.meanMs(), cfg, na));
        v.put("ping_percentile", ms(now.meanP95Ms(), cfg, na));
        v.put("ping_percentile_max", ms(now.maxP95Ms(), cfg, na));
        v.put("ping_mean_previous", ms(before.meanMs(), cfg, na));
        v.put("ping_percentile_previous", ms(before.meanP95Ms(), cfg, na));
        if (before.tracked() > 0) v.put("ping_high_minutes_previous", Long.toString(before.highMinutes()));
        if (now.measured() && before.measured()) {
            double change = now.meanP95Ms() - before.meanP95Ms();
            v.put("ping_percentile_change", AnalyticsFormat.fill(cfg.text("ping-value"), Map.of("value", (change >= 0 ? "+" : "") + decimal(change))));
        }
    }
    private static String ms(double value, AnalyticsDashboardSettings cfg, String na) {
        return Double.isFinite(value) ? AnalyticsFormat.fill(cfg.text("ping-value"), Map.of("value", decimal(value))) : na;
    }

    public static String money(long cents, AnalyticsSettings settings) {
        return settings.format().currencySymbol() + String.format(Locale.ROOT, "%,.2f", BigDecimal.valueOf(cents, 2));
    }
    static String decimal(double n) { return String.format(Locale.ROOT, "%.1f", n); }
    private static String rate(long n, long d, String na) { return d == 0 ? na : decimal(n * 100.0 / d) + "%"; }
    private static String lines(List<String> lines, AnalyticsDashboardSettings cfg) { return lines.isEmpty() ? cfg.text("empty") : String.join("\n", lines); }
    private static String retention(AnalyticsReport.Retention r, AnalyticsDashboardSettings cfg, String na) {
        return AnalyticsFormat.fill(cfg.text("retention-value"), Map.of("returned", Integer.toString(r.returned()), "cohort", Integer.toString(r.cohort()), "percent", rate(r.returned(), r.cohort(), na)));
    }

    private record Change(double size, String text) { }
    private static String highlights(AnalyticsReport r, AnalyticsSettings s, Map<String, String> values) {
        var cfg = s.dashboard();
        if (r.insights() == null || r.period().previousStart().toInstant().isBefore(r.insights().collectingSince())) return cfg.text("collecting");
        var changes = new ArrayList<Change>();
        change(changes, cfg, "metric-players", r.players().unique(), r.previousPlayers().unique(), values.get("unique"),
                Integer.toString(r.previousPlayers().unique()), values.get("unique_delta"));
        change(changes, cfg, "metric-playtime", r.players().playtimeMillis(), r.previousPlayers().playtimeMillis(), values.get("playtime"),
                AnalyticsFormat.duration(s.format(), r.previousPlayers().playtimeMillis()), values.get("playtime_delta"));
        if (r.economy() != null && r.previousEconomy() != null) change(changes, cfg, "metric-sales", r.economy().sellCents(), r.previousEconomy().sellCents(),
                money(r.economy().sellCents(), s), money(r.previousEconomy().sellCents(), s), values.get("sell_delta"));
        return changes.isEmpty() ? cfg.text("collecting") : changes.stream().sorted(Comparator.comparingDouble(Change::size).reversed())
                .limit(3).map(Change::text).collect(java.util.stream.Collectors.joining("\n"));
    }
    private static void change(List<Change> out, AnalyticsDashboardSettings cfg, String metric, double current, double previous,
                               String currentText, String previousText, String delta) {
        if (previous <= 0) return;
        out.add(new Change(Math.abs(current - previous) / previous, AnalyticsFormat.fill(cfg.text("metric-change"), Map.of(
                "metric", cfg.text(metric), "current", currentText, "previous", previousText, "delta", delta))));
    }
}
