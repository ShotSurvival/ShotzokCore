package com.shotzok.core.configdesign;

import java.util.Locale;
import java.util.Objects;

/** Exact ASCII headings for offline-authored ShotzokCore config documents. */
public final class ConfigDocumentFormat {
    public static final String BORDER =
            "# ============================================================";
    public static final String SECTION_BORDER =
            "# ------------------------------------------------------------";

    private ConfigDocumentFormat() {
    }

    public static String header(String featureName, String lineEnding) {
        validateLineEnding(lineEnding);
        return BORDER + lineEnding
                + "# SHOTZOKCORE - " + heading(featureName) + lineEnding
                + BORDER + lineEnding;
    }

    public static String section(String sectionName, String lineEnding) {
        validateLineEnding(lineEnding);
        return SECTION_BORDER + lineEnding
                + "# " + heading(sectionName) + lineEnding
                + SECTION_BORDER + lineEnding;
    }

    private static String heading(String value) {
        Objects.requireNonNull(value, "heading");
        if (value.isBlank() || value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0) {
            throw new IllegalArgumentException("Config heading must be one non-blank line.");
        }
        return value.toUpperCase(Locale.ROOT);
    }

    private static void validateLineEnding(String lineEnding) {
        if (!("\n".equals(lineEnding) || "\r\n".equals(lineEnding))) {
            throw new IllegalArgumentException("Line ending must be LF or CRLF.");
        }
    }
}
