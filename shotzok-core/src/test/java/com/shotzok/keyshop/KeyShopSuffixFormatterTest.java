package com.shotzok.keyshop;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class KeyShopSuffixFormatterTest {
    @Test
    void selectedColourChangesOnlyTagContent() {
        assertEquals(
                " &8[&cLaunch&8]",
                KeyShopSuffixFormatter.colorize("&c", " &8[&fLaunch&8]"));
    }

    @Test
    void selectedHexColourKeepsConfiguredBracketColour() {
        assertEquals(
                " &8[&#31A6CBGrind&8]",
                KeyShopSuffixFormatter.colorize(
                        "&#31A6CB", " &8[&fGrind&8]"));
    }

    @Test
    void openingBracketColourIsReusedWhenClosingColourIsAbsent() {
        assertEquals(
                " &8[&aBuild&8]",
                KeyShopSuffixFormatter.colorize("&a", " &8[&fBuild]"));
    }

    @Test
    void unbracketedLegacySuffixKeepsPreviousOverrideBehaviour() {
        assertEquals(
                "&6 Launch",
                KeyShopSuffixFormatter.colorize("&6", " &fLaunch"));
    }

    @Test
    void missingColourLeavesOwnerFormattingUntouched() {
        assertEquals(
                " &8[&fLaunch&8]",
                KeyShopSuffixFormatter.colorize("", " &8[&fLaunch&8]"));
    }
}
