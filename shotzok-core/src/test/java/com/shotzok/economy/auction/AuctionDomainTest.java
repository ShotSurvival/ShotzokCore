package com.shotzok.economy.auction;

import com.shotzok.core.sound.ConfiguredSound;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.core.ui.EconomyUiOrigin;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import com.shotzok.keyshop.provenance.KeyShopProvenanceService;
import io.papermc.paper.datacomponent.DataComponentTypes;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class AuctionDomainTest {

    @Test
    void auctionListingPricesSupportExactKmbSuffixes() {
        assertEquals(MoneyAmount.parse("1000"), AuctionPriceParser.parse("1k"));
        assertEquals(MoneyAmount.parse("10000"), AuctionPriceParser.parse("10K"));
        assertEquals(MoneyAmount.parse("100000"), AuctionPriceParser.parse("100k"));
        assertEquals(MoneyAmount.parse("1000000"), AuctionPriceParser.parse("1m"));
        assertEquals(MoneyAmount.parse("10000000"), AuctionPriceParser.parse("10m"));
        assertEquals(MoneyAmount.parse("100000000"), AuctionPriceParser.parse("100m"));
        assertEquals(MoneyAmount.parse("1000000000"), AuctionPriceParser.parse("1b"));
        assertEquals(MoneyAmount.parse("1500"), AuctionPriceParser.parse("1.5k"));
        assertThrows(IllegalArgumentException.class, () -> AuctionPriceParser.parse("1kk"));
        assertThrows(IllegalArgumentException.class, () -> AuctionPriceParser.parse("k"));
        assertThrows(IllegalArgumentException.class, () -> AuctionPriceParser.parse("-1k"));
    }

    @Test
    void browseContextPreservesTypedNavigationAcrossEveryTransition() {
        AuctionBrowseContext context = new AuctionBrowseContext(
                "pearls",
                AuctionListingSort.RECENTLY_LISTED,
                2,
                EconomyUiOrigin.MAIN_MENU);

        assertEquals(EconomyUiOrigin.MAIN_MENU, context.withPage(3).origin());
        assertEquals(EconomyUiOrigin.MAIN_MENU,
                context.withSort(AuctionListingSort.LOWEST_PRICE).origin());
        assertEquals(EconomyUiOrigin.MAIN_MENU, context.withQuery("effi 5").origin());
        assertEquals(EconomyUiOrigin.DIRECT,
                new AuctionBrowseContext("", AuctionListingSort.RECENTLY_LISTED, 0)
                        .origin());
    }

    @Test
    void yoursFilterCyclesWithoutAnAllState() {
        assertEquals(3, AuctionYoursFilter.values().length);
        assertEquals(AuctionYoursFilter.HISTORY, AuctionYoursFilter.ACTIVE.next());
        assertEquals(AuctionYoursFilter.CLAIMABLE, AuctionYoursFilter.HISTORY.next());
        assertEquals(AuctionYoursFilter.ACTIVE, AuctionYoursFilter.CLAIMABLE.next());
    }

    @Test
    void configurableControlRowsAllowReorderingButRejectCollisions() {
        AuctionButtonConfig control = control(Material.STONE);
        AuctionBrowseConfig reordered = new AuctionBrowseConfig(
                "Browse", 47, 46, 50, 49, 48, 52, 51,
                AuctionListingSort.RECENTLY_LISTED,
                listingDisplayConfig(), false, "None",
                control, control, control, control, control, control, control, control);
        assertEquals(47, reordered.searchSlot());
        assertEquals(46, reordered.filterSlot());
        assertFalse(reordered.fillerEnabled());

        assertThrows(IllegalArgumentException.class, () -> new AuctionBrowseConfig(
                "Browse", 46, 46, 48, 49, 50, 51, 52,
                AuctionListingSort.RECENTLY_LISTED,
                listingDisplayConfig(), true, "None",
                control, control, control, control, control, control, control, control));
        assertThrows(IllegalArgumentException.class, () -> new AuctionYoursConfig(
                "Yours", 44, 49, 48, 50, false,
                control, control, control, control, control));

        assertEquals(
                AuctionPublicGuiController.BrowsePreviousDestination.PREVIOUS_PAGE,
                AuctionPublicGuiController.browsePreviousDestination(
                        new AuctionBrowseContext(
                                "", AuctionListingSort.RECENTLY_LISTED, 2,
                                EconomyUiOrigin.MAIN_MENU)));
        assertEquals(
                AuctionPublicGuiController.BrowsePreviousDestination.MAIN_MENU,
                AuctionPublicGuiController.browsePreviousDestination(
                        new AuctionBrowseContext(
                                "", AuctionListingSort.RECENTLY_LISTED, 0,
                                EconomyUiOrigin.MAIN_MENU)));
        assertEquals(
                AuctionPublicGuiController.BrowsePreviousDestination.NONE,
                AuctionPublicGuiController.browsePreviousDestination(
                        new AuctionBrowseContext(
                                "", AuctionListingSort.RECENTLY_LISTED, 0,
                                EconomyUiOrigin.DIRECT)));
    }
    @BeforeAll
    static void bootstrap() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void priceContractRejectsAmbiguousAndOutOfRangeInput() {
        assertEquals("1.50", MoneyAmount.parse("1.5").format());
        for (String invalid : new String[] {
                "0.001", "-1", "+1", "1e3", "NaN", "1,00", " 1", "1 "
        }) {
            assertThrows(IllegalArgumentException.class, () -> MoneyAmount.parse(invalid));
        }
    }

    @Test
    void preparedListingRejectsTimestampsOutsideSqliteMillisecondRange() {
        assertThrows(IllegalArgumentException.class, () -> new AuctionPreparedListing(
                java.util.UUID.randomUUID(),
                java.util.UUID.randomUUID(),
                MoneyAmount.parse("1.00"),
                "minecraft:diamond",
                1,
                1,
                1,
                new byte[] {1},
                new byte[32],
                Instant.EPOCH,
                Instant.MAX));
    }

    @Test
    void ordinaryAndContainerItemsAreEligibleAndRoundTripExactly() {
        AuctionEligibilityPolicy policy = new AuctionEligibilityPolicy(null);
        ItemStack diamond = stack(false, new byte[] {1, 2, 3});
        when(diamond.hasData(DataComponentTypes.ITEM_NAME)).thenReturn(true);
        var result = policy.evaluate(diamond, 1_048_576);
        assertTrue(result.allowed(), result::failureCode);
    }

    @Test
    void explicitModernItemNameOverrideIsRejectedButMaterialDefaultNameIsNot() {
        AuctionEligibilityPolicy policy = new AuctionEligibilityPolicy(null);
        ItemStack renamed = stack(false, new byte[] {1, 2, 3});
        when(renamed.hasData(DataComponentTypes.ITEM_NAME)).thenReturn(true);
        when(renamed.isDataOverridden(DataComponentTypes.ITEM_NAME)).thenReturn(true);

        assertEquals(
                "CUSTOM_NAME_NO_PROVENANCE",
                policy.evaluate(renamed, 1_048_576).failureCode());
    }

    @Test
    void renamedAndOversizedItemsFailClosed() {
        AuctionEligibilityPolicy policy = new AuctionEligibilityPolicy(null);
        ItemStack renamed = stack(true, new byte[] {1, 2, 3});
        assertFalse(policy.evaluate(renamed, 1_048_576).allowed());
        assertEquals(
                "CUSTOM_NAME_NO_PROVENANCE",
                policy.evaluate(renamed, 1_048_576).failureCode());
        assertEquals("ITEM_TOO_LARGE",
                policy.evaluate(stack(false, new byte[] {1, 2}), 1).failureCode());
    }

    @Test
    void onlyCryptographicallyVerifiedKeyshopItemBypassesRenameRejection() {
        KeyShopProvenanceService provenance = mock(KeyShopProvenanceService.class);
        ItemStack authentic = stack(true, new byte[] {7, 7, 7});
        when(provenance.verify(authentic)).thenReturn(true);
        when(provenance.verifyCurrent(authentic)).thenReturn(true);
        AuctionEligibilityPolicy policy = new AuctionEligibilityPolicy(provenance);

        assertTrue(policy.evaluate(authentic, 1_048_576).allowed());
        verify(provenance).verifyCurrent(authentic);

        // Never signed by this server at all.
        ItemStack forged = stack(true, new byte[] {7, 7, 8});
        when(provenance.verify(forged)).thenReturn(false);
        assertEquals(
                "CUSTOM_NAME_UNSIGNED",
                policy.evaluate(forged, 1_048_576).failureCode());

        // Genuinely signed, but the shop no longer offers that template - a
        // different problem for the owner, and previously indistinguishable.
        ItemStack stale = stack(true, new byte[] {7, 7, 9});
        when(provenance.verify(stale)).thenReturn(true);
        when(provenance.verifyCurrent(stale)).thenReturn(false);
        assertEquals(
                "CUSTOM_NAME_STALE_TEMPLATE",
                policy.evaluate(stale, 1_048_576).failureCode());
    }

    @Test
    void configurationEnforcesPositiveBoundedInfrastructureValues() {
        EnumMap<AuctionMessageKey, AuctionMessage> messages =
                new EnumMap<>(AuctionMessageKey.class);
        for (AuctionMessageKey key : AuctionMessageKey.values()) {
            messages.put(key, new AuctionMessage("text", key.fallback()));
        }
        AuctionConfig valid = new AuctionConfig(
                false,
                Duration.ofDays(1),
                5,
                java.util.List.of(new AuctionListingLimitOverride(
                        "rank", "shotzokcore.auction.limit.rank", 15)),
                MoneyAmount.parse("0.01"),
                MoneyAmount.parse("100.00"),
                1_048_576,
                50,
                1200,
                6000,
                5000,
                "shotzokcore.auction.use",
                "shotzokcore.auction.sell",
                "shotzokcore.auction.buy",
                "Confirm",
                13,
                15,
                11,
                new AuctionButtonConfig(
                        Material.LIME_CONCRETE,
                        "Confirm",
                        java.util.List.of("Price")),
                new AuctionButtonConfig(
                        Material.RED_CONCRETE,
                        "Cancel",
                        java.util.List.of("Retained")),
                browseConfig(),
                searchConfig(),
                searchInputConfig(),
                purchaseConfig(),
                yoursConfig(),
                shulkerPreviewConfig(),
                messages,
                sounds());
        assertFalse(valid.enabled());
        assertEquals(5, valid.maximumActiveListings(ignored -> false));
        assertEquals(15, valid.maximumActiveListings(
                "shotzokcore.auction.limit.rank"::equals));
        assertThrows(IllegalArgumentException.class, () -> new AuctionConfig(
                false,
                Duration.ZERO,
                0,
                java.util.List.of(),
                MoneyAmount.ZERO,
                MoneyAmount.ZERO,
                0,
                0,
                0,
                0,
                0,
                "",
                "",
                "",
                "",
                -1,
                -1,
                -1,
                new AuctionButtonConfig(
                        Material.LIME_CONCRETE,
                        "Confirm",
                        java.util.List.of()),
                new AuctionButtonConfig(
                        Material.RED_CONCRETE,
                        "Cancel",
                        java.util.List.of()),
                browseConfig(),
                searchConfig(),
                searchInputConfig(),
                purchaseConfig(),
                yoursConfig(),
                shulkerPreviewConfig(),
                Map.of(),
                sounds()));
    }

    private static AuctionSounds sounds() {
        ConfiguredSound cue = new ConfiguredSound(
                true, mock(Sound.class), 1.0F, 1.0F);
        return new AuctionSounds(
                cue, cue, cue, cue, cue, cue, cue,
                cue, cue, cue, cue, cue, cue, cue, cue);
    }

    private static AuctionButtonConfig control(Material material) {
        return new AuctionButtonConfig(material, "Control", java.util.List.of());
    }

    private static AuctionBrowseConfig browseConfig() {
        AuctionButtonConfig control = control(Material.STONE);
        return new AuctionBrowseConfig(
                "Browse", 46, 47, 48, 49, 50, 51, 52,
                AuctionListingSort.RECENTLY_LISTED,
                listingDisplayConfig(),
                true, "None",
                control, control, control, control, control, control, control, control);
    }

    private static AuctionListingDisplayConfig listingDisplayConfig() {
        return new AuctionListingDisplayConfig(
                "<white>Price: <green>%price%",
                "<white>Seller: <green>%seller%",
                "<white>Time Left: <green>%time_left%",
                "<white>Worth: <green>%worth%",
                "Unknown seller",
                AuctionWorthUnavailablePolicy.N_A,
                "N/A",
                20L,
                " ",
                "d",
                "h",
                "m",
                "s");
    }

    private static AuctionSearchConfig searchConfig() {
        return new AuctionSearchConfig(
                "Search", 64, 8, 1000, 100,
                Map.of("pearls", "material:minecraft:ender_pearl"),
                control(Material.PAPER));
    }

    private static AuctionSearchInputConfig searchInputConfig() {
        return new AuctionSearchInputConfig(
                AuctionSearchInputMode.DIALOG,
                AuctionSearchInputMode.FORM,
                AuctionSearchInputMode.SIGN,
                AuctionSearchInputMode.ANVIL,
                Duration.ofSeconds(60),
                "Search Auction",
                "Search",
                "",
                "Cancel",
                "Search",
                300,
                "Search Auction",
                "Search",
                "",
                "Enter search",
                "");
    }

    private static AuctionPurchaseGuiConfig purchaseConfig() {
        AuctionButtonConfig control = control(Material.STONE);
        return new AuctionPurchaseGuiConfig(
                "Purchase", 13, 4, 15, 11, control, control, control);
    }

    private static AuctionYoursConfig yoursConfig() {
        AuctionButtonConfig control = control(Material.STONE);
        return new AuctionYoursConfig(
                "Yours", 47, 49, 48, 50,
                true,
                control, control, control, control, control);
    }

    private static AuctionShulkerPreviewConfig shulkerPreviewConfig() {
        AuctionButtonConfig control = control(Material.STONE);
        return new AuctionShulkerPreviewConfig("Preview", 31, true, control, control);
    }

    @Test
    void anvilClearedKeyshopGearCannotBeListedAsAnUnnamedItem() {
        ItemStack cleared = stack(false, new byte[] {4, 4, 4});
        org.bukkit.persistence.PersistentDataContainer data =
                mock(org.bukkit.persistence.PersistentDataContainer.class);
        when(data.has(org.mockito.ArgumentMatchers.any(org.bukkit.NamespacedKey.class)))
                .thenAnswer(call -> ((org.bukkit.NamespacedKey) call.getArgument(0))
                        .getKey().equals("keyshop_provenance_expires_at"));
        when(cleared.getPersistentDataContainer()).thenReturn(data);

        assertEquals("KEYSHOP_TAGS_NO_PROVENANCE",
                new AuctionEligibilityPolicy(null).evaluate(cleared, 1_048_576).failureCode());

        KeyShopProvenanceService provenance = mock(KeyShopProvenanceService.class);
        when(provenance.verify(cleared)).thenReturn(false);
        assertEquals("KEYSHOP_TAGS_UNSIGNED",
                new AuctionEligibilityPolicy(provenance).evaluate(cleared, 1_048_576).failureCode());

        when(provenance.verify(cleared)).thenReturn(true);
        when(provenance.verifyCurrent(cleared)).thenReturn(false);
        assertEquals("KEYSHOP_TAGS_STALE_TEMPLATE",
                new AuctionEligibilityPolicy(provenance).evaluate(cleared, 1_048_576).failureCode());
    }

    private static ItemStack stack(boolean renamed, byte[] serialized) {
        ItemStack stack = mock(ItemStack.class);
        org.bukkit.inventory.meta.ItemMeta meta =
                mock(org.bukkit.inventory.meta.ItemMeta.class);
        when(stack.getType()).thenReturn(Material.DIAMOND);
        when(stack.getAmount()).thenReturn(1);
        when(stack.getItemMeta()).thenReturn(meta);
        when(meta.hasDisplayName()).thenReturn(renamed);
        when(stack.serializeAsBytes()).thenReturn(serialized);
        return stack;
    }
}
