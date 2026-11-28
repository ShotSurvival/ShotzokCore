package com.shotzok.economy.worth;

import com.shotzok.economy.sell.SellPriceSnapshot;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/** Fingerprint-keyed immutable RAM projection of the authoritative Sell catalogue. */
final class WorthCatalogue {
    private String fingerprint = "";
    private List<WorthEntry> entries = List.of();

    synchronized List<WorthEntry> entries(SellPriceSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        if (!fingerprint.equals(snapshot.fingerprint())) {
            entries = snapshot.unitPrices().entrySet().stream()
                    .filter(entry -> entry.getKey().isItem()
                            && !entry.getKey().isAir()
                            && entry.getValue().isPositive())
                    .map(entry -> {
                        String normalized = entry.getKey().name()
                                .toLowerCase(Locale.ROOT).replace('_', ' ');
                        return new WorthEntry(
                                entry.getKey(), entry.getValue(), normalized,
                                titleCase(normalized),
                                WorthMaterialClassifier.categories(entry.getKey()));
                    })
                    .sorted(Comparator.comparing(WorthEntry::normalizedName))
                    .toList();
            fingerprint = snapshot.fingerprint();
        }
        return entries;
    }

    static String titleCase(String normalized) {
        StringBuilder result = new StringBuilder(normalized.length());
        boolean upper = true;
        for (int index = 0; index < normalized.length(); index++) {
            char value = normalized.charAt(index);
            if (value == ' ') {
                result.append(value);
                upper = true;
            } else {
                result.append(upper ? Character.toUpperCase(value) : value);
                upper = false;
            }
        }
        return result.toString();
    }
}
