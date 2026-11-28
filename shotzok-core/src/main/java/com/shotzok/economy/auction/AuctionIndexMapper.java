package com.shotzok.economy.auction;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;

final class AuctionIndexMapper {
    private AuctionIndexMapper() {
    }

    static AuctionIndexedListing map(AuctionListingSnapshot listing, ItemStack item) {
        AuctionIndexedItem outer = mapItem(item);
        java.util.List<AuctionIndexedItem> contents = AuctionShulkerContents.read(item)
                .stream()
                .flatMap(java.util.Collection::stream)
                .filter(java.util.Objects::nonNull)
                .filter(content -> !content.getType().isAir() && content.getAmount() > 0)
                .map(AuctionIndexMapper::mapItem)
                .toList();
        return new AuctionIndexedListing(
                listing.listingId(),
                listing.revision(),
                listing.sellerId(),
                listing.price(),
                listing.sequence(),
                listing.createdAt(),
                outer.materialKey(),
                outer.quantity(),
                outer.searchTokens(),
                outer.categories(),
                outer.enchantments(),
                contents);
    }

    private static AuctionIndexedItem mapItem(ItemStack item) {
        String material = item.getType().getKey().toString().toLowerCase(Locale.ROOT);
        String simple = material.substring(material.indexOf(':') + 1);
        Set<String> tokens = new HashSet<>();
        tokens.add(simple);
        for (String part : simple.split("_")) {
            tokens.add(part);
            tokens.add(AuctionSearchParser.singular(part));
        }
        Set<String> categories = new HashSet<>();
        for (String category : new String[] {
                "helmet", "chestplate", "leggings", "boots",
                "sword", "pickaxe", "axe", "shovel", "hoe", "bow", "crossbow",
                "trident", "mace", "shield", "elytra", "fishing_rod", "shears",
                "shulker_box", "potion"
        }) {
            if (simple.endsWith("_" + category) || simple.equals(category)) {
                categories.add(category);
            }
        }
        Map<String, Integer> enchantments = new HashMap<>();
        for (Map.Entry<Enchantment, Integer> entry : item.getEnchantments().entrySet()) {
            enchantments.put(
                    entry.getKey().getKey().toString().toLowerCase(Locale.ROOT),
                    entry.getValue());
        }
        if (item.getItemMeta() instanceof EnchantmentStorageMeta stored) {
            for (Map.Entry<Enchantment, Integer> entry
                    : stored.getStoredEnchants().entrySet()) {
                enchantments.put(
                        entry.getKey().getKey().toString().toLowerCase(Locale.ROOT),
                        entry.getValue());
            }
        }
        return new AuctionIndexedItem(
                material,
                item.getAmount(),
                tokens,
                categories,
                enchantments);
    }
}
