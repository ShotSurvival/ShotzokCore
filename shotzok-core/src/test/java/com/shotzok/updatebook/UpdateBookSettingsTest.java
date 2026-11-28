package com.shotzok.updatebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.core.StrictYamlConfigLoader;
import com.shotzok.core.message.MessageDelivery;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class UpdateBookSettingsTest {
    @BeforeAll
    static void bootstrap() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void shippedTemplateDecodesDisabledWithTheDocumentedDefaults() throws Exception {
        UpdateBookSettings settings = UpdateBookSettings.decode(shipped());

        assertFalse(settings.enabled());
        assertEquals("2026-09-27", settings.edition());
        assertEquals(UpdateBookSettings.ShowMode.ONCE_PER_EDITION, settings.showMode());
        assertFalse(settings.showToFirstJoin());
        assertEquals(40L, settings.delayTicks());
        assertEquals(ZoneId.of("Europe/Brussels"), settings.zone());
        assertNull(settings.activeFrom());
        assertNull(settings.activeUntil());
        assertEquals(UpdateBookSettings.BedrockFallback.CHAT, settings.bedrockFallback());
        assertTrue(settings.bedrockLines().isEmpty());
        assertEquals("What's New", settings.title());
        assertEquals("ShotSurvival", settings.author());
        assertEquals(2, settings.pages().size());
        assertNotNull(settings.openSound());
        for (String key : UpdateBookSettings.MESSAGE_KEYS) {
            assertTrue(settings.messages().containsKey(key), key);
        }
        assertEquals(MessageDelivery.ACTION_BAR, settings.message("reopened").delivery());
        assertFalse(settings.message("reopened").sendsPacket());
    }

    @Test
    void enablingTheShippedTemplateIsValid() throws Exception {
        YamlConfiguration yaml = shipped();
        yaml.set("enabled", true);

        assertTrue(UpdateBookSettings.decode(yaml).enabled());
    }

    @Test
    void pagesMayBeOneStringOrAListOfLines() throws Exception {
        YamlConfiguration yaml = shipped();
        yaml.set("book.pages", List.of("&0Single page\n&0second line", List.of("a", "", "b")));

        UpdateBookSettings settings = UpdateBookSettings.decode(yaml);

        assertEquals(List.of("&0Single page\n&0second line"), settings.pages().get(0));
        assertEquals(List.of("a", "", "b"), settings.pages().get(1));
    }

    @Test
    void dateOnlyWindowIncludesTheWholeLastDayInTheConfiguredZone() throws Exception {
        YamlConfiguration yaml = shipped();
        yaml.set("schedule.active-from", "2026-09-27");
        yaml.set("schedule.active-until", "2026-09-28");

        UpdateBookSettings settings = UpdateBookSettings.decode(yaml);

        // Brussels is UTC+2 in September.
        assertEquals(Instant.parse("2026-09-26T22:00:00Z"), settings.activeFrom());
        assertEquals(Instant.parse("2026-09-28T22:00:00Z"), settings.activeUntil());
    }

    @Test
    void dateTimeWindowUsesTheExactLocalTimeOrAnExplicitOffset() throws Exception {
        YamlConfiguration yaml = shipped();
        yaml.set("schedule.timezone", "UTC");
        yaml.set("schedule.active-from", "2026-09-27T18:00");
        yaml.set("schedule.active-until", "2026-09-28T12:30:00+02:00");

        UpdateBookSettings settings = UpdateBookSettings.decode(yaml);

        assertEquals(Instant.parse("2026-09-27T18:00:00Z"), settings.activeFrom());
        assertEquals(Instant.parse("2026-09-28T10:30:00Z"), settings.activeUntil());
    }

    @Test
    void invalidScalarsAreRejectedWithAClearReason() {
        assertRejected(yaml -> yaml.set("enabled", "yes"), "enabled");
        assertRejected(yaml -> yaml.set("edition", ""), "edition");
        assertRejected(yaml -> yaml.set("edition", "has space"), "edition");
        assertRejected(yaml -> yaml.set("edition", "x".repeat(65)), "edition");
        assertRejected(yaml -> yaml.set("show-mode", "SOMETIMES"), "show-mode");
        assertRejected(yaml -> yaml.set("delay-ticks", -1), "delay-ticks");
        assertRejected(yaml -> yaml.set("delay-ticks", 1_201), "delay-ticks");
        assertRejected(yaml -> yaml.set("delay-ticks", 2.5D), "delay-ticks");
        assertRejected(yaml -> yaml.set("schedule.timezone", "Mars/Olympus"), "timezone");
        assertRejected(yaml -> yaml.set("schedule.active-from", "27/09/2026"), "active-from");
        assertRejected(yaml -> yaml.set("bedrock.fallback", "FORM"), "bedrock.fallback");
        assertRejected(yaml -> yaml.set("messages.usage.delivery", "TITLE"), "usage");
        assertRejected(yaml -> yaml.set("sounds.open.sound", "NOT_A_SOUND"), "sounds.open");
    }

    @Test
    void unquotedYamlDatesAreRejectedInsteadOfGuessed() throws Exception {
        String raw = shippedRaw()
                .replace("edition: \"2026-09-27\"", "edition: 2026-09-27");
        YamlConfiguration yaml = StrictYamlConfigLoader.parse("unquoted", raw).yaml();

        IOException failure = assertThrows(IOException.class,
                () -> UpdateBookSettings.decode(yaml));
        assertTrue(failure.getMessage().contains("quoted"), failure.getMessage());
    }

    @Test
    void windowMustStartBeforeItEnds() {
        assertRejected(yaml -> {
            yaml.set("schedule.active-from", "2026-09-28T00:00");
            yaml.set("schedule.active-until", "2026-09-28T00:00");
        }, "before");
    }

    @Test
    void bookLimitsAreEnforced() {
        assertRejected(yaml -> yaml.set("book.title", "T".repeat(33)), "book.title");
        assertRejected(yaml -> yaml.set("book.author", "A".repeat(65)), "book.author");
        assertRejected(yaml -> yaml.set("book.pages", pages(101)), "at most 100");
        assertRejected(yaml -> yaml.set("book.pages", List.of("x".repeat(1_025))), "visible");
        assertRejected(yaml -> yaml.set("book.pages",
                List.of("<black>" + "x".repeat(8_200) + "</black>")), "configured text");
        assertRejected(yaml -> yaml.set("book.pages", List.of(12)), "page 1");
        assertRejected(yaml -> yaml.set("book.pages", List.of(List.of("ok", 5))), "page 1");
        assertRejected(yaml -> yaml.set("book.pages", "not a list"), "book.pages");
        assertRejected(yaml -> yaml.set("book", null), "book");
        assertRejected(yaml -> yaml.set("bedrock.lines", pages(101)), "bedrock.lines");
    }

    @Test
    void exactlyOneHundredPagesAndTheLimitsThemselvesAreAccepted() throws Exception {
        YamlConfiguration yaml = shipped();
        yaml.set("book.pages", pages(100));
        yaml.set("book.title", "T".repeat(32));

        assertEquals(100, UpdateBookSettings.decode(yaml).pages().size());
    }

    @Test
    void formattingDoesNotCountTowardTheVisiblePageLimit() throws Exception {
        YamlConfiguration yaml = shipped();
        yaml.set("book.pages", List.of("&0" + "x".repeat(1_000) + "&1"));

        assertEquals(1, UpdateBookSettings.decode(yaml).pages().size());
    }

    @Test
    void anEnabledBookNeedsAPageButADisabledOneMayBeEmpty() throws Exception {
        assertRejected(yaml -> {
            yaml.set("enabled", true);
            yaml.set("book.pages", List.of());
        }, "empty");

        YamlConfiguration disabled = shipped();
        disabled.set("book.pages", null);
        assertFalse(UpdateBookSettings.decode(disabled).hasPages());
    }

    @Test
    void decodingNeverMutatesTheCandidate() throws Exception {
        YamlConfiguration yaml = shipped();
        String before = yaml.saveToString();

        UpdateBookSettings.decode(yaml);

        assertEquals(before, yaml.saveToString());
    }

    static YamlConfiguration shipped() throws IOException {
        return StrictYamlConfigLoader.parse("update-book.yml", shippedRaw()).yaml();
    }

    static String shippedRaw() throws IOException {
        try (InputStream input = UpdateBookSettingsTest.class.getClassLoader()
                .getResourceAsStream("update-book.yml")) {
            assertNotNull(input);
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static List<String> pages(int count) {
        List<String> pages = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            pages.add("&0Page " + index);
        }
        return pages;
    }

    private static void assertRejected(Consumer<YamlConfiguration> edit, String reason) {
        YamlConfiguration yaml;
        try {
            yaml = shipped();
        } catch (IOException exception) {
            throw new AssertionError(exception);
        }
        edit.accept(yaml);
        IOException failure = assertThrows(IOException.class,
                () -> UpdateBookSettings.decode(yaml));
        assertTrue(failure.getMessage().contains(reason),
                "expected '" + reason + "' in: " + failure.getMessage());
    }
}
