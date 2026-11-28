package com.shotzok.economy.sell;

import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.keyshop.provenance.KeyShopProvenanceService;
import java.util.*;
import org.bukkit.inventory.ItemStack;

/** Shared Sell eligibility on untouched source items, before any escrow metadata. */
final class ChestSaleSelection {
    record Batch(ItemStack[] after, List<SellPreparedItem> sold) { }

    static Batch select(ItemStack[] source, SellPriceSnapshot prices, SellEligibilityPolicy policy,
                        SellShulkerTransfer shulkers, KeyShopProvenanceService provenance,
                        Set<Integer> retainedShells) {
        ItemStack[] after = ChestSalePlan.cloneItems(source);
        List<SellPreparedItem> sold = new ArrayList<>();
        for (int slot = 0; slot < source.length; slot++) {
            ItemStack item = source[slot];
            if (ChestSalePlan.empty(item)) continue;
            if (shulkers.isShulker(item)) {
                try {
                    if (!policy.hasAllowedName(item)) continue;
                    List<ItemStack> contents = shulkers.contents(item).orElseThrow();
                    boolean filled = contents.stream().anyMatch(i -> !ChestSalePlan.empty(i));
                    if (filled) {
                        retainedShells.add(slot);
                        List<ItemStack> remainder = new ArrayList<>(contents);
                        // Build locally first: unreadable shell metadata cannot produce an orphan payout.
                        List<SellPreparedItem> selected = new ArrayList<>(sold);
                        for (int inner = 0; inner < contents.size(); inner++) {
                            if (add(contents.get(inner), prices, policy, provenance, selected)) remainder.set(inner, null);
                        }
                        if (selected.size() != sold.size()) {
                            after[slot] = shulkers.withContents(item, remainder);
                            sold = selected;
                        }
                    } else if (!retainedShells.contains(slot) && add(item, prices, policy, provenance, sold)) {
                        after[slot] = null;
                    }
                } catch (RuntimeException | LinkageError unsafe) {
                    // Unreadable or oversized items remain untouched.
                }
            } else if (add(item, prices, policy, provenance, sold)) {
                after[slot] = null;
            }
        }
        return new Batch(after, List.copyOf(sold));
    }

    private static boolean add(ItemStack item, SellPriceSnapshot prices, SellEligibilityPolicy policy,
                               KeyShopProvenanceService provenance, List<SellPreparedItem> sold) {
        if (ChestSalePlan.empty(item) || sold.size() >= SellPreparedSale.MAXIMUM_NATIVE_ITEMS
                || !policy.evaluate(item, prices).sellable()
                || provenance != null && provenance.spent(item, System.currentTimeMillis())) return false;
        try {
            byte[] bytes = item.serializeAsBytes();
            if (bytes.length > SellPreparedItem.MAXIMUM_SERIALIZED_BYTES
                    || sold.stream().mapToLong(i -> i.itemBytes().length).sum() + bytes.length > SellPreparedSale.MAXIMUM_AGGREGATE_BYTES
                    || sold.stream().mapToInt(SellPreparedItem::quantity).sum() + item.getAmount() > 4096) return false;
            MoneyAmount unit = prices.unitPrice(item.getType());
            int ordinal = sold.size();
            sold.add(new SellPreparedItem(ordinal, ordinal, -1, item.getType(), item.getAmount(), bytes,
                    SellPayloadCodec.sha256(bytes), unit, MoneyAmount.ofCents(Math.multiplyExact(unit.cents(), item.getAmount()))));
            return true;
        } catch (RuntimeException | LinkageError unsafe) { return false; }
    }
}
