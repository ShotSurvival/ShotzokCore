package com.shotzok.reports;

/**
 * Makes player-supplied report text inert before it is substituted into owner templates.
 *
 * <p>Staff GUI templates are legacy {@code &} text, deserialised after placeholders are
 * replaced. A detail such as {@code &k&4URGENT} would otherwise obfuscate or recolour the
 * staff view. A zero-width space after every {@code &} keeps the character visible while
 * breaking the code, and {@code §} is dropped because the client still renders it as a
 * format code inside literal text.</p>
 */
final class ReportText {
    private static final String ZERO_WIDTH_SPACE = "​";

    private ReportText() {
    }

    static String legacyInert(String value) {
        if (value == null || value.isEmpty()) {
            return value == null ? "" : value;
        }
        return value.replace("§", "").replace("&", "&" + ZERO_WIDTH_SPACE);
    }
}
