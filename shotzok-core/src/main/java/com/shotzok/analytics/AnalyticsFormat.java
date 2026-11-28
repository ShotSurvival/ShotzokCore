package com.shotzok.analytics;

import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.sell.SellValueFormatter;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Turns an {@link AnalyticsReport} into plain placeholder values, shared by the
 * in-game summary and the Discord embed. Values are plain text: each renderer
 * escapes them exactly once for its own medium.
 */
public final class AnalyticsFormat {
    private AnalyticsFormat() {
    }

    public static Map<String, String> values(AnalyticsReport report, AnalyticsSettings settings) {
        AnalyticsSettings.Format format = settings.format();
        AnalyticsPeriod period = report.period();
        ZoneId zone = period.zone();
        Map<String, String> values = new HashMap<>();

        values.put("period", fill(settings.period(period.kind().id()), Map.of(
                "start", format.date().format(period.firstDay()),
                "last", format.date().format(period.lastDay()))));
        values.put("start", format.dateTime().format(period.start()));
        values.put("end", format.dateTime().format(period.end()));
        values.put("previous_start", format.dateTime().format(period.previousStart()));
        values.put("previous_end", format.dateTime().format(period.previousEnd()));
        values.put("timezone", zone.getId());

        AnalyticsReport.Players players = report.players();
        AnalyticsReport.Players before = report.previousPlayers();
        count(values, format, "unique", players.unique(), before.unique());
        count(values, format, "new", players.newPlayers(), before.newPlayers());
        count(values, format, "sessions", players.sessions(), before.sessions());
        values.put("playtime", duration(format, players.playtimeMillis()));
        values.put("playtime_delta", delta(format, players.playtimeMillis(), before.playtimeMillis()));
        values.put("average_playtime", duration(format, players.averagePlaytimeMillis()));
        values.put("average_playtime_delta",
                delta(format, players.averagePlaytimeMillis(), before.averagePlaytimeMillis()));
        retention(values, format, "day_one", players.dayOne());
        retention(values, format, "day_seven", players.daySeven());

        AnalyticsReport.Online online = report.online();
        AnalyticsReport.Online previousOnline = report.previousOnline();
        values.put("peak", online.samples() == 0 ? format.unavailable() : number(online.peak()));
        values.put("peak_delta", online.samples() == 0 || previousOnline.samples() == 0
                ? "" : delta(format, online.peak(), previousOnline.peak()));
        DateTimeFormatter peakFormat = period.hourlyChart() ? format.time() : format.dateTime();
        values.put("peak_time", online.peakHour() == null
                ? format.unavailable() : peakFormat.format(online.peakHour().atZone(zone)));
        values.put("average_online", Double.isNaN(online.average())
                ? format.unavailable() : String.format(Locale.ROOT, "%.1f", online.average()));
        values.put("average_online_delta", Double.isNaN(online.average()) || Double.isNaN(previousOnline.average())
                ? "" : delta(format, online.average(), previousOnline.average()));

        sessions(values, report, settings);
        chart(values, format, report.chart(), zone);
        economy(values, report, settings);
        features(values, report, settings);
        reviews(values, report, settings);
        return values;
    }

