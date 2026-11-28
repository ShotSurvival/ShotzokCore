package com.shotzok.keyshop;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import java.util.Locale;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ArmorMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.trim.ArmorTrim;
import org.bukkit.inventory.meta.trim.TrimMaterial;
import org.bukkit.inventory.meta.trim.TrimPattern;

final class KeyShopArmorTrims {
    private KeyShopArmorTrims() {
    }

    static void apply(ItemStack stack, KeyShopArmorTrimSpec spec) {
        if (spec == null || !spec.configured()) {
            return;
        }
        RegistryAccess access = RegistryAccess.registryAccess();
        apply(
                stack,
                spec,
                access.getRegistry(RegistryKey.TRIM_PATTERN),
                access.getRegistry(RegistryKey.TRIM_MATERIAL));
    }

    static void apply(
            ItemStack stack,
            KeyShopArmorTrimSpec spec,
            Registry<TrimPattern> patterns,
            Registry<TrimMaterial> materials
    ) {
        if (spec == null || !spec.configured()) {
            return;
        }
        if (spec.pattern().isEmpty() || spec.material().isEmpty()) {
            throw new IllegalArgumentException(
                    "Armor trim requires both trim.pattern and trim.material.");
        }

        ItemMeta itemMeta = stack.getItemMeta();
        if (!(itemMeta instanceof ArmorMeta armorMeta)) {
            throw new IllegalArgumentException(
                    "Armor trim can only be applied to an armor item.");
        }

        NamespacedKey patternKey = key(spec.pattern(), "pattern");
        NamespacedKey materialKey = key(spec.material(), "material");
        TrimPattern pattern = patterns.get(patternKey);
        if (pattern == null) {
            throw new IllegalArgumentException(
                    "Unknown armor trim pattern '" + spec.pattern() + "'.");
        }
        TrimMaterial material = materials.get(materialKey);
        if (material == null) {
            throw new IllegalArgumentException(
                    "Unknown armor trim material '" + spec.material() + "'.");
        }

        armorMeta.setTrim(new ArmorTrim(material, pattern));
        if (!stack.setItemMeta(armorMeta)) {
            throw new IllegalStateException(
                    "The armor trim could not be applied to the Keyshop item.");
        }
    }

    private static NamespacedKey key(String raw, String field) {
        String normalized = raw.trim()
                .toLowerCase(Locale.ROOT)
                .replace(' ', '_')
                .replace('-', '_');
        NamespacedKey key = normalized.indexOf(':') >= 0
                ? NamespacedKey.fromString(normalized)
                : NamespacedKey.minecraft(normalized);
        if (key == null) {
            throw new IllegalArgumentException(
                    "Invalid armor trim " + field + " key '" + raw + "'.");
        }
        return key;
    }
}
