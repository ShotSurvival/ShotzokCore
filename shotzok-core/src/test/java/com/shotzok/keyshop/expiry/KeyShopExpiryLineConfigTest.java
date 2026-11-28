package com.shotzok.keyshop.expiry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

class KeyShopExpiryLineConfigTest {
    @Test
    void aFormatWithoutThePlaceholderIsRejected() {
        // Silently accepting it would ship gear whose countdown never appears,
        // which reads as the whole feature being broken.
        assertThrows(
                IllegalArgumentException.class,
                () -> new KeyShopExpiryLineConfig(true, "&7Expires soon", "%blocks%"));
    }

    @Test
    void anOverlongFormatIsRejected() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new KeyShopExpiryLineConfig(true, "x".repeat(200) + "%time%", "%blocks%"));
    }

    @Test
    void aDisabledConfigStillSatisfiesTheFormatInvariant() {
        KeyShopExpiryLineConfig disabled = KeyShopExpiryLineConfig.disabled();
        assertFalse(disabled.enabled());
        assertTrue(disabled.format().contains(KeyShopExpiryLineConfig.TIME_PLACEHOLDER));
    }

    @Test
    void theShippedDefaultIsAWarningMatchingTheTpaUnsafeStyle() {
        // tpa.yml uses "&c⚠ UNSAFE"; expiring gear is the other thing on this
        // server that can cost a player something, so it reads the same way.
        KeyShopExpiryLineConfig defaults = KeyShopExpiryLineConfig.defaults();

        assertTrue(defaults.enabled());
        assertEquals("⚠ Expires in 23h 41m", plain(defaults.render("23h 41m")));
        assertEquals(NamedTextColor.RED, defaults.render("23h 41m").color());
    }

    @Test
    void theRemainingTimeInheritsTheSurroundingColour() {
        /*
         * The value is substituted before parsing, which is what an owner
         * writing "&7Expires in &f%time%" expects: grey label, white number.
         * Substituting after parsing would leave the number grey.
         */
        Component rendered =
                new KeyShopExpiryLineConfig(
                        true, "&7Expires in &f%time%", "%blocks%").render("2h");
        assertEquals("Expires in 2h", plain(rendered));

        Component number = rendered.children().stream()
                .filter(child -> plain(child).contains("2h"))
                .findFirst()
                .orElse(rendered);
        assertEquals(NamedTextColor.WHITE, number.color());
    }

    @Test
    void theLineIsNeverItalicSoItMatchesOrdinaryLore() {
        Component rendered = KeyShopExpiryLineConfig.defaults().render("5m");
        assertEquals(TextDecoration.State.FALSE, rendered.decoration(TextDecoration.ITALIC));
    }

    @Test
    void miniMessageFormatsWorkTheSameWayAsAmpersandOnes() {
        assertEquals(
                "Expires in 9h",
                plain(new KeyShopExpiryLineConfig(
                        true, "<gray>Expires in <white>%time%", "%blocks%")
                        .render("9h")));
    }

    @Test
    void aBlockFormatWithoutThePlaceholderIsRejected() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new KeyShopExpiryLineConfig(true, "%time%", "&7Almost gone"));
    }

    @Test
    void theShippedBlockLineReadsAsTheSameWarning() {
        KeyShopExpiryLineConfig defaults = KeyShopExpiryLineConfig.defaults();

        assertEquals("⚠ 2266 blocks left", plain(defaults.renderBlocks(2266)));
        assertEquals(NamedTextColor.RED, defaults.renderBlocks(2266).color());
        assertEquals(
                TextDecoration.State.FALSE,
                defaults.renderBlocks(1).decoration(TextDecoration.ITALIC));
    }

    @Test
    void aSpentBudgetNeverRendersANegativeCount() {
        // The tally saturates server-side, but a tampered tag can read past
        // the ceiling and "-40 blocks left" would look like a bug.
        assertEquals("⚠ 0 blocks left", plain(KeyShopExpiryLineConfig.defaults()
                .renderBlocks(-40)));
    }

    @Test
    void oneBrokenFormatDoesNotTakeTheOtherLineDownWithIt() {
        /*
         * The two lines are independent settings, so an owner who mistypes the
         * countdown should not silently lose the block counter as well.
         */
        KeyShopExpiryLineConfig defaults = KeyShopExpiryLineConfig.defaults();

        assertThrows(
                IllegalArgumentException.class,
                () -> new KeyShopExpiryLineConfig(
                        true, "&7no placeholder", defaults.blockFormat()));
        KeyShopExpiryLineConfig blockOnlyBroken = new KeyShopExpiryLineConfig(
                true, defaults.format(), "%blocks% left");
        assertEquals("5 left", plain(blockOnlyBroken.renderBlocks(5)));
    }

    private static String plain(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }
}
