package com.shotzok.economy.auction;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.money.ShotzokMoneyModule;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import com.shotzok.settings.ClientSupport;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Second audit round: callbacks that outlive a connection, expired escrow
 * gear whose completion does not commit, PREPARING recovery, the index
 * resync, purchase-barrier refusal and the formerly hardcoded strings.
 */
class AuctionStaleSessionRegressionTest {
    @TempDir Path dir;

    @BeforeAll static void bootstrap() { PaperRegistryTestBootstrap.install(); }

    // M1: a cancel/purchase callback that runs after the player left.
    @Test
    void departedPlayerNeverAcquiresABarrier() throws Exception {
        Rig rig = rig();
        when(rig.server.getPlayer(rig.owner)).thenReturn(null);
        AtomicInteger finished = new AtomicInteger();
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            deliver(rig.module, rig.player, pending(rig.owner), rig.persistence, finished);
        }
        assertFalse(rig.module.inventoryBlocked(rig.owner), "the next login must not be frozen");
        assertEquals(1, finished.get());
        verify(rig.persistence, never()).leaseDelivery(any(), any(), any());
    }

    @Test
    void leaseCallbackAfterDisconnectReleasesTheBarrier() throws Exception {
        Rig rig = rig();
        CompletableFuture<AuctionStorageResult> lease = new CompletableFuture<>();
        when(rig.persistence.leaseDelivery(any(), eq(rig.owner), any())).thenReturn(lease);
        AuctionDeliverySnapshot claim = pending(rig.owner);
        try (var bukkit = mockStatic(Bukkit.class); var stacks = mockStatic(ItemStack.class);
             var plans = mockStatic(AuctionInventoryPlan.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            ItemStack item = mock(ItemStack.class);
            stacks.when(() -> ItemStack.deserializeBytes(any(byte[].class))).thenReturn(item);
            AuctionInventoryPlan plan = mock(AuctionInventoryPlan.class);
            plans.when(() -> AuctionInventoryPlan.create(rig.inventory, item)).thenReturn(plan);
            deliver(rig.module, rig.player, claim, rig.persistence, new AtomicInteger());
            assertTrue(rig.module.inventoryBlocked(rig.owner));
            // The player leaves; onQuit ran before this and the callback is late.
            when(rig.server.getPlayer(rig.owner)).thenReturn(null);
            lease.complete(leasedResult(claim, UUID.randomUUID()));
            assertFalse(rig.module.inventoryBlocked(rig.owner));
            verify(plan, never()).apply(any());
        }
    }

    @Test
    void lateCallbacksLeaveAReplacementConnectionsBarrierAlone() throws Exception {
        Rig rig = rig();
        CompletableFuture<AuctionStorageResult> lease = new CompletableFuture<>();
        when(rig.persistence.leaseDelivery(any(), eq(rig.owner), any())).thenReturn(lease);
        AuctionDeliverySnapshot claim = pending(rig.owner);
        try (var bukkit = mockStatic(Bukkit.class); var stacks = mockStatic(ItemStack.class);
             var plans = mockStatic(AuctionInventoryPlan.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            ItemStack item = mock(ItemStack.class);
            stacks.when(() -> ItemStack.deserializeBytes(any(byte[].class))).thenReturn(item);
            plans.when(() -> AuctionInventoryPlan.create(rig.inventory, item))
                    .thenReturn(mock(AuctionInventoryPlan.class));
            deliver(rig.module, rig.player, claim, rig.persistence, new AtomicInteger());
            // The player relogged; the barrier now belongs to the new connection.
            Player replacement = mock(Player.class);
            when(replacement.getUniqueId()).thenReturn(rig.owner);
            when(replacement.isOnline()).thenReturn(true);
            when(rig.server.getPlayer(rig.owner)).thenReturn(replacement);
            lease.complete(leasedResult(claim, UUID.randomUUID()));
            assertTrue(rig.module.inventoryBlocked(rig.owner));
            rig.module.releaseBarrier(rig.player);
            assertTrue(rig.module.inventoryBlocked(rig.owner), "stale GUI release must not unlock it");
            rig.module.releaseBarrier(replacement);
            assertFalse(rig.module.inventoryBlocked(rig.owner));
            assertFalse(rig.module.isCurrent(rig.player));
            assertTrue(rig.module.isCurrent(replacement));
        }
    }

    // M2: expired escrow gear whose completion does not commit.
    @Test
    void expiredEscrowCompletionFailureDoesNotFreezeAndReplaysTheSameLease() throws Exception {
        Rig rig = rig();
        var expired = mock(com.shotzok.keyshop.expiry.ExpiredGearReaper.class);
        set(rig.module, "expiredGear", expired);
        AuctionDeliverySnapshot claim = pending(rig.owner);
        when(rig.persistence.leaseDelivery(eq(claim.deliveryId()), eq(rig.owner), any()))
                .thenAnswer(call -> CompletableFuture.completedFuture(
                        leasedResult(claim, call.getArgument(2))));
        AtomicInteger attempts = new AtomicInteger();
        when(rig.persistence.completeDelivery(eq(claim.deliveryId()), eq(rig.owner), any(), any()))
                .thenAnswer(call -> CompletableFuture.completedFuture(new AuctionStorageResult(
                        claim.deliveryId(),
                        attempts.getAndIncrement() == 0
                                ? AuctionStorageStatus.COMMIT_OUTCOME_UNKNOWN
                                : AuctionStorageStatus.APPLIED,
                        Optional.empty(), Optional.empty(), "")));
        AtomicInteger finished = new AtomicInteger();
        try (var bukkit = mockStatic(Bukkit.class); var stacks = mockStatic(ItemStack.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            ItemStack item = mock(ItemStack.class);
            stacks.when(() -> ItemStack.deserializeBytes(any(byte[].class))).thenReturn(item);
            when(expired.expired(item)).thenReturn(true);
            deliver(rig.module, rig.player, claim, rig.persistence, finished);
            assertFalse(rig.module.inventoryBlocked(rig.owner), "nothing was placed; nothing to hold");
            assertTrue(uncertain(rig.module).isEmpty());
            assertEquals(1, finished.get());

            var token = org.mockito.ArgumentCaptor.forClass(UUID.class);
            verify(rig.persistence).completeDelivery(eq(claim.deliveryId()), eq(rig.owner), token.capture(), any());
            // The row stayed LEASED; the next attempt re-presents that token.
            AuctionDeliverySnapshot stillLeased = leasedResult(claim, token.getValue()).delivery().orElseThrow();
            deliver(rig.module, rig.player, stillLeased, rig.persistence, finished);
            verify(rig.persistence, times(2)).completeDelivery(
                    eq(claim.deliveryId()), eq(rig.owner), eq(token.getValue()), any());
            assertFalse(rig.module.inventoryBlocked(rig.owner));
            assertEquals(2, finished.get());
        }
    }

    // L2: one ambiguous PREPARING row no longer stops the rest of recovery.
    @Test
    void ambiguousPreparingRowsDoNotSkipLaterRowsOrClaims() throws Exception {
        Rig rig = rig();
        when(rig.inventory.getStorageContents()).thenReturn(new ItemStack[0]);
        when(rig.persistence.claims(rig.owner, 100))
                .thenReturn(CompletableFuture.completedFuture(List.of()));
        AuctionListingSnapshot first = mock(AuctionListingSnapshot.class);
        AuctionListingSnapshot second = mock(AuctionListingSnapshot.class);
        for (AuctionListingSnapshot listing : List.of(first, second)) {
            when(listing.listingId()).thenReturn(UUID.randomUUID());
            when(listing.itemBytes()).thenReturn(new byte[] {1});
        }
        Method recover = ShotzokAuctionModule.class.getDeclaredMethod("recoverPreparing",
                Player.class, List.class, int.class, AuctionPersistenceService.class);
        recover.setAccessible(true);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            recover.invoke(rig.module, rig.player, List.of(first, second), 0, rig.persistence);
        }
        verify(second, atLeastOnce()).itemBytes();
        verify(rig.persistence).claims(rig.owner, 100);
    }

    // L1: a refused barrier must not leave the purchase session stuck.
    @Test
    void refusedPurchaseBarrierResetsProcessing() throws Exception {
        try (var bukkit = mockStatic(Bukkit.class); var bridges = mockStatic(AuctionSignInputBridges.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            ShotzokCorePlugin plugin = controllerPlugin(bridges);
            AuctionConfig config = controllerConfig();
            AuctionPersistenceService store = mock(AuctionPersistenceService.class);
            ShotzokMoneyModule money = mock(ShotzokMoneyModule.class);
            when(money.auctionPersistence()).thenReturn(Optional.of(store));
            ShotzokAuctionModule module = mock(ShotzokAuctionModule.class);
            when(module.acquireBarrier(any())).thenReturn(false);
            try (var controller = new AuctionPublicGuiController(plugin, money, module, config,
                    new NamespacedKey("test", "projection"), mock(ClientSupport.class), Optional::empty)) {
                Player player = mock(Player.class);
                when(player.getUniqueId()).thenReturn(UUID.randomUUID());
                Object session = guiSession();
                Method start = AuctionPublicGuiController.class.getDeclaredMethod("startPurchase",
                        Player.class, session.getClass(), AuctionListingSnapshot.class);
                start.setAccessible(true);
                start.invoke(controller, player, session, mock(AuctionListingSnapshot.class));
                AtomicBoolean processing = (AtomicBoolean) get(session, "processing");
                assertFalse(processing.get(), "confirm must stay usable and reloadSafe true");
                verify(config).message(AuctionMessageKey.STORAGE_UNAVAILABLE);
                verify(store, never()).listing(any());
                assertTrue(controller.reloadSafe());
            }
        }
    }

    // L3: resync failures, recovery announcements and superseded page chains.
    @Test
    void refreshResyncFailureKeepsServingButRecoveryRebuildDoesNot() throws Exception {
        try (var bukkit = mockStatic(Bukkit.class); var bridges = mockStatic(AuctionSignInputBridges.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            ShotzokCorePlugin plugin = controllerPlugin(bridges);
            AuctionPersistenceService store = mock(AuctionPersistenceService.class);
            when(store.activeListings(any())).thenReturn(
                    CompletableFuture.failedFuture(new java.sql.SQLException("busy")));
            ShotzokMoneyModule money = mock(ShotzokMoneyModule.class);
            when(money.auctionPersistence()).thenReturn(Optional.of(store));
            try (var controller = new AuctionPublicGuiController(plugin, money,
                    mock(ShotzokAuctionModule.class), controllerConfig(),
                    new NamespacedKey("test", "projection"), mock(ClientSupport.class), Optional::empty)) {
                Method rebuild = AuctionPublicGuiController.class.getDeclaredMethod(
                        "rebuildIndex", UUID.class, Runnable.class, boolean.class);
                rebuild.setAccessible(true);
                set(controller, "indexReady", true);
                set(controller, "readyAnnounced", true);
                rebuild.invoke(controller, null, null, true);
                assertTrue((boolean) get(controller, "indexReady"), "a Refresh resync failure keeps serving");
                assertFalse(((AtomicBoolean) get(controller, "rebuilding")).get());

                rebuild.invoke(controller, null, null, false);
                assertFalse((boolean) get(controller, "indexReady"));
                assertFalse((boolean) get(controller, "readyAnnounced"));
            }
        }
    }

    @Test
    void uncertainPurchaseRebuildIsAnnouncedAgainAndStaleChainsStop() throws Exception {
        try (var bukkit = mockStatic(Bukkit.class); var bridges = mockStatic(AuctionSignInputBridges.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            ShotzokCorePlugin plugin = controllerPlugin(bridges);
            AuctionPersistenceService store = mock(AuctionPersistenceService.class);
            CompletableFuture<List<AuctionListingSnapshot>> first = new CompletableFuture<>();
            CompletableFuture<List<AuctionListingSnapshot>> second = new CompletableFuture<>();
            when(store.activeListings(any())).thenReturn(first, second);
            ShotzokMoneyModule money = mock(ShotzokMoneyModule.class);
            when(money.auctionPersistence()).thenReturn(Optional.of(store));
            try (var controller = new AuctionPublicGuiController(plugin, money,
                    mock(ShotzokAuctionModule.class), controllerConfig(),
                    new NamespacedKey("test", "projection"), mock(ClientSupport.class), Optional::empty)) {
                Method rebuild = AuctionPublicGuiController.class.getDeclaredMethod(
                        "rebuildIndex", UUID.class, Runnable.class, boolean.class);
                rebuild.setAccessible(true);
                Method fail = AuctionPublicGuiController.class.getDeclaredMethod(
                        "failIndex", String.class, Throwable.class);
                fail.setAccessible(true);
                set(controller, "indexReady", true);
                set(controller, "readyAnnounced", true);
                // COMMIT_OUTCOME_UNKNOWN recovery rebuild.
                rebuild.invoke(controller, null, null, false);
                assertFalse((boolean) get(controller, "readyAnnounced"), "recovery is logged at INFO again");
                // indexed() hit capacity mid-rebuild; a new rebuild starts.
                fail.invoke(controller, "capacity", null);
                rebuild.invoke(controller, null, null, false);
                first.complete(List.of());
                assertFalse((boolean) get(controller, "indexReady"), "the superseded chain must not install");
                assertTrue(((AtomicBoolean) get(controller, "rebuilding")).get());
                second.complete(List.of());
                assertTrue((boolean) get(controller, "indexReady"));
                assertFalse(((AtomicBoolean) get(controller, "rebuilding")).get());
            }
        }
    }

    // L4: the replayed cash-checkout purchase finds its own delivery.
    @Test
    void replayedPurchaseFindsOnlyItsOwnBuyerDelivery() {
        UUID buyer = UUID.randomUUID();
        UUID listing = UUID.randomUUID();
        AuctionPurchaseRequest request = new AuctionPurchaseRequest(
                UUID.randomUUID(), listing, 1, buyer);
        AuctionDeliverySnapshot sellerReturn = delivery(buyer, listing, AuctionDeliveryKind.SELLER_RETURN);
        AuctionDeliverySnapshot otherPurchase = delivery(buyer, UUID.randomUUID(), AuctionDeliveryKind.BUYER_PURCHASE);
        AuctionDeliverySnapshot mine = delivery(buyer, listing, AuctionDeliveryKind.BUYER_PURCHASE);
        assertSame(mine, AuctionPublicGuiController.purchasedDelivery(
                List.of(sellerReturn, otherPurchase, mine), request));
        assertNull(AuctionPublicGuiController.purchasedDelivery(
                List.of(sellerReturn, otherPurchase), request));
    }

    // L5: formerly hardcoded strings.
    @Test
    void uiTextDefaultsMatchFormerHardcodedTextAndOwnerValuesWin() throws Exception {
        assertEquals(AuctionUiText.DEFAULTS,
                AuctionConfigLoader.uiText(new YamlConfiguration(), Logger.getAnonymousLogger()));
        assertEquals("<green>●", AuctionUiText.DEFAULTS.marker(true));
        assertEquals("<dark_gray>○", AuctionUiText.DEFAULTS.marker(false));
        assertEquals("<gray>Purchased delivery",
                AuctionUiText.DEFAULTS.claimLabel(AuctionDeliveryKind.BUYER_PURCHASE));
        assertEquals("<gray>Seller return",
                AuctionUiText.DEFAULTS.claimLabel(AuctionDeliveryKind.SELLER_RETURN));

        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("browse.selected-marker", "&a>");
        yaml.set("browse.unselected-marker", "   ");
        yaml.set("yours.claim-labels.purchased", "&7Gekocht");
        yaml.set("yours.claim-labels.seller-return", List.of("not", "text"));
        AuctionUiText loaded = AuctionConfigLoader.uiText(yaml, Logger.getAnonymousLogger());
        assertEquals("&a>", loaded.selectedMarker());
        assertEquals(AuctionUiText.DEFAULTS.unselectedMarker(), loaded.unselectedMarker());
        assertEquals("&7Gekocht", loaded.purchasedClaimLabel());
        assertEquals(AuctionUiText.DEFAULTS.sellerReturnClaimLabel(), loaded.sellerReturnClaimLabel());
    }

    @Test
    void listingDurationUsesConfiguredCountdownSuffixes() {
        AuctionListingDisplayConfig shipped = display("h", "s");
        assertEquals("24h", ShotzokAuctionModule.durationText(Duration.ofHours(24), shipped));
        assertEquals("90s", ShotzokAuctionModule.durationText(Duration.ofSeconds(90), shipped));
        AuctionListingDisplayConfig custom = display("u", "sec");
        assertEquals("24u", ShotzokAuctionModule.durationText(Duration.ofHours(24), custom));
        assertEquals("90sec", ShotzokAuctionModule.durationText(Duration.ofSeconds(90), custom));
    }

    // ---- fixtures ----

    private record Rig(ShotzokAuctionModule module, Player player, UUID owner, Server server,
                       AuctionPersistenceService persistence, PlayerInventory inventory) {
    }

    private Rig rig() throws Exception {
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        when(plugin.getName()).thenReturn("ShotzokCore");
        when(plugin.namespace()).thenReturn("shotzokcore");
        when(plugin.getDataFolder()).thenReturn(dir.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(plugin.isEnabled()).thenReturn(true);
        Server server = mock(Server.class);
        when(plugin.getServer()).thenReturn(server);
        AuctionPersistenceService persistence = mock(AuctionPersistenceService.class);
        ShotzokMoneyModule money = mock(ShotzokMoneyModule.class);
        when(money.auctionPersistence()).thenReturn(Optional.of(persistence));
        ShotzokAuctionModule module = new ShotzokAuctionModule(plugin, money,
                null, mock(ClientSupport.class), Optional::empty);
        set(module, "expiredGear", mock(com.shotzok.keyshop.expiry.ExpiredGearReaper.class));
        AuctionConfig config = mock(AuctionConfig.class, RETURNS_DEEP_STUBS);
        when(config.message(any())).thenReturn(new AuctionMessage("", AuctionMessageDelivery.DISABLED));
        set(module, "config", config);
        Player player = mock(Player.class);
        UUID owner = UUID.randomUUID();
        when(player.getUniqueId()).thenReturn(owner);
        when(player.isOnline()).thenReturn(true);
        when(server.getPlayer(owner)).thenReturn(player);
        PlayerInventory inventory = mock(PlayerInventory.class);
        when(player.getInventory()).thenReturn(inventory);
        when(player.getPersistentDataContainer()).thenReturn(mock(PersistentDataContainer.class));
        return new Rig(module, player, owner, server, persistence, inventory);
    }

    private ShotzokCorePlugin controllerPlugin(
            org.mockito.MockedStatic<AuctionSignInputBridges> bridges) {
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        when(plugin.getDataFolder()).thenReturn(dir.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(plugin.isEnabled()).thenReturn(true);
        when(plugin.uiPreferences()).thenReturn(new com.shotzok.core.preference.PlayerUiPreferenceStore(
                dir.resolve("ui-preferences.yml"), Logger.getAnonymousLogger()));
        bridges.when(() -> AuctionSignInputBridges.create(plugin)).thenReturn(mock(AuctionSignInputBridge.class));
        return plugin;
    }

    private static AuctionConfig controllerConfig() {
        AuctionConfig config = mock(AuctionConfig.class, RETURNS_DEEP_STUBS);
        when(config.search().maximumQueryLength()).thenReturn(120);
        when(config.search().maximumTokens()).thenReturn(8);
        when(config.search().maximumIndexedListings()).thenReturn(1000);
        when(config.search().rebuildBatchSize()).thenReturn(100);
        when(config.search().aliases()).thenReturn(Map.of());
        when(config.message(any())).thenReturn(new AuctionMessage("", AuctionMessageDelivery.DISABLED));
        return config;
    }

    private static Object guiSession() throws Exception {
        Class<?> type = Class.forName(AuctionPublicGuiController.class.getName() + "$GuiSession");
        Constructor<?> constructor = type.getDeclaredConstructor(UUID.class, AuctionGuiType.class,
                Inventory.class, AuctionBrowseContext.class, AuctionBrowseContext.class,
                AuctionYoursFilter.class);
        constructor.setAccessible(true);
        return constructor.newInstance(UUID.randomUUID(), AuctionGuiType.PURCHASE_CONFIRM,
                mock(Inventory.class), null, null, AuctionYoursFilter.ACTIVE);
    }

    private static void deliver(ShotzokAuctionModule module, Player player, AuctionDeliverySnapshot claim,
            AuctionPersistenceService persistence, AtomicInteger finished) throws Exception {
        Method deliver = ShotzokAuctionModule.class.getDeclaredMethod("deliverClaim", Player.class,
                AuctionDeliverySnapshot.class, AuctionPersistenceService.class, boolean.class, boolean.class,
                Runnable.class);
        deliver.setAccessible(true);
        deliver.invoke(module, player, claim, persistence, false, false, (Runnable) finished::incrementAndGet);
    }

    private static AuctionDeliverySnapshot pending(UUID owner) {
        return delivery(owner, UUID.randomUUID(), AuctionDeliveryKind.SELLER_RETURN);
    }

    private static AuctionDeliverySnapshot delivery(UUID owner, UUID listing, AuctionDeliveryKind kind) {
        byte[] hash = new byte[32];
        hash[0] = 7;
        return new AuctionDeliverySnapshot(UUID.randomUUID(), listing, owner, kind,
                AuctionDeliveryState.PENDING, new byte[] {7}, hash, Optional.empty(), Instant.now(), "");
    }

    private static AuctionStorageResult leasedResult(AuctionDeliverySnapshot claim, UUID token) {
        AuctionDeliverySnapshot leased = new AuctionDeliverySnapshot(claim.deliveryId(), claim.listingId(),
                claim.ownerId(), claim.kind(), AuctionDeliveryState.LEASED, claim.itemBytes(),
                claim.itemSha256(), Optional.of(token), claim.createdAt(), "");
        return new AuctionStorageResult(claim.deliveryId(), AuctionStorageStatus.APPLIED,
                Optional.empty(), Optional.of(leased), "");
    }

    private static AuctionListingDisplayConfig display(String hour, String second) {
        return new AuctionListingDisplayConfig("<white>Price: %price%", "<white>Seller: %seller%",
                "<white>Time Left: %time_left%", "<white>Worth: %worth%", "Unknown",
                AuctionWorthUnavailablePolicy.N_A, "N/A", 20L, " ", "d", hour, "m", second);
    }

    @SuppressWarnings("unchecked")
    private static Set<UUID> uncertain(Object module) throws Exception {
        return (Set<UUID>) get(module, "uncertainDeliveries");
    }

    private static Object get(Object object, String name) throws Exception {
        Field field = object.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(object);
    }

    private static void set(Object object, String name, Object value) throws Exception {
        Field field = object.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(object, value);
    }
}
