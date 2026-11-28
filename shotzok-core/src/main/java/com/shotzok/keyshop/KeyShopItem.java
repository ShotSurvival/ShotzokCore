package com.shotzok.keyshop;

import org.bukkit.Material;
import java.util.List;
import java.util.Map;

public record KeyShopItem(
        KeyShopCategory category,
        String id,
        String name,
        Material material,
        double price,
        String value,
        String permission,
        int slot,
        boolean featured,
        boolean stillBuyable,
        int amount,
        Map<String, Integer> enchantments,
        KeyShopArmorTrimSpec armorTrim,
        List<String> commands,
        /** Lore for the issued item; empty leaves the item without any. */
        List<String> itemLore,
        /**
         * Hides the enchantment list on the issued item while keeping its
         * glint, so a gear piece can advertise what it does in its own words
         * instead of a wall of levels.
         */
        boolean hideEnchantments,
        /**
         * Hours the issued item stays valid, or 0 to never expire. Stamped as
         * an absolute instant at purchase, so it keeps counting down while the
         * owner is offline and wherever the item is stored.
         */
        int expiresAfterHours,
        /**
         * Blocks the issued item may break before it is spent, or 0 for no
         * budget. Signed at purchase like the expiry, but unlike the expiry
         * the running tally lives outside the signature, because a value that
         * changes on every swing cannot be signed once.
         *
         * <p>Independent of {@link #expiresAfterHours}: a product may carry
         * either, both - in which case whichever runs out first ends it - or
         * neither.
         */
        int expiresAfterBlocks,
        /**
         * Whether new purchases are delivered as an exact vanilla stack.
         *
         * <p>This is restricted to plain stackable commodities: no enchants,
         * trim, issued lore, commands, expiry or block budget. The configured
         * name remains presentation-only in the shop. Existing signed copies
         * keep their legacy provenance template and remain verifiable.
         */
        boolean stackWithVanilla
) {
}
