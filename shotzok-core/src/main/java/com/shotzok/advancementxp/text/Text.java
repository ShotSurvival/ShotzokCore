package com.shotzok.advancementxp.text;

import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.ChatColor;

public final class Text {
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();

    private Text() {
    }

    public static Component component(String text) {
        return LEGACY.deserialize(text == null ? "" : text).decoration(TextDecoration.ITALIC, false);
    }

    public static List<Component> components(List<String> lines) {
        return lines.stream().map(Text::component).toList();
    }

    public static String legacy(String text) {
        return ChatColor.translateAlternateColorCodes('&', stripItalicCodes(text == null ? "" : text));
    }

    public static String strip(String text) {
        return ChatColor.stripColor(legacy(text));
    }

    private static String stripItalicCodes(String text) {
        return text.replaceAll("(?i)&o|§o", "");
    }
}
