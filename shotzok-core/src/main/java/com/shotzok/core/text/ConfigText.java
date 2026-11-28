package com.shotzok.core.text;

import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.minimessage.tag.standard.StandardTags;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

/**
 * Parses owner-configured text using one syntax per string. Recognized
 * MiniMessage tags select MiniMessage; all other strings use legacy ampersand
 * formatting. Dynamic values are inserted as literal Components after parsing.
 */
public final class ConfigText {
    private static final Pattern AMPERSAND_FORMATTING = Pattern.compile(
            "(?i)&(?:#[0-9a-f]{6}|[0-9a-fk-or])");
    private static final MiniMessage MINI = MiniMessage.miniMessage();
    private static final MiniMessage USER_MINI = MiniMessage.builder()
            .tags(TagResolver.resolver(
                    StandardTags.color(),
                    StandardTags.decorations(),
                    StandardTags.gradient(),
                    StandardTags.rainbow(),
                    StandardTags.reset()))
            .build();
    private static final PlainTextComponentSerializer PLAIN =
            PlainTextComponentSerializer.plainText();
    private static final LegacyComponentSerializer LEGACY =
            LegacyComponentSerializer.builder()
                    .character('&')
                    .hexCharacter('#')
                    .hexColors()
                    .useUnusualXRepeatedCharacterHexFormat()
                    .build();
    private static final LegacyComponentSerializer LEGACY_SECTION =
            LegacyComponentSerializer.legacySection();

    private ConfigText() {
    }

    public static Component parse(String configured) {
        return parse(configured, Map.of(), Map.of());
    }

    public static Component parse(
            String configured,
            Map<String, String> literalPlaceholders
    ) {
        return parse(configured, literalPlaceholders, Map.of());
    }

    public static Component parse(
            String configured,
            Map<String, String> literalPlaceholders,
            Map<String, Component> componentPlaceholders
    ) {
        Objects.requireNonNull(configured, "configured");
        Objects.requireNonNull(literalPlaceholders, "literalPlaceholders");
        Objects.requireNonNull(componentPlaceholders, "componentPlaceholders");
        Component result;
        try {
            result = syntax(configured) == Syntax.AMPERSAND
                    ? LEGACY.deserialize(configured)
                    : MINI.deserialize(configured);
        } catch (RuntimeException exception) {
            result = Component.text(configured);
        }
        for (Map.Entry<String, String> entry : literalPlaceholders.entrySet()) {
            result = replace(result, token(entry.getKey()), Component.text(
                    Objects.requireNonNullElse(entry.getValue(), "")));
        }
        for (Map.Entry<String, Component> entry : componentPlaceholders.entrySet()) {
            result = replace(
                    result,
                    token(entry.getKey()),
                    Objects.requireNonNull(entry.getValue(), "placeholder component"));
        }
        return result;
    }

    /**
     * Parses text a person typed at runtime (a staff broadcast, for example)
     * rather than text the owner wrote in a config file. It accepts the same
     * two syntaxes, but MiniMessage is limited to visual formatting: colours,
     * decorations, gradient, rainbow and reset. Click, hover, insertion,
     * selector, NBT, keybind, translatable and every other tag stays literal
     * text, so typed input cannot make other players run commands, copy text
     * or reveal data. Owner-configured strings keep using {@link #parse}.
     */
    public static Component userFormatted(String typed) {
        Objects.requireNonNull(typed, "typed");
        Component result;
        try {
            result = syntax(typed) == Syntax.AMPERSAND
                    ? LEGACY.deserialize(typed)
                    : USER_MINI.deserialize(typed);
        } catch (RuntimeException exception) {
            result = Component.text(typed);
        }
        return result.decoration(TextDecoration.ITALIC, false);
    }

    public static Component item(
            String configured,
            Map<String, String> literalPlaceholders
    ) {
        return item(configured, literalPlaceholders, Map.of());
    }

    public static Component item(
            String configured,
            Map<String, String> literalPlaceholders,
            Map<String, Component> componentPlaceholders
    ) {
        return parse(configured, literalPlaceholders, componentPlaceholders)
                .decoration(TextDecoration.ITALIC, false);
    }

    /**
     * Serializes configured text for legacy Bukkit APIs that still accept only
     * a String, while retaining the same MiniMessage/ampersand parsing rules.
     */
    public static String legacySection(
            String configured,
            Map<String, String> literalPlaceholders
    ) {
        return LEGACY_SECTION.serialize(parse(configured, literalPlaceholders));
    }

    /**
     * Strips all formatting from configured text, leaving the readable words.
     *
     * <p>For substituting a configured name into another configured message.
     * Passing the raw string instead pastes its colour codes in verbatim -
     * "Purchased &amp;#FF8C00ᴍʏᴛʜɪᴄ ᴘɪᴄᴋᴀxᴇ" - because placeholder values are
     * substituted as literal text, deliberately, so a name can never inject
     * formatting into the message around it. Stripped here, the name simply
     * takes the colour of the message it lands in.
     */
    public static String plain(String configured) {
        Objects.requireNonNull(configured, "configured");
        return PLAIN.serialize(parse(configured));
    }

    public static boolean usesMiniMessage(String configured) {
        Objects.requireNonNull(configured, "configured");
        return syntax(configured) != Syntax.AMPERSAND;
    }

    /**
     * Classifies the configured string without parsing dynamic placeholder
     * values. Mixed strings retain the historical MiniMessage behavior: tags
     * are parsed and ampersand codes remain literal.
     */
    public static Syntax syntax(String configured) {
        Objects.requireNonNull(configured, "configured");
        boolean miniMessage = !MINI.stripTags(configured).equals(configured);
        boolean ampersand = AMPERSAND_FORMATTING.matcher(configured).find();
        if (miniMessage && ampersand) {
            return Syntax.MIXED;
        }
        return miniMessage ? Syntax.MINI_MESSAGE : Syntax.AMPERSAND;
    }

    private static Component replace(
            Component source,
            String token,
            Component replacement
    ) {
        return source.replaceText(builder -> builder
                .matchLiteral(token)
                .replacement(replacement));
    }

    private static String token(String key) {
        Objects.requireNonNull(key, "placeholder key");
        return key.startsWith("%") && key.endsWith("%")
                ? key
                : "%" + key + "%";
    }

    public enum Syntax {
        AMPERSAND,
        MINI_MESSAGE,
        MIXED
    }
}
