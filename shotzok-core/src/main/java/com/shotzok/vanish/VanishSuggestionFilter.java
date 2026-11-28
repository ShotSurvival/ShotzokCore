package com.shotzok.vanish;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;

final class VanishSuggestionFilter {
    private VanishSuggestionFilter() {
    }

    static List<String> filter(Collection<String> suggestions, Set<String> hiddenNames) {
        if (suggestions == null || suggestions.isEmpty() || hiddenNames.isEmpty()) {
            return suggestions == null ? List.of() : List.copyOf(suggestions);
        }
        return suggestions.stream()
                .filter(suggestion -> !hiddenNames.contains(normalize(suggestion)))
                .toList();
    }

    static boolean visible(String suggestion, Set<String> hiddenNames) {
        return suggestion != null && !hiddenNames.contains(normalize(suggestion));
    }

    private static String normalize(String value) {
        String normalized = value.trim();
        if (normalized.length() >= 2 && normalized.startsWith("\"") && normalized.endsWith("\"")) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }
        return normalized.toLowerCase(Locale.ROOT);
    }
}
