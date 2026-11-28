package com.shotzok.core.text;

import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Owner-configured placeholder values must render their colors, while values
 * that can contain player-supplied text must stay literal. Keyshop showed the
 * first half of this as raw "&cNo longer available" text in game.
 */
class ConfiguredLoreComponentPlaceholderTest {
    private static final PlainTextComponentSerializer PLAIN =
            PlainTextComponentSerializer.plainText();

    @Test
    void ownerConfiguredPlaceholderValuesKeepTheirColors() {
        List<Component> rendered = ConfiguredLore.renderItems(
                List.of("&7Status: %status%"),
                Map.of(),
                Map.of("status", ConfigText.parse("&cNo longer available")));

        assertEquals(1, rendered.size());
        String plain = PLAIN.serialize(rendered.getFirst());
        assertEquals("Status: No longer available", plain);
        assertFalse(plain.contains("&c"), "ampersand code leaked as text");
        assertTrue(containsColor(rendered.getFirst(), NamedTextColor.RED),
                "configured red was not applied");
    }

    @Test
    void literalPlaceholderValuesStillCannotInjectFormatting() {
        List<Component> rendered = ConfiguredLore.renderItems(
                List.of("&7Seller: %player%"),
                Map.of("player", "&cEvil&lName"),
                Map.of());

        String plain = PLAIN.serialize(rendered.getFirst());
        assertEquals("Seller: &cEvil&lName", plain);
        assertFalse(containsColor(rendered.getFirst(), NamedTextColor.RED),
                "a literal value injected formatting");
    }

    @Test
    void theTwoArgumentOverloadStillBehavesLiterally() {
        List<Component> rendered = ConfiguredLore.renderItems(
                List.of("&7Status: %status%"),
                Map.of("status", "&cNo longer available"));

        assertEquals("Status: &cNo longer available",
                PLAIN.serialize(rendered.getFirst()));
    }

    private static boolean containsColor(
            Component component, NamedTextColor color) {
        if (color.equals(component.color())) {
            return true;
        }
        return component.children().stream()
                .anyMatch(child -> containsColor(child, color));
    }
}
