package com.shotzok.core;

import java.util.regex.Pattern;

/**
 * The one definition of what this server accepts as a player name.
 *
 * <p>Java names are 1-16 characters of {@code [A-Za-z0-9_]}. Bedrock players
 * arrive through Floodgate, which prefixes their gamertag so it cannot collide
 * with a Java account - {@code .noah} - and replaces the spaces a gamertag may
 * contain. Three separate copies of the Java-only pattern used to exist, and
 * every one of them silently dropped Bedrock players: {@code /pay} and
 * {@code /bal} could not find them, and the Auction House cached no name for
 * them and displayed "Unknown seller" instead.
 *
 * <p>Only the leading prefix character is extra. These patterns are input
 * filters guarding lookups and GUI text, so exactly one more character is
 * allowed and nothing else is loosened - the prefix is Floodgate's shipped
 * default, and an owner who changes {@code username-prefix} would need this
 * widened to match.
 */
public final class PlayerNames {
    /** Floodgate's default {@code username-prefix}. */
    public static final char BEDROCK_PREFIX = '.';
    public static final int MAX_BASE_LENGTH = 16;
    public static final int MAX_LENGTH = MAX_BASE_LENGTH + 1;

    private static final Pattern VALID_NAME =
            Pattern.compile("\\.?[A-Za-z0-9_]{1," + MAX_BASE_LENGTH + "}");

    private PlayerNames() {
    }

    /** Whether this is a name a player on this server could actually have. */
    public static boolean valid(String name) {
        return name != null && VALID_NAME.matcher(name).matches();
    }
}
