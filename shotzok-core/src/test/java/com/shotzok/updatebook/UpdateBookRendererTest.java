package com.shotzok.updatebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.inventory.Book;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class UpdateBookRendererTest {
    private static final PlainTextComponentSerializer PLAIN =
            PlainTextComponentSerializer.plainText();
    private static final Map<String, String> PLACEHOLDERS =
            Map.of("player", "<red>Steve&c", "edition", "2026-09-27");

    @BeforeAll
    static void bootstrap() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void theShippedBookRendersEveryPageWithLiteralPlaceholders() throws Exception {
        UpdateBookSettings settings = UpdateBookSettings.decode(UpdateBookSettingsTest.shipped());

        Book book = UpdateBookRenderer.book(settings, PLACEHOLDERS);

        assertEquals("What's New", PLAIN.serialize(book.title()));
        assertEquals("ShotSurvival", PLAIN.serialize(book.author()));
        assertEquals(2, book.pages().size());
        String first = PLAIN.serialize(book.pages().getFirst());
        assertEquals("What's New\nEdition 2026-09-27\n\nWelcome back, <red>Steve&c!\n\n"
                + "Replace these pages with the notes for this update.", first);
    }

    @Test
    void eachLineKeepsItsOwnSyntaxAndMiniMessageClicksSurvive() {
        Component page = UpdateBookRenderer.page(List.of(
                "&1Blue",
                "<click:run_command:'/whatsnew'>Again</click>"), Map.of());

        assertEquals("Blue\nAgain", PLAIN.serialize(page));
        assertEquals(NamedTextColor.DARK_BLUE, findColor(page, "Blue"));
        assertNotNull(findClick(page));
    }

    @Test
    void chatFallbackUsesHeaderPagesSeparatorAndFooter() {
        UpdateBookSettings settings = settings("&6Header", " ", "&7Footer", List.of(),
                List.of(List.of("p1a", "p1b"), List.of("p2")));

        List<String> lines = plain(UpdateBookRenderer.chatLines(settings, PLACEHOLDERS));

        assertEquals(List.of("Header", "p1a", "p1b", " ", "p2", "Footer"), lines);
    }

    @Test
    void blankChromeIsSkippedButBlankContentLinesStay() {
        UpdateBookSettings settings = settings("", "", "", List.of(),
                List.of(List.of("a", "", "b"), List.of("c")));

        assertEquals(List.of("a", "", "b", "c"),
                plain(UpdateBookRenderer.chatLines(settings, PLACEHOLDERS)));
    }

    @Test
    void dedicatedBedrockLinesReplaceThePages() {
        UpdateBookSettings settings = settings("H", " ", "F",
                List.of("&aShort summary for %player%"),
                List.of(List.of("long page")));

        assertEquals(List.of("H", "Short summary for <red>Steve&c", "F"),
                plain(UpdateBookRenderer.chatLines(settings, PLACEHOLDERS)));
    }

    private static List<String> plain(List<Component> components) {
        return components.stream().map(PLAIN::serialize).toList();
    }

    private static NamedTextColor findColor(Component component, String text) {
        if (component instanceof net.kyori.adventure.text.TextComponent textComponent
                && textComponent.content().equals(text)
                && component.color() != null) {
            return NamedTextColor.nearestTo(component.color());
        }
        for (Component child : component.children()) {
            NamedTextColor found = findColor(child, text);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static ClickEvent findClick(Component component) {
        if (component.clickEvent() != null) {
            return component.clickEvent();
        }
        for (Component child : component.children()) {
            ClickEvent found = findClick(child);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static UpdateBookSettings settings(
            String header,
            String separator,
            String footer,
            List<String> bedrockLines,
            List<List<String>> pages
    ) {
        return new UpdateBookSettings(
                true,
                "2026-09-27",
                UpdateBookSettings.ShowMode.ONCE_PER_EDITION,
                false,
                40L,
                java.time.ZoneId.of("UTC"),
                null,
                null,
                UpdateBookSettings.BedrockFallback.CHAT,
                header,
                separator,
                footer,
                bedrockLines,
                Map.of(),
                null,
                "Title",
                "Author",
                pages);
    }
}
