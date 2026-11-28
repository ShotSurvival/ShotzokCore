package com.shotzok.economy.worth;

import com.shotzok.economy.money.MoneyAmount;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import org.bukkit.Material;

record WorthEntry(
        Material material,
        MoneyAmount unitPrice,
        String normalizedName,
        String displayName,
        Set<WorthCategory> categories
) {
    WorthEntry {
        Objects.requireNonNull(material, "material");
        Objects.requireNonNull(unitPrice, "unitPrice");
        Objects.requireNonNull(normalizedName, "normalizedName");
        Objects.requireNonNull(displayName, "displayName");
        categories = Set.copyOf(EnumSet.copyOf(
                Objects.requireNonNull(categories, "categories")));
    }
}