    /** Replaces {@code %name%} with plain values; unknown placeholders become empty. */
    public static String fill(String template, Map<String, String> values) {
        var matcher = java.util.regex.Pattern.compile("%([a-z_]+)%").matcher(template);
        var out = new StringBuilder();
        while (matcher.find()) {
            matcher.appendReplacement(out, java.util.regex.Matcher.quoteReplacement(
                    values.getOrDefault(matcher.group(1), "")));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    /** ▲/▼ with the whole percentage change, or the configured new/none/flat text. */
    public static String delta(AnalyticsSettings.Format format, double current, double previous) {
        if (previous == 0.0) {
            return current == 0.0 ? format.deltaNone() : current > 0.0 ? format.deltaNew() : format.deltaNone();
        }
        long percent = Math.round(Math.abs(current - previous) / Math.abs(previous) * 100.0);
        if (percent == 0L) {
            return format.deltaFlat();
        }
        String template = current > previous ? format.deltaUp() : format.deltaDown();
        return template.replace("%percent%", String.format(Locale.ROOT, "%,d", percent));
    }

    /** One character per hour; the busiest hour gets the highest block. */
    public static String sparkline(AnalyticsSettings.Format format, List<AnalyticsReport.HourPoint> points) {
        double max = points.stream().filter(point -> point.average() != null)
                .mapToDouble(AnalyticsReport.HourPoint::average).max().orElse(0.0);
        List<String> levels = format.sparkline();
        StringBuilder line = new StringBuilder();
        for (AnalyticsReport.HourPoint point : points) {
            if (point.average() == null) {
                line.append(format.sparklineNoData());
                continue;
            }
            int index = max <= 0.0 ? 0
                    : (int) Math.round(point.average() / max * (levels.size() - 1));
            line.append(levels.get(Math.max(0, Math.min(levels.size() - 1, index))));
        }
        return line.toString();
    }

    public static String money(AnalyticsSettings.Format format, long cents) {
        String amount = SellValueFormatter.compact(MoneyAmount.ofCents(Math.min(
                MoneyAmount.HARD_MAX_CENTS, Math.abs(cents == Long.MIN_VALUE ? Long.MAX_VALUE : cents))),
                format.currencySymbol());
        return cents < 0 ? "-" + amount : amount;
    }

    public static String duration(AnalyticsSettings.Format format, long millis) {
        long minutes = Math.max(0L, millis) / 60_000L;
        return format.duration()
                .replace("%hours%", String.format(Locale.ROOT, "%,d", minutes / 60L))
                .replace("%minutes%", Long.toString(minutes % 60L));
    }

    static String number(long value) {
        return String.format(Locale.ROOT, "%,d", value);
    }

    private static void count(Map<String, String> values, AnalyticsSettings.Format format,
                              String key, long current, long previous) {
        values.put(key, number(current));
        values.put(key + "_delta", delta(format, current, previous));
    }

    private static void retention(Map<String, String> values, AnalyticsSettings.Format format,
                                  String key, AnalyticsReport.Retention retention) {
        values.put(key, retention.cohort() == 0 ? format.unavailable()
                : Math.round(retention.returned() * 100.0 / retention.cohort()) + "%");
        values.put(key + "_returned", number(retention.returned()));
        values.put(key + "_cohort", number(retention.cohort()));
    }

    private static void chart(Map<String, String> values, AnalyticsSettings.Format format,
                              List<AnalyticsReport.HourPoint> chart, ZoneId zone) {
        if (chart.isEmpty()) {
            values.put("sparkline", "");
            values.put("chart_start", "");
            values.put("chart_end", "");
            return;
        }
        values.put("sparkline", sparkline(format, chart));
        values.put("chart_start", format.time().format(chart.getFirst().hourStart().atZone(zone)));
        values.put("chart_end", format.time().format(chart.getLast().hourStart().atZone(zone)));
    }

    private static void economy(Map<String, String> values, AnalyticsReport report,
                                AnalyticsSettings settings) {
        AnalyticsSettings.Format format = settings.format();
        values.put("supply", report.supplyNow() == null ? format.unavailable() : money(format, report.supplyNow()));
        values.put("supply_change", report.supplyChange() == null ? format.unavailable()
                : (report.supplyChange() > 0 ? "+" : "") + money(format, report.supplyChange()));
        AnalyticsReport.Economy economy = report.economy();
        AnalyticsReport.Economy previous = report.previousEconomy();
        amount(values, format, "sell", economy == null ? null : economy.sellCents(),
                previous == null ? null : previous.sellCents());
        amount(values, format, "auction_volume", economy == null ? null : economy.auctionCents(),
                previous == null ? null : previous.auctionCents());
        amount(values, format, "bank_tax", economy == null ? null : economy.bankTaxCents(),
                previous == null ? null : previous.bankTaxCents());
        amount(values, format, "pay_tax", economy == null ? null : economy.payTaxCents(),
                previous == null ? null : previous.payTaxCents());
        amount(values, format, "transfers", economy == null ? null : economy.transferCents(),
                previous == null ? null : previous.transferCents());
        values.put("auction_sales", economy == null ? format.unavailable() : number(economy.auctionSales()));
        values.put("auction_sales_delta", economy == null || previous == null
                ? "" : delta(format, economy.auctionSales(), previous.auctionSales()));
        values.put("transfer_count", economy == null ? format.unavailable() : number(economy.transferCount()));

        if (economy == null) {
            values.put("top_sellers", format.unavailable());
            return;
        }
        List<String> lines = new ArrayList<>();
        for (int index = 0; index < report.topSellers().size(); index++) {
            AnalyticsReport.Seller seller = report.topSellers().get(index);
            lines.add(fill(settings.discord().topSellerLine(), Map.of(
                    "position", Integer.toString(index + 1),
                    "player", seller.name(),
                    "amount", money(format, seller.cents()))));
        }
        values.put("top_sellers", lines.isEmpty() ? settings.discord().emptyList() : String.join("\n", lines));
    }

    private static void amount(Map<String, String> values, AnalyticsSettings.Format format,
                               String key, Long current, Long previous) {
        values.put(key, current == null ? format.unavailable() : money(format, current));
        values.put(key + "_delta", current == null || previous == null ? "" : delta(format, current, previous));
    }

    private static void features(Map<String, String> values, AnalyticsReport report,
                                 AnalyticsSettings settings) {
        List<String> lines = new ArrayList<>();
        List<String> inline = new ArrayList<>();
        for (AnalyticsReport.FeatureUse use : report.features()) {
            Map<String, String> entry = Map.of(
                    "feature", settings.features().label(use.feature()),
                    "uses", number(use.uses()),
                    "delta", delta(settings.format(), use.uses(), use.previousUses()));
            lines.add(fill(settings.discord().featureLine(), entry).strip());
            inline.add(fill(settings.chat().featureEntry(), entry).strip());
        }
        values.put("features", lines.isEmpty() ? settings.discord().emptyList() : String.join("\n", lines));
        values.put("features_inline", inline.isEmpty() ? settings.discord().emptyList() : String.join(", ", inline));
    }

    private static void reviews(Map<String, String> values, AnalyticsReport report,
                                AnalyticsSettings settings) {
        AnalyticsReport.Reviews reviews = report.reviews();
        if (reviews == null) {
            for (String key : List.of("review_edition", "review_count", "review_rated",
                    "review_average", "review_new", "review_distribution")) {
                values.put(key, "");
            }
            return;
        }
        values.put("review_edition", reviews.edition());
        values.put("review_count", number(reviews.count()));
        values.put("review_rated", number(reviews.rated()));
        values.put("review_average", Double.isNaN(reviews.average())
                ? settings.format().unavailable() : String.format(Locale.ROOT, "%.1f", reviews.average()));
        values.put("review_new", number(reviews.inPeriod()));
        List<String> entries = new ArrayList<>();
        for (int stars = reviews.distribution().size(); stars >= 1; stars--) {
            entries.add(fill(settings.discord().reviewDistributionEntry(), Map.of(
                    "stars", Integer.toString(stars),
                    "count", number(reviews.distribution().get(stars - 1)))));
        }
        values.put("review_distribution", String.join(" · ", entries));
    }

    /** Session lengths: the long format from an hour, the short one below it. */
    public static String sessionLength(AnalyticsSettings.Format format, long millis) {
        long seconds = Math.max(0L, millis) / 1_000L;
        if (seconds >= 3_600L) {
            return duration(format, millis);
        }
        return format.shortDuration()
                .replace("%minutes%", Long.toString(seconds / 60L))
                .replace("%seconds%", Long.toString(seconds % 60L));
    }

    /** Names for the configured buckets: {@code <1m, 1m-5m, ..., >3h}. */
    public static List<String> bucketLabels(AnalyticsSettings.Format format, List<java.time.Duration> edges) {
        List<String> labels = new ArrayList<>(edges.size() + 1);
        for (int index = 0; index <= edges.size(); index++) {
            if (index == 0) {
                labels.add(format.bucketFirst().replace("%to%", edge(format, edges.getFirst())));
            } else if (index == edges.size()) {
                labels.add(format.bucketLast().replace("%from%", edge(format, edges.getLast())));
            } else {
                labels.add(format.bucketMiddle().replace("%from%", edge(format, edges.get(index - 1)))
                        .replace("%to%", edge(format, edges.get(index))));
            }
        }
        return labels;
    }

    private static String edge(AnalyticsSettings.Format format, java.time.Duration edge) {
        long minutes = edge.toMinutes();
        return minutes >= 60L && minutes % 60L == 0L
                ? format.edgeHours().replace("%hours%", Long.toString(minutes / 60L))
                : format.edgeMinutes().replace("%minutes%", Long.toString(minutes));
    }

    private static String rate(AnalyticsSettings.Format format, int part, int whole) {
        return whole == 0 ? format.unavailable() : Math.round(part * 100.0 / whole) + "%";
    }

    private static void sessions(Map<String, String> values, AnalyticsReport report, AnalyticsSettings settings) {
        AnalyticsSettings.Format format = settings.format();
        AnalyticsReport.Sessions sessions = report.sessions();
        AnalyticsReport.Sessions previous = report.previousSessions();
        boolean any = sessions.count() > 0;
        boolean before = previous.count() > 0;
        values.put("session_count", number(sessions.count()));
        values.put("session_average", any ? sessionLength(format, sessions.averageMillis()) : format.unavailable());
        values.put("session_average_delta", any && before
                ? delta(format, sessions.averageMillis(), previous.averageMillis()) : "");
        values.put("session_median", any ? sessionLength(format, sessions.medianMillis()) : format.unavailable());
        values.put("session_median_delta", any && before
                ? delta(format, sessions.medianMillis(), previous.medianMillis()) : "");
        values.put("bounces", number(sessions.bounces()));
        values.put("bounce_rate", rate(format, sessions.bounces(), sessions.count()));
        values.put("bounce_seconds", Long.toString(settings.sessions().bounce().toSeconds()));
        values.put("new_sessions", number(sessions.newSessions()));
        values.put("new_bounces", number(sessions.newBounces()));
        values.put("new_bounce_rate", rate(format, sessions.newBounces(), sessions.newSessions()));
        List<String> labels = bucketLabels(format, settings.sessions().edges());
        List<String> entries = new ArrayList<>();
        for (int index = 0; index < labels.size() && index < sessions.buckets().size(); index++) {
            entries.add(fill(settings.discord().sessionBucketEntry(), Map.of(
                    "bucket", labels.get(index), "count", number(sessions.buckets().get(index)))));
        }
        values.put("session_buckets", String.join(" · ", entries));
    }

    /** Placeholder values of one player lookup. */
    public static Map<String, String> playerValues(PlayerSummary summary, AnalyticsSettings settings, ZoneId zone) {
        AnalyticsSettings.Format format = settings.format();
        AnalyticsSettings.PlayerTexts texts = settings.playerLookup();
        Map<String, String> values = new HashMap<>();
        values.put("player", summary.name());
        values.put("first_seen", format.dateTime().format(summary.firstSeen().atZone(zone)));
        values.put("last_seen", summary.onlineNow() ? texts.onlineNow()
                : summary.lastSeen() == null ? texts.never() : format.dateTime().format(summary.lastSeen().atZone(zone)));
        values.put("sessions", number(summary.sessions()));
        values.put("recent_sessions", number(summary.recentSessions()));
        values.put("playtime", duration(format, summary.playtimeMillis()));
        values.put("average_session", summary.averageMillis() < 0L ? format.unavailable()
                : sessionLength(format, summary.averageMillis()));
        values.put("longest_session", summary.averageMillis() < 0L ? format.unavailable()
                : sessionLength(format, summary.longestMillis()));
        values.put("retention_days", Integer.toString(settings.sessionsRetentionDays()));
        return values;
    }
}
