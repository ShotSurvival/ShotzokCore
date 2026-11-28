package com.shotzok.updatebook;

import com.shotzok.core.text.ConfigText;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.inventory.Book;
import net.kyori.adventure.text.Component;

/**
 * Turns validated owner text into the book and into its chat fallback.
 *
 * <p>Each configured line is parsed on its own through {@link ConfigText}, so
 * one line may use ampersand codes and the next MiniMessage without the
 * syntaxes ever mixing inside one string. Placeholder values are inserted as
 * literal text after parsing.
 */
public final class UpdateBookRenderer {
    private UpdateBookRenderer() {
    }

    public static Book book(UpdateBookSettings settings, Map<String, String> placeholders) {
        List<Component> pages = new ArrayList<>(settings.pages().size());
        for (List<String> page : settings.pages()) {
            pages.add(page(page, placeholders));
        }
        return Book.book(
                ConfigText.parse(settings.title(), placeholders),
                ConfigText.parse(settings.author(), placeholders),
                pages);
    }

    static Component page(List<String> lines, Map<String, String> placeholders) {
        Component page = Component.empty();
        for (int index = 0; index < lines.size(); index++) {
            if (index > 0) {
                page = page.append(Component.newline());
            }
            page = page.append(ConfigText.parse(lines.get(index), placeholders));
        }
        return page;
    }

    /**
     * The chat messages that replace the book for Bedrock players: the optional
     * header, then either the dedicated {@code bedrock.lines} or every page line
     * with the separator between pages, then the optional footer. A blank
     * header, separator or footer is skipped; a blank content line stays a
     * visible empty line, as it does in the book.
     */
    public static List<Component> chatLines(
            UpdateBookSettings settings,
            Map<String, String> placeholders
    ) {
        List<Component> lines = new ArrayList<>();
        addIfPresent(lines, settings.bedrockHeader(), placeholders);
        if (!settings.bedrockLines().isEmpty()) {
            for (String line : settings.bedrockLines()) {
                lines.add(ConfigText.parse(line, placeholders));
            }
        } else {
            for (int index = 0; index < settings.pages().size(); index++) {
                if (index > 0) {
                    addIfPresent(lines, settings.bedrockPageSeparator(), placeholders);
                }
                for (String line : settings.pages().get(index)) {
                    lines.add(ConfigText.parse(line, placeholders));
                }
            }
        }
        addIfPresent(lines, settings.bedrockFooter(), placeholders);
        return lines;
    }

    private static void addIfPresent(
            List<Component> lines,
            String configured,
            Map<String, String> placeholders
    ) {
        if (!configured.isEmpty()) {
            lines.add(ConfigText.parse(configured, placeholders));
        }
    }
}
