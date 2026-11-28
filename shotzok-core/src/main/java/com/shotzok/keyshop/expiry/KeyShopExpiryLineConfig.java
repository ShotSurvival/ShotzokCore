package com.shotzok.keyshop.expiry;

import com.shotzok.core.text.ConfigText;
import java.util.Objects;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;

/**
 * Owner control over the packet-only countdown shown on timed Keyshop gear.
 *
 * <p>The line is never written into the item's real lore. Lore is hashed into
 * the provenance template fingerprint, so rewriting it every second would break
 * every signature and silently stop the gear being sellable or listable. The
 * countdown exists only in the outbound packet, exactly like the Sell worth
 * line.
 *
 * @param format configured text containing {@code %time%}, replaced with the
 *               remaining duration
 * @param units  the unit suffixes {@code %time%} is written with
 */
public record KeyShopExpiryLineConfig(
        boolean enabled,
        String format,
        String blockFormat,
        KeyShopExpiryFormatter.Units units
) {
    public static final String TIME_PLACEHOLDER = "%time%";
    public static final String BLOCKS_PLACEHOLDER = "%blocks%";
    private static final int MAXIMUM_FORMAT_LENGTH = 128;

    /** A line written with the default {@code d/h/m/s} units. */
    public KeyShopExpiryLineConfig(boolean enabled, String format, String blockFormat) {
        this(enabled, format, blockFormat, KeyShopExpiryFormatter.Units.DEFAULT);
    }

    public KeyShopExpiryLineConfig {
        Objects.requireNonNull(format, "format");
        Objects.requireNonNull(blockFormat, "blockFormat");
        units = units == null ? KeyShopExpiryFormatter.Units.DEFAULT : units;
        if (!format.contains(TIME_PLACEHOLDER)) {
            throw new IllegalArgumentException(
                    "Expiry line format must contain " + TIME_PLACEHOLDER);
        }
        if (!blockFormat.contains(BLOCKS_PLACEHOLDER)) {
            throw new IllegalArgumentException(
                    "Block line format must contain " + BLOCKS_PLACEHOLDER);
        }
        if (format.length() > MAXIMUM_FORMAT_LENGTH
                || blockFormat.length() > MAXIMUM_FORMAT_LENGTH) {
            throw new IllegalArgumentException("Expiry line format is too long.");
        }
    }

    /**
     * The shipped default, used when the owner has configured nothing.
     *
     * <p>Styled as a warning rather than as ordinary lore, matching the
     * {@code &c⚠ UNSAFE} treatment TPA gives an unsafe destination, so the two
     * things on this server that can cost a player something read the same way.
     */
    public static KeyShopExpiryLineConfig defaults() {
        return new KeyShopExpiryLineConfig(
                true,
                "&c⚠ Expires in " + TIME_PLACEHOLDER,
                "&c⚠ " + BLOCKS_PLACEHOLDER + " blocks left");
    }

    /** A disabled config that still satisfies the format invariants. */
    public static KeyShopExpiryLineConfig disabled() {
        return new KeyShopExpiryLineConfig(
                false, TIME_PLACEHOLDER, BLOCKS_PLACEHOLDER);
    }

    /**
     * Renders the countdown line. The remaining time is substituted before
     * parsing so it inherits the surrounding colour, which is what an owner
     * writing {@code "&7Expires in &f%time%"} expects. The value is generated
     * here and never player input, so it cannot inject formatting.
     */
    public Component render(String remaining) {
        Objects.requireNonNull(remaining, "remaining");
        return line(format.replace(TIME_PLACEHOLDER, remaining));
    }

    /**
     * Renders the countdown line for a remaining duration, written with this
     * line's configured units. Preferred over {@link #render(String)}, which
     * takes text some caller already formatted.
     */
    public Component renderRemaining(long remainingMillis) {
        return render(KeyShopExpiryFormatter.format(remainingMillis, units));
    }

    /** Renders the remaining-blocks line, substituted the same way. */
    public Component renderBlocks(int remaining) {
        return line(blockFormat.replace(
                BLOCKS_PLACEHOLDER, String.valueOf(Math.max(0, remaining))));
    }

    private static Component line(String rendered) {
        return ConfigText.parse(rendered)
                .decoration(TextDecoration.ITALIC, false);
    }
}
