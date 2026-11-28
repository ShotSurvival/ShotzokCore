package com.shotzok.discord;

import com.shotzok.analytics.AnalyticsFormat;
import com.shotzok.analytics.AnalyticsReport;
import com.shotzok.analytics.AnalyticsSettings;
import com.shotzok.analytics.PlayerSummary;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.MessageEmbed;

/**
 * The staff analytics embed. Templates come from analytics.yml; every value
 * goes through {@link DiscordRenderer#render}, so player names and owner labels
 * are escaped exactly once and cannot mention anyone or inject Markdown.
 * Discord's limits are enforced here: 256 characters per title and field name,
 * 1024 per field value, 25 fields and 6000 characters in total.
 */
final class DiscordAnalyticsRenderer {
    static final int TOTAL_BUDGET = 5_800;
    private static final Pattern PLACEHOLDER = Pattern.compile("%([a-z_]+)%");

    private DiscordAnalyticsRenderer() {
    }

    static MessageEmbed page(AnalyticsReport report, AnalyticsSettings settings, String key, String kind) {
        var cfg = settings.dashboard();
        var page = cfg.pages().get(key);
        if (page == null) throw new IllegalArgumentException("invalid-action");
        var values = new java.util.HashMap<>(com.shotzok.analytics.AnalyticsDashboardFormat.values(report, settings));
        values.put("page", page.label());
        String title = DiscordRenderer.clip(DiscordRenderer.render(cfg.text("page-title"), values), 256);
        String footer = DiscordRenderer.clip(DiscordRenderer.render(cfg.text("page-footer"), values), 1000);
        var builder = new EmbedBuilder().setTitle(title.isBlank() ? settings.discord().fallbackTitle() : title)
                .setColor(settings.discord().colour(kind)).setTimestamp(report.generatedAt());
        if (!footer.isBlank()) builder.setFooter(footer);
        int budget = TOTAL_BUDGET - title.length() - footer.length();
        for (var field : page.fields()) {
            if (budget < 4) break;
            String name = DiscordRenderer.clip(DiscordRenderer.render(field.name(), values), Math.min(256, budget / 2));
            String value = DiscordRenderer.clip(DiscordRenderer.render(field.value(), values), Math.min(1024, budget - name.length()));
            if (!name.isBlank() && !value.isBlank()) { builder.addField(name, value, field.inline()); budget -= name.length() + value.length(); }
        }
        return builder.build();
    }

    static MessageEmbed alert(com.shotzok.analytics.AnalyticsAlerts.Notice notice, AnalyticsSettings settings) {
        var cfg = settings.dashboard();
        return new EmbedBuilder().setTitle(DiscordRenderer.clip(cfg.text(notice.active() ? "alert-title" : "recovery-title"), 256))
                .setColor(settings.discord().colour("command"))
                .setDescription(DiscordRenderer.clip(DiscordRenderer.render(cfg.text((notice.active() ? "alert-" : "recovery-") + notice.key()), notice.values()), 2000))
                .setFooter(DiscordRenderer.clip(cfg.text("alert-footer"), 1000)).setTimestamp(notice.evaluatedAt()).build();
    }

    /** @param kind daily, weekly or command: picks the title and colour */
    static MessageEmbed embed(AnalyticsReport report, AnalyticsSettings settings, String kind) {
        Map<String, String> values = com.shotzok.analytics.AnalyticsDashboardFormat.values(report, settings);
        AnalyticsSettings.DiscordTexts texts = settings.discord();
        String title = DiscordRenderer.clip(DiscordRenderer.render(texts.title(kind), values), 256);
        String description = DiscordRenderer.clip(DiscordRenderer.render(texts.description(), values), 2_000);
        String footer = DiscordRenderer.clip(DiscordRenderer.render(texts.footer(), values), 1_000);
        var builder = new EmbedBuilder()
                .setTitle(title.isBlank() ? texts.fallbackTitle() : title)
                .setColor(texts.colour(kind))
                .setTimestamp(report.generatedAt());
        if (!description.isBlank()) {
            builder.setDescription(description);
        }
        if (!footer.isBlank()) {
            builder.setFooter(footer);
        }
        int budget = TOTAL_BUDGET - title.length() - description.length() - footer.length();
        int fields = 0;
        var fieldsToRender = new java.util.ArrayList<>(texts.fields());
        if (report.insights() != null && (kind.equals("daily") || kind.equals("weekly"))) {
            fieldsToRender.addAll(settings.dashboard().reportFields());
        }
        for (AnalyticsSettings.Field field : fieldsToRender) {
            if (fields >= AnalyticsSettings.MAX_FIELDS || budget <= 0) {
                break;
            }
            if (onlyEmptyPlaceholders(field.name() + field.value(), values)) {
                continue;
            }
            String name = DiscordRenderer.clip(DiscordRenderer.render(field.name(), values),
                    Math.min(256, budget / 2));
            String value = DiscordRenderer.clip(DiscordRenderer.render(field.value(), values),
                    Math.min(1_024, Math.max(0, budget - name.length())));
            if (name.isBlank() || value.isBlank()) {
                continue;
            }
            builder.addField(name, value, field.inline());
            budget -= name.length() + value.length();
            fields++;
        }
        return builder.build();
    }

    /** One player's lookup; the name and every value are escaped. */
    static MessageEmbed playerEmbed(PlayerSummary summary, AnalyticsSettings settings) {
        Map<String, String> values = AnalyticsFormat.playerValues(summary, settings, settings.zone());
        AnalyticsSettings.PlayerTexts texts = settings.playerLookup();
        String title = DiscordRenderer.clip(DiscordRenderer.render(texts.discordTitle(), values), 256);
        String description = DiscordRenderer.clip(DiscordRenderer.render(texts.discordDescription(), values), 3_000);
        String footer = DiscordRenderer.clip(DiscordRenderer.render(texts.discordFooter(), values), 1_000);
        var builder = new EmbedBuilder().setTitle(title.isBlank() ? settings.discord().playerFallbackTitle() : title)
                .setColor(settings.discord().colour("command"));
        if (!description.isBlank()) builder.setDescription(description);
        if (!footer.isBlank()) builder.setFooter(footer);
        return builder.build();
    }

    /** True when the template uses placeholders and every one of them is empty. */
    static boolean onlyEmptyPlaceholders(String template, Map<String, String> values) {
        Matcher matcher = PLACEHOLDER.matcher(template);
        boolean any = false;
        while (matcher.find()) {
            any = true;
            if (!values.getOrDefault(matcher.group(1), "").isBlank()) {
                return false;
            }
        }
        return any;
    }
}
