package com.shotzok.keyshop;

/** Applies the selected tag colour without recolouring configured brackets. */
final class KeyShopSuffixFormatter {
    private KeyShopSuffixFormatter() {
    }

    static String colorize(String color, String suffix) {
        if (suffix == null || suffix.isBlank()) {
            return "";
        }
        if (color == null || color.isBlank()) {
            return suffix;
        }

        int openingBracket = suffix.indexOf('[');
        int closingBracket = suffix.lastIndexOf(']');
        if (openingBracket < 0 || closingBracket <= openingBracket) {
            return color + stripFormatting(suffix);
        }

        String prefix = suffix.substring(0, openingBracket + 1);
        String content = suffix.substring(openingBracket + 1, closingBracket);
        String bracketStyle = trailingColorStyle(content);
        if (bracketStyle.isEmpty()) {
            bracketStyle = lastColorStyle(prefix);
        }

        return prefix
                + color
                + stripFormatting(content)
                + bracketStyle
                + suffix.substring(closingBracket);
    }

    private static String trailingColorStyle(String input) {
        int index = lastColorStyleIndex(input);
        if (index < 0 || !stripFormatting(input.substring(index)).isEmpty()) {
            return "";
        }
        return input.substring(index);
    }

    private static String lastColorStyle(String input) {
        int index = lastColorStyleIndex(input);
        if (index < 0) {
            return "";
        }
        int length = formattingLength(input, index);
        return input.substring(index, index + length);
    }

    private static int lastColorStyleIndex(String input) {
        int last = -1;
        for (int i = 0; i < input.length(); i++) {
            int length = formattingLength(input, i);
            if (length == 0) {
                continue;
            }
            char code = Character.toLowerCase(input.charAt(i + 1));
            if (length == 8 || isColorCode(code)) {
                last = i;
            }
            i += length - 1;
        }
        return last;
    }

    private static String stripFormatting(String input) {
        StringBuilder stripped = new StringBuilder(input.length());
        for (int i = 0; i < input.length(); i++) {
            int length = formattingLength(input, i);
            if (length > 0) {
                i += length - 1;
            } else {
                stripped.append(input.charAt(i));
            }
        }
        return stripped.toString();
    }

    private static int formattingLength(String input, int index) {
        char marker = input.charAt(index);
        if ((marker != '&' && marker != '§') || index + 1 >= input.length()) {
            return 0;
        }
        char code = input.charAt(index + 1);
        if (code == '#' && index + 8 <= input.length() && isHex(input, index + 2, index + 8)) {
            return 8;
        }
        return isFormattingCode(code) ? 2 : 0;
    }

    private static boolean isHex(String input, int startInclusive, int endExclusive) {
        for (int i = startInclusive; i < endExclusive; i++) {
            char value = input.charAt(i);
            if (!((value >= '0' && value <= '9')
                    || (value >= 'a' && value <= 'f')
                    || (value >= 'A' && value <= 'F'))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isFormattingCode(char value) {
        char code = Character.toLowerCase(value);
        return isColorCode(code) || (code >= 'k' && code <= 'o');
    }

    private static boolean isColorCode(char code) {
        return (code >= '0' && code <= '9') || (code >= 'a' && code <= 'f') || code == 'r';
    }
}
