package com.shotzok.analytics;

import static org.junit.jupiter.api.Assertions.*;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;

class AnalyticsDashboardSettingsTest {
    @Test void olderOwnerFilesGetFallbacksWithoutBeingRewritten() throws Exception {
        var yaml = AnalyticsSettingsTest.shippedYaml(); yaml.set("dashboard", null);
        String before = yaml.saveToString();
        var settings = AnalyticsSettings.decode(yaml);
        assertTrue(settings.dashboard().enabled()); assertEquals(7, settings.dashboard().pages().size());
        assertEquals(4, settings.dashboard().reportFields().size());
        assertEquals(before, yaml.saveToString());
    }

    @Test void ownerCanDisableOrReplaceScheduledReportFields() throws Exception {
        var yaml = AnalyticsSettingsTest.shippedYaml();
        yaml.set("dashboard.report-fields", List.of());
        assertTrue(AnalyticsSettings.decode(yaml).dashboard().reportFields().isEmpty());
        yaml.set("dashboard.report-fields", List.of(java.util.Map.of(
                "name", "My activity", "value", "%features%", "inline", true)));
        assertEquals("My activity", AnalyticsSettings.decode(yaml).dashboard().reportFields().getFirst().name());
        yaml.set("dashboard.report-fields", List.of(java.util.Map.of("name", "Missing value", "inline", true)));
        assertThrows(IOException.class, () -> AnalyticsSettings.decode(yaml));
    }

    @Test void ownerPageTextAndEmptyFieldsAreKept() throws Exception {
        var yaml = AnalyticsSettingsTest.shippedYaml();
        yaml.set("dashboard.pages.overview.label", "Overzicht");
        yaml.set("dashboard.pages.health.fields", List.of());
        yaml.set("dashboard.texts.empty", "");
        var settings = AnalyticsSettings.decode(yaml);
        assertEquals("Overzicht", settings.dashboard().pages().get("overview").label());
        assertTrue(settings.dashboard().pages().get("health").fields().isEmpty());
        assertEquals("", settings.dashboard().text("empty"));
    }

    @Test void badSlotsThresholdsMaterialsAndTypesAreRejected() throws Exception {
        for (var edit : List.of(
                java.util.Map.entry("dashboard.pages.players.slot", (Object) 0),
                java.util.Map.entry("dashboard.content-slots", (Object) List.of(19, 19)),
                java.util.Map.entry("dashboard.pages.players.material", (Object) "NOT_A_MATERIAL"),
                java.util.Map.entry("dashboard.alerts.minimum-sessions", (Object) 0),
                java.util.Map.entry("dashboard.alerts.enabled", (Object) "yes"),
                java.util.Map.entry("dashboard.exclude-staff", (Object) "false"),
                java.util.Map.entry("dashboard.staff-permission", (Object) "bad permission"))) {
            var yaml = AnalyticsSettingsTest.shippedYaml(); yaml.set(edit.getKey(), edit.getValue());
            assertThrows(IOException.class, () -> AnalyticsSettings.decode(yaml), edit.getKey());
        }
    }

    @Test void allDashboardTemplatesResolveWithoutLeakingPlaceholderNames() throws Exception {
        var settings = AnalyticsSettingsTest.shipped(); var values = AnalyticsDashboardFormat.values(AnalyticsTestReports.report(true), settings);
        for (var page : settings.dashboard().pages().values()) for (var field : page.fields()) {
            var matcher = java.util.regex.Pattern.compile("%([a-z_]+)%").matcher(field.name() + field.value());
            while (matcher.find()) assertTrue(values.containsKey(matcher.group(1)), matcher.group(1));
        }
        for (var field : settings.dashboard().reportFields()) {
            var matcher = java.util.regex.Pattern.compile("%([a-z_]+)%").matcher(field.name() + field.value());
            while (matcher.find()) assertTrue(values.containsKey(matcher.group(1)), matcher.group(1));
        }
        assertEquals("n/a", values.get("total_money"));
        assertEquals("n/a", values.get("mspt"));
    }
}
