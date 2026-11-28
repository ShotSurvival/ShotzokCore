package com.shotzok.economy.sell;

import com.shotzok.keyshop.provenance.KeyShopProvenanceService;
import io.papermc.paper.block.TileStateInventoryHolder;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.BundleContents;
import io.papermc.paper.datacomponent.item.ChargedProjectiles;
import io.papermc.paper.datacomponent.item.ItemContainerContents;
import java.util.Objects;
import net.kyori.adventure.text.TranslatableComponent;
import org.bukkit.block.Container;
import org.bukkit.block.EntityBlockStorage;
import org.bukkit.block.BlockState;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.ItemMeta;

/** Pure, material-price eligibility gate used before any item is reserved. */
public final class SellEligibilityPolicy {
    private final KeyShopProvenanceService keyShopProvenance;

    public SellEligibilityPolicy(KeyShopProvenanceService keyShopProvenance) {
        this.keyShopProvenance = keyShopProvenance;
    }

    public Result evaluate(ItemStack stack, SellPriceSnapshot prices) {
        Objects.requireNonNull(prices, "prices");
        if (stack == null || stack.getType().isAir() || stack.getAmount() <= 0) {
            return Result.rejected("AIR");
        }
        try {
            prices.unitPrice(stack.getType());
        } catch (IllegalArgumentException exception) {
            return Result.rejected("MISSING_PRICE");
        }

        try {
            ItemMeta meta = stack.getItemMeta();
            if (com.shotzok.economy.bank.CashItems.contains(stack)) return Result.rejected("CASH_ITEM");
            if (!hasAllowedName(stack)) {
                return Result.rejected("CUSTOM_NAME");
            }
            if (containsHiddenContents(stack, meta)) {
                return Result.rejected("NON_EMPTY_CONTAINER");
            }
        } catch (RuntimeException | LinkageError exception) {
            // Unknown or unreadable components must never turn into destructive sell eligibility.
            return Result.rejected("UNSAFE_ITEM_DATA");
        }
        return Result.allowed();
    }

    /** Also applied to the shell before expanding a shulker selection. */
    boolean hasAllowedName(ItemStack stack) {
        try {
            if (com.shotzok.economy.bank.CashItems.contains(stack)) return false;
            ItemMeta meta = stack.getItemMeta();
            if (meta != null && isVanillaOminousBannerName(stack, meta)) return true;
            boolean named = stack.hasData(DataComponentTypes.CUSTOM_NAME)
                    || meta != null && (meta.hasDisplayName() || meta.hasItemName());
            // An unnamed item still carrying Keyshop tags (an anvil cleared
            // the issued name) must verify exactly like a named one.
            boolean claimsKeyshop = named
                    || KeyShopProvenanceService.carriesProvenanceTags(stack);
            return !claimsKeyshop
                    || keyShopProvenance != null && keyShopProvenance.verifyCurrent(stack);
        } catch (RuntimeException | LinkageError exception) {
            return false;
        }
    }

    private boolean isVanillaOminousBannerName(ItemStack stack, ItemMeta meta) {
        if (stack.getType() != org.bukkit.Material.WHITE_BANNER) {
            return false;
        }
        // Minecraft's built-in raid banner translation can surface as either
        // CUSTOM_NAME or ITEM_NAME depending on its conversion path.
        return (meta.hasItemName() || meta.hasDisplayName())
                && (!meta.hasItemName() || vanillaBannerName(meta.itemName()))
                && (!meta.hasDisplayName() || vanillaBannerName(meta.displayName()));
    }

    private boolean vanillaBannerName(net.kyori.adventure.text.Component name) {
        return name instanceof TranslatableComponent translated
                && translated.key().equals("block.minecraft.ominous_banner")
                && translated.children().isEmpty() && translated.arguments().isEmpty();
    }

    private boolean containsHiddenContents(ItemStack stack, ItemMeta meta) {
        ItemContainerContents container = stack.getData(DataComponentTypes.CONTAINER);
        if (container != null && containsItems(container.contents())) {
            return true;
        }
        BundleContents bundleContents = stack.getData(DataComponentTypes.BUNDLE_CONTENTS);
        if (bundleContents != null && containsItems(bundleContents.contents())) {
            return true;
        }
        ChargedProjectiles projectiles = stack.getData(DataComponentTypes.CHARGED_PROJECTILES);
        if (projectiles != null && containsItems(projectiles.projectiles())) {
            return true;
        }
        if (stack.hasData(DataComponentTypes.CONTAINER_LOOT)) {
            return true;
        }
        if (meta instanceof BundleMeta bundle && !bundle.getItems().isEmpty()) {
            return true;
        }
        if (meta instanceof BlockStateMeta blockStateMeta) {
            BlockState state = blockStateMeta.getBlockState();
            if (state instanceof EntityBlockStorage<?> entityStorage
                    && entityStorage.getEntityCount() > 0) {
                return true;
            }
            if (state instanceof TileStateInventoryHolder inventoryHolder
                    && containsItems(inventoryHolder.getSnapshotInventory().getStorageContents())) {
                return true;
            }
            if (state instanceof Container legacyContainer
                    && containsItems(legacyContainer.getInventory().getStorageContents())) {
                return true;
            }
        }
        return false;
    }

    private boolean containsItems(Iterable<ItemStack> items) {
        for (ItemStack item : items) {
            if (item != null && !item.getType().isAir() && item.getAmount() > 0) {
                return true;
            }
        }
        return false;
    }

    private boolean containsItems(ItemStack[] items) {
        return java.util.Arrays.stream(items)
                .anyMatch(item -> item != null && !item.getType().isAir() && item.getAmount() > 0);
    }

    public record Result(boolean sellable, String failureCode) {
        public Result {
            failureCode = failureCode == null ? "" : failureCode;
            if (sellable == !failureCode.isEmpty()) {
                throw new IllegalArgumentException("Sell eligibility result is inconsistent.");
            }
        }

        static Result allowed() {
            return new Result(true, "");
        }

        static Result rejected(String failureCode) {
            return new Result(false, failureCode);
        }
    }
}
