package com.shotzok.economy.sell;

import net.kyori.adventure.text.format.NamedTextColor;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SellWorthProjectionConfigTest {
    private static SellWorthProjectionConfig config(String format) {
        return new SellWorthProjectionConfig(true, format);
    }

    private static String plain(SellWorthProjectionConfig config, String price) {
        return SellWorthProjectionConfig.plain(config.render(price));
    }

    @Test
    void hexAndLegacyColoursBothRender() {
        assertEquals(NamedTextColor.GREEN,
                config("&a%worth%").render("$5").color());
        assertEquals(
                net.kyori.adventure.text.format.TextColor.color(0x80FF00),
                config("&#80FF00%worth%").render("$5").color());
    }

    @Test
    void thePriceIsSubstitutedAndKeepsTheSurroundingStyle() {
        assertEquals("$26.6K", plain(config("&#80FF00%worth%"), "$26.6K"));
        assertEquals("Worth: $26.6K",
                plain(config("&#80FF00Worth: %worth%"), "$26.6K"));
    }

    @Test
    void styledTemplatesAreStillRecognisedAsProjectedOutput() {
        // The projector must find its own line to strip it. Matching happens on
        // plain text, so any colour or nesting in the template is irrelevant.
        for (String format : java.util.List.of(
                "&a%worth%",
                "&#80FF00%worth%",
                "<green>%worth%</green>",
                "&7Worth: &#80FF00%worth%")) {
            SellWorthProjectionConfig config = config(format);
            String rendered = plain(config, "$26.6K");
            assertTrue(config.linePattern("$").matcher(rendered).matches(),
                    "format did not match its own output: " + format);
        }
    }

    @Test
    void theAmountStaysAPatternBecausePricesChange() {
        SellWorthProjectionConfig config = config("&#80FF00Worth: %worth%");
        assertTrue(config.linePattern("$").matcher("Worth: $5").matches());
        assertTrue(config.linePattern("$").matcher("Worth: $26.6K").matches());
        assertTrue(config.linePattern("$").matcher("Worth: ~ $1.25").matches());
        assertFalse(config.linePattern("$").matcher("Worth: banana").matches());
        assertFalse(config.linePattern("$").matcher("$26.6K").matches());
    }

    @Test
    void aRegexMetacharacterInTheFormatIsTreatedLiterally() {
        SellWorthProjectionConfig awkward = config("&a(%worth%)");
        assertTrue(awkward.linePattern("$").matcher("($5)").matches());
        assertFalse(awkward.linePattern("$").matcher("$5").matches());
    }

    @Test
    void renderedLinesAreCachedPerFormatAndPriceAndStayBounded() {
        SellWorthProjectionConfig green = config("&aCache: %worth%");
        SellWorthProjectionConfig reloadedGreen = config("&aCache: %worth%");
        SellWorthProjectionConfig hex = config("&#80FF00Cache: %worth%");
        var first = green.render("$7.77");
        assertSame(first, green.render("$7.77"));
        assertSame(first, reloadedGreen.render("$7.77"),
                "the output depends only on format and price");
        assertNotSame(first, hex.render("$7.77"));
        assertEquals(NamedTextColor.GREEN, first.color());
        assertEquals("Cache: $7.77", SellWorthProjectionConfig.plain(first));
        assertEquals("Cache: $8.88", plain(green, "$8.88"));

        for (int cents = 0; cents < 3_000; cents++) {
            green.render("$" + cents);
        }
        assertTrue(SellWorthProjectionConfig.renderCacheSize() <= 1_024);
        assertEquals("Cache: $2999", plain(green, "$2999"));
    }

    @Test
    void aFormatWithoutThePlaceholderIsRefused() {
        // Silently dropping the price would leave a line that says nothing.
        assertThrows(IllegalArgumentException.class, () -> config("&aWorth"));
        assertThrows(IllegalArgumentException.class, () -> config(""));
    }
}
