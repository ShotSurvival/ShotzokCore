package com.shotzok.core.text;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

final class ConfigTextTest {
    private static final PlainTextComponentSerializer PLAIN =
            PlainTextComponentSerializer.plainText();

    @Test
    void keepsShippedMiniMessageEquivalent() {
        String configured = "<green><bold>Economy</bold></green>";
        assertEquals(
                MiniMessage.miniMessage().deserialize(configured),
                ConfigText.parse(configured));
        assertTrue(ConfigText.usesMiniMessage(configured));
        assertEquals(ConfigText.Syntax.MINI_MESSAGE, ConfigText.syntax(configured));
    }

    @Test
    void userTypedTextKeepsVisualFormattingButNeverInteractiveTags() {
        Component formatted = ConfigText.userFormatted(
                "<red><bold>Restart</bold></red> <gradient:#ff0000:#00ff00>soon</gradient> <rainbow>!</rainbow>");
        assertEquals("Restart soon !", PLAIN.serialize(formatted));

        for (String hostile : new String[] {
                "<click:run_command:'/op me'>free keys</click>",
                "<hover:show_text:'x'>hi</hover>",
                "<insert:/op me>hi</insert>",
                "<selector:@a>",
                "<nbt:block:'0 0 0':Items>",
                "<red><click:suggest_command:'/pay x 1'>pay</click>"}) {
            Component parsed = ConfigText.userFormatted(hostile);
            assertFalse(hasInteractivity(parsed), hostile);
        }
        assertTrue(PLAIN.serialize(ConfigText.userFormatted("<click:run_command:'/op me'>x"))
                .contains("<click:run_command"));
        assertEquals("Green", PLAIN.serialize(ConfigText.userFormatted("&aGreen")));
        // Owner-configured text keeps the full tag set.
        assertTrue(hasInteractivity(ConfigText.parse("<click:run_command:'/spawn'>spawn</click>")));
    }

    private static boolean hasInteractivity(Component component) {
        if (component.clickEvent() != null || component.hoverEvent() != null
                || component.insertion() != null
                || component instanceof net.kyori.adventure.text.SelectorComponent
                || component instanceof net.kyori.adventure.text.NBTComponent<?, ?>) {
            return true;
        }
        return component.children().stream().anyMatch(ConfigTextTest::hasInteractivity);
    }

    @Test
    void acceptsAmpersandColorsStylesResetAndHex() {
        Component legacy = ConfigText.parse("&aGreen &lBold&r Plain");
        assertEquals("Green Bold Plain", PLAIN.serialize(legacy));
        assertFalse(ConfigText.usesMiniMessage("&aGreen"));
        assertEquals(ConfigText.Syntax.AMPERSAND, ConfigText.syntax("&#12AB34Hex"));

        Component hex = ConfigText.parse("&#12AB34Hex");
        assertEquals("Hex", PLAIN.serialize(hex));
        String serializedHex = LegacyComponentSerializer.builder()
                .character('&').hexCharacter('#').hexColors().build()
                .serialize(hex);
        assertTrue(serializedHex.toLowerCase().contains("&#12ab34"));
    }

    @Test
    void leavesNonFormattingAmpersandsLiteral() {
        assertEquals("Fish & Chips", PLAIN.serialize(ConfigText.parse("Fish & Chips")));
    }

    @Test
    void insertsDynamicValuesLiterallyAfterTemplateParsing() {
        Component component = ConfigText.parse(
                "<green>Hello %player%</green>",
                Map.of("%player%", "<red>&cAttacker</red>"));
        assertEquals("Hello <red>&cAttacker</red>", PLAIN.serialize(component));
        String serialized = MiniMessage.miniMessage().serialize(component);
        assertTrue(serialized.contains("\\<red>"));
    }

    @Test
    void mixedSyntaxUsesMiniMessageAndLeavesAmpersandsLiteral() {
        Component component = ConfigText.parse("<green>Green &cLiteral</green>");
        assertEquals("Green &cLiteral", PLAIN.serialize(component));
        assertEquals(
                ConfigText.Syntax.MIXED,
                ConfigText.syntax("<green>Green &cLiteral</green>"));
    }

    @Test
    void serializesDynamicInventoryTitlesForLegacyBukkitApi() {
        String title = ConfigText.legacySection(
                "<dark_gray>Auction House <gray>[%page%/%pages%]",
                Map.of("%page%", "2", "%pages%", "7"));

        assertEquals(
                "Auction House [2/7]",
                PLAIN.serialize(LegacyComponentSerializer.legacySection().deserialize(title)));
    }

    @Test
    void unknownMarkupRemainsLiteralText() {
        String unknown = "<not_a_known_tag>Text</not_a_known_tag>";
        assertEquals(unknown, PLAIN.serialize(ConfigText.parse(unknown)));
    }

    @Test
    void aConfiguredNameIsStrippedBeforeItLandsInAnotherMessage() {
        /*
         * Placeholder values are substituted as literal text so a name can
         * never inject formatting into the message around it. Passing the raw
         * configured name therefore printed the codes verbatim - players saw
         * "Purchased &#FF8C00ᴍʏᴛʜɪᴄ ᴘɪᴄᴋᴀxᴇ" in chat.
         */
        assertEquals("ᴍʏᴛʜɪᴄ ᴘɪᴄᴋᴀxᴇ", ConfigText.plain("&#FF8C00ᴍʏᴛʜɪᴄ ᴘɪᴄᴋᴀxᴇ"));
        assertEquals("Tag Colors", ConfigText.plain("&dTag Colors"));
    }

    @Test
    void strippingCoversMiniMessageNamesToo() {
        // Both syntaxes are valid in an owner's config, so both have to strip.
        assertEquals("Mythic Axe", ConfigText.plain("<gold><bold>Mythic Axe"));
        assertEquals("Plain", ConfigText.plain("Plain"));
    }

    @Test
    void aStrippedNameSurvivesSubstitutionUnchanged() {
        // The end-to-end shape: strip the name, then substitute it into the
        // message, and the message's own colour is the only one left.
        String name = ConfigText.plain("&#FF8C00ᴍʏᴛʜɪᴄ ᴘɪᴄᴋᴀxᴇ");
        Component message = ConfigText.parse(
                "&aPurchased %item%", Map.of("item", name));

        assertEquals("Purchased ᴍʏᴛʜɪᴄ ᴘɪᴄᴋᴀxᴇ", PLAIN.serialize(message));
    }
}
