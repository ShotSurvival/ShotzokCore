package com.shotzok.discord;

import static org.junit.jupiter.api.Assertions.*;

import com.shotzok.analytics.AnalyticsAlerts;
import com.shotzok.analytics.AnalyticsSettings;
import com.shotzok.analytics.AnalyticsTestReports;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import net.dv8tion.jda.api.entities.MessageEmbed;
import org.junit.jupiter.api.Test;

/** Ping figures on the private /analytics health page and in the ping alert. */
class DiscordAnalyticsPingTest {
    @Test void theHealthPageShowsPingNextToMsptAndUnknownAsNotAvailable() throws Exception {
        AnalyticsSettings settings = AnalyticsTestReports.shippedSettings();
        MessageEmbed embed = DiscordAnalyticsRenderer.page(AnalyticsTestReports.reportWithPing(320, 120), settings, "health", "command");
        List<String> names = embed.getFields().stream().map(MessageEmbed.Field::getName).toList();
        assertEquals("Performance", names.get(0));
        assertEquals("Network latency (ping)", names.get(1), names.toString());
        String ping = embed.getFields().get(1).getValue();
        // Values are Markdown-escaped once, so the sign of the change arrives as "\+".
        assertTrue(ping.contains("typical p95: 320.0 ms (previous 120.0 ms, change \\+200.0 ms)"), ping);
        assertTrue(ping.contains("at or above 250 ms"), ping);
        assertTrue(embed.isSendable());

        String unknown = DiscordAnalyticsRenderer.page(AnalyticsTestReports.reportWithPing(Double.NaN, Double.NaN), settings, "health", "command")
                .getFields().get(1).getValue();
        assertTrue(unknown.contains("Mean ping: n/a") && unknown.contains("previous n/a"), unknown);
        assertFalse(unknown.contains("0.0 ms"), "unknown ping never renders as a measured zero: " + unknown);
    }

    @Test void thePingAlertAndRecoveryUseTheirCodeDefaultTexts() throws Exception {
        AnalyticsSettings settings = AnalyticsTestReports.shippedSettings();
        var raised = new AnalyticsAlerts.Notice("ping", true, 1, Instant.parse("2026-09-25T12:00:00Z"),
                Map.of("current", "320.0", "previous", "120.0", "increase", "200.0", "samples", "1440"));
        String text = DiscordAnalyticsRenderer.alert(raised, settings).getDescription();
        assertTrue(text.startsWith("Ping p95: 320.0 ms vs 120.0 ms (+200.0 ms, 1440 sampled minutes)"), text);
        var recovered = new AnalyticsAlerts.Notice("ping", false, 2, Instant.parse("2026-09-25T12:15:00Z"), Map.of());
        assertEquals("Ping p95 is back below the alert threshold.", DiscordAnalyticsRenderer.alert(recovered, settings).getDescription());
    }

    @Test void oversizedPingTextsOnAFullHealthPageStayInsideDiscordLimits() throws Exception {
        var yaml = AnalyticsTestReports.shippedYaml();
        var fields = new java.util.ArrayList<Map<String, String>>();
        for (int i = 0; i < 7; i++) fields.add(Map.of("name", "N".repeat(240) + " %mspt%", "value", "V".repeat(1000) + " %lag_samples%"));
        yaml.set("dashboard.pages.health.fields", fields);
        yaml.set("dashboard.texts.ping-field-name", "P".repeat(230) + " %ping_percentile%");
        yaml.set("dashboard.texts.ping-field-value", "%ping_percentile% ".repeat(56));
        AnalyticsSettings settings = AnalyticsSettings.decode(yaml);
        assertEquals(8, settings.dashboard().pages().get("health").fields().size(), "ping takes the last free content slot");
        MessageEmbed embed = DiscordAnalyticsRenderer.page(AnalyticsTestReports.reportWithPing(320, 120), settings, "health", "command");
        assertTrue(embed.getLength() <= 6000, "total " + embed.getLength());
        assertTrue(embed.getFields().size() <= 25);
        embed.getFields().forEach(field -> {
            assertTrue(field.getName().length() <= 256, field.getName());
            assertTrue(field.getValue().length() <= 1024);
        });
        assertTrue(embed.isSendable());
    }
}
