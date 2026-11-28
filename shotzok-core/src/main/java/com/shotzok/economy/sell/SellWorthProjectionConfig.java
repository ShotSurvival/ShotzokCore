package com.shotzok.economy.sell;

import com.shotzok.core.text.ConfigText;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

/**
 * Owner control over the packet-only worth line shown on items.
 *
 * <p>The format is ordinary configured text, so {@code &#80FF00}, {@code &a}
 * and MiniMessage all work exactly as they do elsewhere.
 *
 * <p>Recognising the projector's own previous output - needed so
 * {@code sanitizeCreativeInbound} can strip it - is done against the line's
 * plain-text serialization rather than its component structure. Colours and
 * nesting disappear from the plain form, so an owner can use any styling
 * without breaking the match.
 *
 * @param format configured text containing {@code %worth%}, replaced with the
 *               compact price including the currency symbol
 */
public record SellWorthProjectionConfig(
        boolean enabled,
        String format
) {
    public static final String WORTH_PLACEHOLDER = "%worth%";
    private static final PlainTextComponentSerializer PLAIN =
            PlainTextComponentSerializer.plainText();

    public SellWorthProjectionConfig {
        Objects.requireNonNull(format, "format");
        if (!format.contains(WORTH_PLACEHOLDER)) {
            throw new IllegalArgumentException(
                    "Worth projection format must contain " + WORTH_PLACEHOLDER);
        }
        if (format.length() > 128) {
            throw new IllegalArgumentException(
                    "Worth projection format is too long.");
        }
    }

    /**
     * Renders the line. The compact price is substituted before parsing so it
     * inherits the surrounding colour, which is what an owner writing
     * {@code "&#80FF00%worth%"} expects. The price is generated here and never
     * player input, so it cannot inject formatting.
     */
    public Component render(String compactPrice) {
        RenderKey key = new RenderKey(format, compactPrice);
        Component cached = RENDERED.get(key);
        if (cached != null) {
            return cached;
        }
        Component rendered = ConfigText.parse(format.replace(WORTH_PLACEHOLDER, compactPrice))
                .decoration(TextDecoration.ITALIC, false);
        if (RENDERED.size() >= RENDER_CACHE_LIMIT) {
            // Crude but bounded: the working set (distinct prices on screen)
            // is small, so an occasional full reset costs one re-parse each.
            RENDERED.clear();
        }
        RENDERED.put(key, rendered);
        return rendered;
    }

    /** Entries currently cached by {@link #render}; for tests. */
    static int renderCacheSize() {
        return RENDERED.size();
    }

    /*
     * render runs on the netty connection threads for every projected stack of
     * every inventory packet, and used to re-parse the configured text each
     * time. The output depends only on the format and the price text, and
     * Adventure components are immutable, so one shared, thread-safe, bounded
     * cache keyed on both is exact across reloads and across threads.
     */
    private static final int RENDER_CACHE_LIMIT = 1_024;
    private static final Map<RenderKey, Component> RENDERED = new ConcurrentHashMap<>();

    private record RenderKey(String format, String price) {
    }

    /**
     * Matches this projector's own output by plain text. The amount stays a
     * pattern because the price may have changed since the line was sent.
     */
    public Pattern linePattern(String symbol) {
        String plainFormat = PLAIN.serialize(ConfigText.parse(format));
        int placeholder = plainFormat.indexOf(WORTH_PLACEHOLDER);
        if (placeholder < 0) {
            // A template that styles the placeholder itself away leaves nothing
            // safe to match, so match the price alone rather than guessing.
            return Pattern.compile(
                    "^(?:~ )?" + Pattern.quote(symbol)
                            + "[0-9]+(?:\\.[0-9]{1,2})?[KMBT]?$");
        }
        String prefix = plainFormat.substring(0, placeholder);
        String suffix = plainFormat.substring(
                placeholder + WORTH_PLACEHOLDER.length());
        return Pattern.compile(
                "^" + Pattern.quote(prefix)
                        + "(?:~ )?" + Pattern.quote(symbol)
                        + "[0-9]+(?:\\.[0-9]{1,2})?[KMBT]?"
                        + Pattern.quote(suffix) + "$");
    }

    /** Plain text of a rendered component, for matching. */
    public static String plain(Component component) {
        return PLAIN.serialize(component);
    }
}
