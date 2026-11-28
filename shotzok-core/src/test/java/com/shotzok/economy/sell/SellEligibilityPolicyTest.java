package com.shotzok.economy.sell;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.keyshop.provenance.KeyShopProvenanceService;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.BundleContents;
import io.papermc.paper.datacomponent.item.ChargedProjectiles;
import io.papermc.paper.datacomponent.item.ItemContainerContents;
import java.util.EnumMap;
import java.util.List;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.block.BlockState;
import org.bukkit.block.EntityBlockStorage;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class SellEligibilityPolicyTest {
    private static final String FINGERPRINT = "e".repeat(64);
    private static SellPriceSnapshot prices;

    @BeforeAll
    static void installPaperRegistry() {
        PaperRegistryTestBootstrap.install();
        EnumMap<Material, MoneyAmount> catalogue = new EnumMap<>(Material.class);
        catalogue.put(Material.STONE, MoneyAmount.ofCents(1));
        prices = new SellPriceSnapshot(catalogue, FINGERPRINT);
    }

    @Test
    void ordinaryUnnamedItemIsSellable() {
        SellEligibilityPolicy.Result result =
                new SellEligibilityPolicy(null).evaluate(ordinaryStack(), prices);

        assertTrue(result.sellable());
        assertEquals("", result.failureCode());
    }

    @Test
    void ominousItemNameCannotHideAnAnvilDisplayName() {
        ItemStack stack = ordinaryStack();
        when(stack.getType()).thenReturn(Material.WHITE_BANNER);
        ItemMeta meta = mock(ItemMeta.class);
        when(stack.getItemMeta()).thenReturn(meta);
        when(meta.hasItemName()).thenReturn(true);
        when(meta.itemName()).thenReturn(Component.translatable("block.minecraft.ominous_banner"));
        when(meta.hasDisplayName()).thenReturn(true);
        when(meta.displayName()).thenReturn(Component.text("Renamed protected item"));
        assertFalse(new SellEligibilityPolicy(null).hasAllowedName(stack));
    }

    @Test
    void customNameIsRejectedWithoutAuthenticatedKeyshopProvenance() {
        ItemStack stack = ordinaryStack();
        ItemMeta meta = mock(ItemMeta.class);
        when(meta.hasDisplayName()).thenReturn(true);
        when(stack.getItemMeta()).thenReturn(meta);

        SellEligibilityPolicy.Result result =
                new SellEligibilityPolicy(null).evaluate(stack, prices);

        assertFalse(result.sellable());
        assertEquals("CUSTOM_NAME", result.failureCode());
    }

    @Test
    void exactCurrentAuthenticatedKeyshopTemplateMayCarryItsIssuedName() {
        ItemStack stack = ordinaryStack();
        ItemMeta meta = mock(ItemMeta.class);
        when(meta.hasItemName()).thenReturn(true);
        when(stack.getItemMeta()).thenReturn(meta);
        KeyShopProvenanceService provenance =
                mock(KeyShopProvenanceService.class);
        when(provenance.verifyCurrent(stack)).thenReturn(true);

        SellEligibilityPolicy.Result result =
                new SellEligibilityPolicy(provenance).evaluate(stack, prices);

        assertTrue(result.sellable());
        assertEquals("", result.failureCode());
    }

    @Test
    void vanillaOminousBannerNameIsNotTreatedAsAnAnvilRename() {
        ItemStack stack = mock(ItemStack.class);
        when(stack.getType()).thenReturn(Material.WHITE_BANNER);
        when(stack.getAmount()).thenReturn(1);
        ItemMeta meta = mock(ItemMeta.class);
        when(meta.hasItemName()).thenReturn(true);
        when(meta.itemName()).thenReturn(Component.translatable(
                "block.minecraft.ominous_banner"));
        when(stack.getItemMeta()).thenReturn(meta);
        EnumMap<Material, MoneyAmount> catalogue = new EnumMap<>(Material.class);
        catalogue.put(Material.WHITE_BANNER, MoneyAmount.ofCents(1));

        SellEligibilityPolicy.Result result = new SellEligibilityPolicy(null)
                .evaluate(stack, new SellPriceSnapshot(catalogue, FINGERPRINT));

        assertTrue(result.sellable());
        assertEquals("", result.failureCode());
    }

    @Test
    void legacyOminousBannerDisplayNameIsAlsoAllowed() {
        ItemStack stack = mock(ItemStack.class);
        when(stack.getType()).thenReturn(Material.WHITE_BANNER);
        when(stack.getAmount()).thenReturn(1);
        ItemMeta meta = mock(ItemMeta.class);
        when(meta.hasDisplayName()).thenReturn(true);
        when(meta.displayName()).thenReturn(Component.translatable(
                "block.minecraft.ominous_banner"));
        when(stack.getItemMeta()).thenReturn(meta);
        EnumMap<Material, MoneyAmount> catalogue = new EnumMap<>(Material.class);
        catalogue.put(Material.WHITE_BANNER, MoneyAmount.ofCents(1));

        SellEligibilityPolicy.Result result = new SellEligibilityPolicy(null)
                .evaluate(stack, new SellPriceSnapshot(catalogue, FINGERPRINT));

        assertTrue(result.sellable());
    }

    @Test
    void otherExplicitBannerItemNamesRemainRejected() {
        ItemStack stack = mock(ItemStack.class);
        when(stack.getType()).thenReturn(Material.WHITE_BANNER);
        when(stack.getAmount()).thenReturn(1);
        ItemMeta meta = mock(ItemMeta.class);
        when(meta.hasItemName()).thenReturn(true);
        when(meta.itemName()).thenReturn(Component.text("Forged banner"));
        when(stack.getItemMeta()).thenReturn(meta);
        EnumMap<Material, MoneyAmount> catalogue = new EnumMap<>(Material.class);
        catalogue.put(Material.WHITE_BANNER, MoneyAmount.ofCents(1));

        SellEligibilityPolicy.Result result = new SellEligibilityPolicy(null)
                .evaluate(stack, new SellPriceSnapshot(catalogue, FINGERPRINT));

        assertFalse(result.sellable());
        assertEquals("CUSTOM_NAME", result.failureCode());
    }

    @Test
    void modernContainerBundleAndProjectileComponentsAreRejectedWhenNonEmpty() {
        ItemStack nested = mock(ItemStack.class);
        when(nested.getType()).thenReturn(Material.DIRT);
        when(nested.getAmount()).thenReturn(1);

        ItemStack containerStack = ordinaryStack();
        ItemContainerContents container = mock(ItemContainerContents.class);
        when(container.contents()).thenReturn(List.of(nested));
        when(containerStack.getData(DataComponentTypes.CONTAINER)).thenReturn(container);

        ItemStack bundleStack = ordinaryStack();
        BundleContents bundle = mock(BundleContents.class);
        when(bundle.contents()).thenReturn(List.of(nested));
        when(bundleStack.getData(DataComponentTypes.BUNDLE_CONTENTS)).thenReturn(bundle);

        ItemStack crossbowStack = ordinaryStack();
        ChargedProjectiles projectiles = mock(ChargedProjectiles.class);
        when(projectiles.projectiles()).thenReturn(List.of(nested));
        when(crossbowStack.getData(DataComponentTypes.CHARGED_PROJECTILES)).thenReturn(projectiles);

        SellEligibilityPolicy policy = new SellEligibilityPolicy(null);
        assertEquals("NON_EMPTY_CONTAINER", policy.evaluate(containerStack, prices).failureCode());
        assertEquals("NON_EMPTY_CONTAINER", policy.evaluate(bundleStack, prices).failureCode());
        assertEquals("NON_EMPTY_CONTAINER", policy.evaluate(crossbowStack, prices).failureCode());
    }

    @Test
    void unresolvedContainerLootAndStoredEntitiesAreRejected() {
        ItemStack lootStack = ordinaryStack();
        when(lootStack.hasData(DataComponentTypes.CONTAINER_LOOT)).thenReturn(true);

        ItemStack entityStorageStack = ordinaryStack();
        BlockStateMeta meta = mock(BlockStateMeta.class);
        BlockState state = mock(
                BlockState.class,
                withSettings().extraInterfaces(EntityBlockStorage.class));
        when(((EntityBlockStorage<?>) state).getEntityCount()).thenReturn(1);
        when(meta.getBlockState()).thenReturn(state);
        when(entityStorageStack.getItemMeta()).thenReturn(meta);

        SellEligibilityPolicy policy = new SellEligibilityPolicy(null);
        assertEquals("NON_EMPTY_CONTAINER", policy.evaluate(lootStack, prices).failureCode());
        assertEquals("NON_EMPTY_CONTAINER", policy.evaluate(entityStorageStack, prices).failureCode());
    }

    @Test
    void unreadableModernComponentsFailClosed() {
        ItemStack stack = ordinaryStack();
        when(stack.getData(DataComponentTypes.CONTAINER))
                .thenThrow(new IllegalStateException("component decoder unavailable"));

        SellEligibilityPolicy.Result result =
                new SellEligibilityPolicy(null).evaluate(stack, prices);

        assertFalse(result.sellable());
        assertEquals("UNSAFE_ITEM_DATA", result.failureCode());
    }

    @Test
    void anvilClearedKeyshopGearMustStillVerifyToBeSold() {
        // The issued name was cleared in an anvil: nothing looks renamed any
        // more, but the provenance tags remain and the signature is broken.
        ItemStack stack = ordinaryStack();
        org.bukkit.persistence.PersistentDataContainer data =
                mock(org.bukkit.persistence.PersistentDataContainer.class);
        when(data.has(org.mockito.ArgumentMatchers.any(org.bukkit.NamespacedKey.class)))
                .thenAnswer(call -> ((org.bukkit.NamespacedKey) call.getArgument(0))
                        .getKey().equals("keyshop_provenance_signature"));
        when(stack.getPersistentDataContainer()).thenReturn(data);
        KeyShopProvenanceService provenance = mock(KeyShopProvenanceService.class);
        when(provenance.verifyCurrent(stack)).thenReturn(false);

        assertEquals("CUSTOM_NAME",
                new SellEligibilityPolicy(provenance).evaluate(stack, prices).failureCode());
        assertEquals("CUSTOM_NAME",
                new SellEligibilityPolicy(null).evaluate(stack, prices).failureCode());

        when(provenance.verifyCurrent(stack)).thenReturn(true);
        assertTrue(new SellEligibilityPolicy(provenance).evaluate(stack, prices).sellable());
    }

    private ItemStack ordinaryStack() {
        ItemStack stack = mock(ItemStack.class);
        when(stack.getType()).thenReturn(Material.STONE);
        when(stack.getAmount()).thenReturn(1);
        return stack;
    }
}
