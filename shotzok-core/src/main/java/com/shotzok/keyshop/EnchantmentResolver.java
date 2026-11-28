package com.shotzok.keyshop;

import java.util.Locale;
import java.util.Map;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;

final class EnchantmentResolver {
    private static final Map<String, String> ALIASES = Map.ofEntries(
            Map.entry("fireaspect", "fire_aspect"),
            Map.entry("fire_aspect", "fire_aspect"),
            Map.entry("sweepingedge", "sweeping_edge"),
            Map.entry("sweeping_edge", "sweeping_edge"),
            Map.entry("sweeping", "sweeping_edge"),
            Map.entry("sharp", "sharpness"),
            Map.entry("unbreaking", "unbreaking"),
            Map.entry("mend", "mending"),
            Map.entry("eff", "efficiency"),
            Map.entry("efficiency", "efficiency")
    );

    private EnchantmentResolver() {
    }

    static Enchantment resolve(String raw) {
        String key = normalize(raw);
        return key.isBlank() ? null : Enchantment.getByKey(NamespacedKey.minecraft(key));
    }

    static String displayName(String raw) {
        Enchantment enchantment = resolve(raw);
        String name = enchantment == null ? normalize(raw) : enchantment.getKey().getKey();
        String[] parts = name.split("_");
        for (int index = 0; index < parts.length; index++) {
            if (!parts[index].isBlank()) {
                parts[index] = Character.toUpperCase(parts[index].charAt(0)) + parts[index].substring(1);
            }
        }
        return String.join(" ", parts);
    }

    private static String normalize(String raw) {
        String key = raw == null ? "" : raw.toLowerCase(Locale.ROOT)
                .trim()
                .replace(' ', '_')
                .replace("-", "_");
        if (key.startsWith("minecraft:")) {
            key = key.substring("minecraft:".length());
        }
        String compact = key.replace("_", "");
        return ALIASES.getOrDefault(compact, ALIASES.getOrDefault(key, key));
    }
}
