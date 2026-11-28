package com.shotzok.analytics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.core.StrictYamlConfigLoader;
import java.io.IOException;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class AnalyticsSettingsTest {
    static YamlConfiguration shippedYaml() throws Exception {
        com.shotzok.economy.sell.PaperRegistryTestBootstrap.install();
        return StrictYamlConfigLoader.load(Path.of("src/main/resources/analytics.yml")).yaml();
    }

    static AnalyticsSettings shipped() throws Exception {
        return AnalyticsSettings.decode(shippedYaml());
    }

    @Test
    void shippedDefaultsMatchTheAgreedBehaviour() throws Exception {
        AnalyticsSettings settings = shipped();
        assertTrue(settings.enabled());
        assertEquals(ZoneId.of("Europe/Brussels"), settings.zone());
        assertTrue(settings.excludeVanishedFromOnline());
        assertEquals(90, settings.sessionsRetentionDays());
        assertEquals(365, settings.aggregatesRetentionDays());
        assertEquals(new AnalyticsSettings.Schedule(true, null, LocalTime.of(9, 0)), settings.daily());
        assertEquals(new AnalyticsSettings.Schedule(true, DayOfWeek.MONDAY, LocalTime.of(9, 0)), settings.weekly());
        assertEquals(Duration.ofHours(12), settings.catchUp());
        assertEquals(8, settings.topFeatures());
        assertEquals(5, settings.topSellers());
        assertEquals(8, settings.format().sparkline().size());
        assertEquals("Last 7 days", settings.period("7d"));
        assertEquals(List.of("players", "sessions", "online-chart", "economy", "top-sellers", "features", "reviews"),
                settings.discord().fields().stream().map(AnalyticsSettings.Field::key).toList());
        assertEquals(0x5865F2, settings.discord().colour("daily"));
        assertEquals(Duration.ofSeconds(120), settings.sessions().bounce());
        assertEquals(List.of(Duration.ofMinutes(1), Duration.ofMinutes(5), Duration.ofMinutes(15), Duration.ofMinutes(60),
                Duration.ofMinutes(180)), settings.sessions().edges());
        assertTrue(settings.featureUsageEnabled());
        for (String command : List.of("sell", "ah", "auction", "keyshop", "bank", "pay", "tpa", "tpahere",
                "home", "homes", "spawn", "rtp", "event", "challenges", "whatsnew", "bounty", "worth")) {
            assertTrue(settings.features().featureFor("/" + command).isPresent(), command);
        }
        for (String key : AnalyticsSettings.MESSAGE_KEYS) {
            assertTrue(settings.messages().containsKey(key), key);
        }
    }

    @Test
    void invalidValuesRejectTheWholeCandidate() throws Exception {
        rejects(yaml -> yaml.set("timezone", "Mars/Olympus"));
        rejects(yaml -> yaml.set("reports.daily.time", "9:00"));
        rejects(yaml -> yaml.set("reports.daily.time", "25:00"));
        rejects(yaml -> yaml.set("reports.weekly.day", "FUNDAY"));
        rejects(yaml -> yaml.set("reports.catch-up-hours", 49));
        rejects(yaml -> yaml.set("retention.sessions-days", 7));
        rejects(yaml -> yaml.set("discord.colours.daily", "blue"));
        rejects(yaml -> yaml.set("discord.command.description", ""));
        rejects(yaml -> yaml.set("format.sparkline", "x"));
        rejects(yaml -> yaml.set("format.date", "not a {pattern"));
        rejects(yaml -> yaml.set("feature-usage.features.homes.commands", List.of("sell")));
        rejects(yaml -> yaml.set("feature-usage.features.homes.commands", List.of("Home Sweet")));
        rejects(yaml -> yaml.set("feature-usage.features.Bad Name.commands", List.of("x")));
        rejects(yaml -> yaml.set("messages.usage.delivery", "SHOUT"));
        rejects(yaml -> yaml.set("enabled", "yes"));
        rejects(yaml -> yaml.set("sessions.bucket-edges-minutes", List.of(5, 1)));
        rejects(yaml -> yaml.set("sessions.bucket-edges-minutes", List.of()));
        rejects(yaml -> yaml.set("sessions.bounce-seconds", 0));
        rejects(yaml -> yaml.set("player-lookup.chat-lines", "one line"));
        // Aggregates (player rows) must outlive the sessions that reference them.
        rejects(yaml -> {
            yaml.set("retention.sessions-days", 400);
            yaml.set("retention.aggregates-days", 365);
        });
        rejects(yaml -> yaml.set("discord.titles.fallback", " "));
    }

    @Test
    void aDeletedOwnerFeatureListMeansNothingIsCounted() throws Exception {
        YamlConfiguration yaml = shippedYaml();
        yaml.set("feature-usage.features", null);
        AnalyticsSettings settings = AnalyticsSettings.decode(yaml);
        assertEquals(Optional.empty(), settings.features().featureFor("/sell"));
    }

    @Test
    void equalRetentionAndOptionalFallbackTitlesAreAccepted() throws Exception {
        AnalyticsSettings defaults = shipped();
        assertEquals("Analytics", defaults.discord().fallbackTitle());
        assertEquals("Player analytics", defaults.discord().playerFallbackTitle());

        YamlConfiguration yaml = shippedYaml();
        yaml.set("retention.sessions-days", 200);
        yaml.set("retention.aggregates-days", 200);
        yaml.set("discord.titles.fallback", "Statistieken");
        yaml.set("discord.titles.player-fallback", "Speler");
        AnalyticsSettings owner = AnalyticsSettings.decode(yaml);
        assertEquals(200, owner.aggregatesRetentionDays());
        assertEquals("Statistieken", owner.discord().fallbackTitle());
        assertEquals("Speler", owner.discord().playerFallbackTitle());
    }

    private static void rejects(Consumer<YamlConfiguration> change) throws Exception {
        YamlConfiguration yaml = shippedYaml();
        change.accept(yaml);
        assertThrows(IOException.class, () -> AnalyticsSettings.decode(yaml));
        assertFalse(yaml.getKeys(false).isEmpty());
    }
}
