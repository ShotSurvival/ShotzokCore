package com.shotzok.reports;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.shotzok.core.ShotzokCorePlugin;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Player-supplied report text cannot format the staff GUI or Discord. */
class ReportTextInjectionTest {
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();

    @Test
    void legacyCodesInPlayerTextStayLiteral() {
        Component rendered = LEGACY.deserialize("&f" + ReportText.legacyInert("&k&4URGENT §lnow"));

        String plain = PlainTextComponentSerializer.plainText().serialize(rendered);
        assertEquals("&​k&​4URGENT lnow", plain);
        assertFalse(hasDecoration(rendered, TextDecoration.OBFUSCATED));
        assertFalse(hasColor(rendered, NamedTextColor.DARK_RED));
    }

    @Test
    void staffGuiReplacementsAreInertButOwnerTextIsNot(@TempDir Path dir) throws Exception {
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        when(plugin.getDataFolder()).thenReturn(dir.toFile());
        ShotzokReportsPlugin reports = new ShotzokReportsPlugin(plugin);
        Field config = ShotzokReportsPlugin.class.getDeclaredField("config");
        config.setAccessible(true);
        config.set(reports, new YamlConfiguration());
        SubmissionRecord record = new SubmissionRecord("RPT-1", SubmissionType.REPORT, "chat", "&cChat",
                UUID.randomUUID(), "Reporter", UUID.randomUUID(), "Target", "&kspam", "https://a.test/&4",
                "world", 1, 2, 3, Instant.EPOCH);
        StoredSubmission entry = new StoredSubmission(record, "OPEN", "&4Staff", List.of());

        Map<String, String> values = reports.entryReplacements(entry);

        assertEquals("&​kspam", values.get("details"));
        assertEquals("https://a.test/&​4", values.get("evidence"));
        assertEquals("&​4Staff", values.get("assigned"));
        assertEquals("&cChat", values.get("category"));
    }

    @Test
    void webhookTextCannotRenderMarkdown() {
        String cleaned = WebhookPayload.clean("[safe](https://evil.test) **bold** _i_ ~~s~~ ||spoiler||\n# Heading\n> quote", 700);

        assertFalse(cleaned.contains("[safe](https://evil.test)"));
        assertTrue(cleaned.contains("\\[safe\\]\\(https://evil.test\\)"));
        assertTrue(cleaned.contains("\\*\\*bold\\*\\*"));
        assertTrue(cleaned.contains("\\_i\\_"));
        assertTrue(cleaned.contains("\\~\\~s\\~\\~"));
        assertTrue(cleaned.contains("\\|\\|spoiler\\|\\|"));
        assertTrue(cleaned.contains("\n\\# Heading"));
        assertTrue(cleaned.contains("\n\\> quote"));
    }

    @Test
    void hashesAndQuotesMidLineAreLeftAlone() {
        assertEquals("a # b > c - d", WebhookPayload.clean("a # b > c - d", 100));
    }

    @Test
    void truncationNeverLeavesADanglingEscape() {
        String cleaned = WebhookPayload.clean("abc*def", 4);
        assertEquals("abc\\*", cleaned);
    }

    @Test
    void evidenceUrlIsAnAutolinkThatCannotHideAMaskedLink() {
        assertEquals("<https://clips.test/a_b(1)>", WebhookPayload.link("https://clips.test/a_b(1)", 300));
        assertEquals("<https://x.test/%3Cy%3E>", WebhookPayload.link("https://x.test/<y>", 300));
        String mixed = WebhookPayload.link("https://x.test [safe](https://evil.test)", 300);
        assertTrue(mixed.contains("\\[safe\\]\\("));
    }

    private static boolean hasDecoration(Component component, TextDecoration decoration) {
        if (component.decoration(decoration) == TextDecoration.State.TRUE) return true;
        return component.children().stream().anyMatch(child -> hasDecoration(child, decoration));
    }

    private static boolean hasColor(Component component, NamedTextColor color) {
        if (color.equals(component.color())) return true;
        return component.children().stream().anyMatch(child -> hasColor(child, color));
    }
}
