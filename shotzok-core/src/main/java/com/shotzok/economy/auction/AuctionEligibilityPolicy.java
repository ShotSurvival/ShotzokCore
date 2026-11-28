package com.shotzok.economy.auction;

import com.shotzok.keyshop.provenance.KeyShopProvenanceService;
import io.papermc.paper.datacomponent.DataComponentTypes;
import java.util.Objects;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

public final class AuctionEligibilityPolicy {
    private final KeyShopProvenanceService keyShopProvenance;
    private final com.shotzok.keyshop.expiry.ExpiredGearReaper expiredGear;

    public AuctionEligibilityPolicy(KeyShopProvenanceService keyShopProvenance) {
        this.keyShopProvenance = keyShopProvenance;
        this.expiredGear =
                new com.shotzok.keyshop.expiry.ExpiredGearReaper(keyShopProvenance);
    }

    public Result evaluate(ItemStack stack, int maximumSerializedBytes) {
        if (maximumSerializedBytes < 1) {
            throw new IllegalArgumentException("maximumSerializedBytes");
        }
        if (stack == null || stack.getType().isAir() || stack.getAmount() < 1) {
            return Result.rejected("EMPTY_HAND");
        }
        try {
            if (com.shotzok.economy.bank.CashItems.contains(stack)) return Result.rejected("CASH_ITEM");
            ItemMeta meta = stack.getItemMeta();
            boolean explicitlyNamed = meta != null
                    && (meta.hasDisplayName() || meta.hasItemName()
                    || stack.isDataOverridden(DataComponentTypes.CUSTOM_NAME)
                    || stack.isDataOverridden(DataComponentTypes.ITEM_NAME));
            /*
             * Split into three codes rather than one. All three still refuse
             * the listing, but "this item was never signed", "the shop no
             * longer offers this template" and "Keyshop is not up" are three
             * different problems for an owner to chase, and the single
             * CUSTOM_NAME code made them indistinguishable in the log.
             */
            if (explicitlyNamed) {
                if (keyShopProvenance == null) {
                    return Result.rejected("CUSTOM_NAME_NO_PROVENANCE");
                }
                if (!keyShopProvenance.verify(stack)) {
                    return Result.rejected("CUSTOM_NAME_UNSIGNED");
                }
                if (!keyShopProvenance.verifyCurrent(stack)) {
                    return Result.rejected("CUSTOM_NAME_STALE_TEMPLATE");
                }
            } else if (KeyShopProvenanceService.carriesProvenanceTags(stack)) {
                /*
                 * Unnamed but claiming to be Keyshop gear: an anvil that
                 * cleared the issued name leaves the tags and breaks the
                 * signature, which would otherwise list timed gear that the
                 * reaper can no longer recognise as spent.
                 */
                if (keyShopProvenance == null) {
                    return Result.rejected("KEYSHOP_TAGS_NO_PROVENANCE");
                }
                if (!keyShopProvenance.verify(stack)) {
                    return Result.rejected("KEYSHOP_TAGS_UNSIGNED");
                }
                if (!keyShopProvenance.verifyCurrent(stack)) {
                    return Result.rejected("KEYSHOP_TAGS_STALE_TEMPLATE");
                }
            }
            // Timed gear whose day is up must not enter escrow at all. It would
            // otherwise be listed, be unbuyable, and come back to the seller as
            // an empty return - a worse experience than simply refusing here.
            if (expiredGear.expired(stack)) {
                return Result.rejected("EXPIRED_GEAR");
            }
            byte[] serialized = stack.serializeAsBytes();
            if (serialized.length < 1 || serialized.length > maximumSerializedBytes) {
                return Result.rejected("ITEM_TOO_LARGE");
            }
            return Result.accepted();
        } catch (RuntimeException | LinkageError exception) {
            return Result.rejected("UNSAFE_ITEM_DATA");
        }
    }

    public record Result(boolean allowed, String failureCode) {
        public Result {
            Objects.requireNonNull(failureCode, "failureCode");
            if (allowed == !failureCode.isEmpty()) {
                throw new IllegalArgumentException("Inconsistent auction eligibility result.");
            }
        }

        static Result accepted() {
            return new Result(true, "");
        }

        static Result rejected(String code) {
            return new Result(false, code);
        }
    }
}
