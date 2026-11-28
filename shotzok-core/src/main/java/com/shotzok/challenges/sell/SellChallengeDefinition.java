package com.shotzok.challenges.sell;

import com.shotzok.challenges.ChallengeCategory;
import com.shotzok.economy.money.MoneyAmount;
import java.util.Objects;
import java.util.Set;
import org.bukkit.Material;

public record SellChallengeDefinition(
        String id,
        String key,
        ChallengeCategory category,
        boolean enabled,
        String name,
        String objective,
        Material icon,
        Set<Material> sellMaterials,
        MoneyAmount target,
        long baseXp,
        String fingerprint
) {
    public SellChallengeDefinition {
        if (id == null || !id.matches("[a-z][a-z0-9_-]{1,95}")) {
            throw new IllegalArgumentException("Invalid Challenge definition ID.");
        }
        if (key == null || !key.matches("[a-z0-9][a-z0-9_-]{0,63}")) {
            throw new IllegalArgumentException("Invalid Challenge definition key.");
        }
        Objects.requireNonNull(category, "category");
        name = requireText(name, "name");
        objective = requireDisplayText(objective, "objective");
        Objects.requireNonNull(icon, "icon");
        if (!icon.isItem() || icon.isAir() || icon.isLegacy()) {
            throw new IllegalArgumentException("Challenge icon must be a current item.");
        }
        sellMaterials = Set.copyOf(Objects.requireNonNull(
                sellMaterials,
                "sellMaterials"));
        if (sellMaterials.isEmpty()) {
            throw new IllegalArgumentException(
                    "Challenge must declare at least one sell material.");
        }
        if (sellMaterials.stream().anyMatch(material ->
                material.isLegacy() || !material.isItem() || material.isAir())) {
            throw new IllegalArgumentException(
                    "Challenge sell materials must be current item materials.");
        }
        if (!Objects.requireNonNull(target, "target").isPositive()) {
            throw new IllegalArgumentException("Challenge target must be positive.");
        }
        if (baseXp <= 0L || baseXp > 1_000_000_000L) {
            throw new IllegalArgumentException(
                    "Challenge XP must be between 1 and 1,000,000,000.");
        }
        if (fingerprint == null || !fingerprint.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException(
                    "Challenge definition fingerprint must be SHA-256.");
        }
    }

    public String materialDisplay() {
        return sellMaterials.stream()
                .map(Material::name)
                .sorted()
                .map(name -> name.toLowerCase(java.util.Locale.ROOT)
                        .replace('_', ' '))
                .collect(java.util.stream.Collectors.joining(", "));
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank() || value.length() > 512) {
            throw new IllegalArgumentException(
                    "Invalid Challenge definition " + field + ".");
        }
        return value;
    }

    private static String requireDisplayText(String value, String field) {
        if (value == null || value.isEmpty() || value.length() > 512) {
            throw new IllegalArgumentException(
                    "Invalid Challenge definition " + field + ".");
        }
        return value;
    }
}
