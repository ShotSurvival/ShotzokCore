package com.shotzok.economy.auction;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.preference.PlayerUiPreferenceStore;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.ShotzokMoneyModule;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import com.shotzok.economy.sell.PlayerDataDurabilityVerifier;
import com.shotzok.settings.ClientSupport;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HashMap;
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
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Regressions for the 2026-09 Auction House audit findings. */
class AuctionAuditRegressionTest {
    private static final NamespacedKey MARKER_ID = new NamespacedKey("shotzokcore", "auction_recovery_id");
    private static final NamespacedKey MARKER_PHASE = new NamespacedKey("shotzokcore", "auction_recovery_phase");
    private static final NamespacedKey MARKER_MANIFEST = new NamespacedKey("shotzokcore", "auction_recovery_manifest");

    @TempDir Path dir;

    @BeforeAll static void bootstrap() { PaperRegistryTestBootstrap.install(); }

    // Finding 1: a DELIVERED or stale LEASED snapshot never inserts again.
    @Test
    void deliveredOrStaleLeasedSnapshotNeverInsertsAgain() throws Exception {
        Rig rig = rig();
        AuctionInventoryPlan plan = mock(AuctionInventoryPlan.class);
        ItemStack item = mock(ItemStack.class);
        AtomicInteger finished = new AtomicInteger();
        try (var bukkit = mockStatic(Bukkit.class); var stacks = mockStatic(ItemStack.class);
             var plans = mockStatic(AuctionInventoryPlan.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            AuctionDeliverySnapshot delivered = delivery(rig.owner, AuctionDeliveryState.DELIVERED);
            stacks.when(() -> ItemStack.deserializeBytes(any())).thenReturn(item);
            plans.when(() -> AuctionInventoryPlan.create(rig.inventory, item)).thenReturn(plan);

            deliver(rig.module, rig.player, delivered, rig.persistence, finished);
            verify(rig.persistence, never()).leaseDelivery(any(), any(), any());
            verify(plan, never()).apply(any());
            assertEquals(1, finished.get());
            assertFalse(rig.module.inventoryBlocked(rig.owner));

            // Claimable still shows LEASED, but SQLite has already delivered it.
            AuctionDeliverySnapshot stale = new AuctionDeliverySnapshot(delivered.deliveryId(),
                    delivered.listingId(), rig.owner, delivered.kind(), AuctionDeliveryState.LEASED,
                    delivered.itemBytes(), delivered.itemSha256(), delivered.leaseToken(), Instant.now(), "");
            when(rig.persistence.leaseDelivery(delivered.deliveryId(), rig.owner,
                    delivered.leaseToken().orElseThrow())).thenReturn(CompletableFuture.completedFuture(
                    new AuctionStorageResult(delivered.deliveryId(), AuctionStorageStatus.ILLEGAL_STATE,
                            Optional.empty(), Optional.of(delivered), "DELIVERY_NOT_PENDING")));
            deliver(rig.module, rig.player, stale, rig.persistence, finished);
            verify(rig.persistence).leaseDelivery(delivered.deliveryId(), rig.owner,
                    delivered.leaseToken().orElseThrow());
            verify(plan, never()).apply(any());
            assertEquals(2, finished.get());
            assertFalse(rig.module.inventoryBlocked(rig.owner));
            assertTrue(rig.marker.isEmpty());
        }
    }

    // Finding 2: the confirmation screen is inert without its session and is
    // closed before any early return of beginPreparation.
    @Test
    void abandonedConfirmationScreenIsInertAndClosed() throws Exception {
        Rig rig = rig();
        Inventory top = mock(Inventory.class);
        when(top.getHolder()).thenReturn(new AuctionConfirmationHolder(UUID.randomUUID()));
        InventoryView view = mock(InventoryView.class);
        when(view.getTopInventory()).thenReturn(top);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            InventoryClickEvent click = mock(InventoryClickEvent.class);
            when(click.getWhoClicked()).thenReturn(rig.player);
            when(click.getView()).thenReturn(view);
            rig.module.onClick(click);
            verify(click).setCancelled(true);

            InventoryDragEvent drag = mock(InventoryDragEvent.class);
            when(drag.getWhoClicked()).thenReturn(rig.player);
            when(drag.getView()).thenReturn(view);
            rig.module.onDrag(drag);
            verify(drag).setCancelled(true);

            InventoryCloseEvent close = mock(InventoryCloseEvent.class);
            when(close.getPlayer()).thenReturn(rig.player);
            when(close.getInventory()).thenReturn(top);
            rig.module.onClose(close);
            verify(top).clear();

            Class<?> sessionType = Class.forName(ShotzokAuctionModule.class.getName() + "$Session");
            var constructor = sessionType.getDeclaredConstructors()[0];
            constructor.setAccessible(true);
            Method begin = ShotzokAuctionModule.class.getDeclaredMethod("beginPreparation", sessionType);
            begin.setAccessible(true);

            // Early return 1: another inventory transfer holds the player.
            barriers(rig.module).add(rig.owner);
            begin.invoke(rig.module, constructor.newInstance(UUID.randomUUID(), rig.player,
                    mock(ItemStack.class), new MoneyAmount(100), top, new AtomicBoolean(true)));
            verify(rig.player, times(1)).closeInventory();
            barriers(rig.module).clear();

            // Early return 2: an older marker must be reconciled first.
            UUID older = UUID.randomUUID();
            setMarker(rig.marker, older, "AUCTION_ESCROWED", new byte[32]);
            when(rig.persistence.listing(older)).thenReturn(new CompletableFuture<>());
            begin.invoke(rig.module, constructor.newInstance(UUID.randomUUID(), rig.player,
                    mock(ItemStack.class), new MoneyAmount(100), top, new AtomicBoolean(true)));
            verify(rig.player, times(2)).closeInventory();
            verify(rig.persistence).listing(older);
            verify(rig.persistence, never()).prepare(any(), anyInt());
            assertEquals(older.toString(), rig.marker.get(MARKER_ID));
        }
    }

    // Finding 3: an activation failure keeps the player held and the marker
    // intact; only an agreeing SQLite row clears it.
    @Test
    void activationFailureHoldsPlayerUntilSqliteAgrees() throws Exception {
        Rig rig = rig();
        UUID listingId = UUID.randomUUID();
        byte[] bytes = {7};
        byte[] sha = sha256(bytes);
        setMarker(rig.marker, listingId, "AUCTION_ESCROWED", sha);
        CompletableFuture<Optional<AuctionListingSnapshot>> lookup = new CompletableFuture<>();
        when(rig.persistence.listing(listingId)).thenReturn(lookup);
        Method finish = ShotzokAuctionModule.class.getDeclaredMethod("finishActivation", Player.class,
                UUID.class, byte[].class, MoneyAmount.class, AuctionStorageResult.class, Throwable.class);
        finish.setAccessible(true);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            finish.invoke(rig.module, rig.player, listingId, sha, new MoneyAmount(100),
                    result(listingId, AuctionStorageStatus.COMMIT_OUTCOME_UNKNOWN, null), null);
            assertTrue(rig.module.inventoryBlocked(rig.owner));
            rig.module.releaseBarrier(rig.owner);
            assertTrue(rig.module.inventoryBlocked(rig.owner), "A GUI completion cannot unlock the escrow");
            assertEquals(3, rig.marker.size());
            assertFalse(rig.module.acquireBarrier(rig.owner));

            // The commit did land: SQLite shows the listing ACTIVE.
            lookup.complete(Optional.of(listing(listingId, rig.owner, bytes, AuctionListingState.ACTIVE)));
            assertTrue(rig.marker.isEmpty());
            assertFalse(rig.module.inventoryBlocked(rig.owner));
        }
    }

    @ParameterizedTest
    @EnumSource(value = AuctionStorageStatus.class,
            names = {"STORAGE_UNAVAILABLE", "ROUTING_CONFLICT", "COMMIT_OUTCOME_UNKNOWN", "ILLEGAL_STATE"})
    void recoveryClearsEscrowMarkerOnlyAfterAppliedActivation(AuctionStorageStatus failed) throws Exception {
        Rig rig = rig();
        PlayerDataDurabilityVerifier verifier = mock(PlayerDataDurabilityVerifier.class);
        when(verifier.verify(eq(rig.owner), any())).thenReturn(CompletableFuture.completedFuture(
                new PlayerDataDurabilityVerifier.Result(PlayerDataDurabilityVerifier.Status.VERIFIED, "test")));
        set(rig.module, "verifier", verifier);
        UUID listingId = UUID.randomUUID();
        byte[] bytes = {9};
        byte[] sha = sha256(bytes);
        setMarker(rig.marker, listingId, "AUCTION_ESCROWED", sha);
        AuctionListingSnapshot preparing = listing(listingId, rig.owner, bytes, AuctionListingState.PREPARING);
        when(rig.persistence.listing(listingId))
                .thenReturn(CompletableFuture.completedFuture(Optional.of(preparing)));
        when(rig.persistence.activate(eq(listingId), any()))
                .thenReturn(CompletableFuture.completedFuture(result(listingId, failed, null)))
                .thenReturn(CompletableFuture.completedFuture(result(listingId,
                        AuctionStorageStatus.APPLIED,
                        listing(listingId, rig.owner, bytes, AuctionListingState.ACTIVE))));
        Method reconcile = ShotzokAuctionModule.class.getDeclaredMethod(
                "reconcileMarker", Player.class, AuctionPersistenceService.class);
        reconcile.setAccessible(true);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            reconcile.invoke(rig.module, rig.player, rig.persistence);
            assertEquals(3, rig.marker.size(), failed + " must not clear the escrow marker");
            assertTrue(rig.module.inventoryBlocked(rig.owner));

            reconcile.invoke(rig.module, rig.player, rig.persistence);
            assertTrue(rig.marker.isEmpty());
            assertFalse(rig.module.inventoryBlocked(rig.owner));
        }
    }

    @Test
    void successfulActivationNeverClearsAMarkerNamingSomethingElse() throws Exception {
        Rig rig = rig();
        UUID other = UUID.randomUUID();
        setMarker(rig.marker, other, "AUCTION_RECLAIMED", new byte[32]);
        UUID listingId = UUID.randomUUID();
        Method finish = ShotzokAuctionModule.class.getDeclaredMethod("finishActivation", Player.class,
                UUID.class, byte[].class, MoneyAmount.class, AuctionStorageResult.class, Throwable.class);
        finish.setAccessible(true);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            finish.invoke(rig.module, rig.player, listingId, new byte[32], new MoneyAmount(100),
                    result(listingId, AuctionStorageStatus.APPLIED, null), null);
            assertEquals(other.toString(), rig.marker.get(MARKER_ID));
            assertEquals("AUCTION_RECLAIMED", rig.marker.get(MARKER_PHASE));
        }
    }

    // Findings 4 and 5: rebuild journal, readiness and the shared preferences store.
    @Test
    void rebuildReappliesLiveChangesAndPreferencesStoreIsShared() throws Exception {
        try (var bukkit = mockStatic(Bukkit.class); var bridges = mockStatic(AuctionSignInputBridges.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            var plugin = mock(ShotzokCorePlugin.class);
            when(plugin.getDataFolder()).thenReturn(dir.toFile());
            when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
            when(plugin.isEnabled()).thenReturn(true);
            PlayerUiPreferenceStore shared = spy(new PlayerUiPreferenceStore(
                    dir.resolve("ui-preferences.yml"), Logger.getAnonymousLogger()));
            when(plugin.uiPreferences()).thenReturn(shared);
            bridges.when(() -> AuctionSignInputBridges.create(plugin)).thenReturn(mock(AuctionSignInputBridge.class));
            var config = mock(AuctionConfig.class, RETURNS_DEEP_STUBS);
            when(config.search().maximumQueryLength()).thenReturn(120);
            when(config.search().maximumTokens()).thenReturn(8);
            when(config.search().maximumIndexedListings()).thenReturn(1000);
            when(config.search().aliases()).thenReturn(Map.of());
            var money = mock(ShotzokMoneyModule.class);
            try (var controller = new AuctionPublicGuiController(plugin, money,
                    mock(ShotzokAuctionModule.class), config, new NamespacedKey("test", "projection"),
                    mock(ClientSupport.class), Optional::empty)) {
                assertSame(shared, get(controller, "preferences"));
                verify(shared, never()).load();

                AuctionSearchIndex index = (AuctionSearchIndex) get(controller, "index");
                AuctionIndexedListing soldDuringRebuild = indexed(1);
                AuctionIndexedListing listedDuringRebuild = indexed(2);
                AuctionIndexedListing untouched = indexed(3);
                index.replace(List.of(soldDuringRebuild));
                ((AtomicBoolean) get(controller, "rebuilding")).set(true);

                // Live changes while the rebuild is still reading SQLite pages.
                controller.removed(soldDuringRebuild.listingId());
                Method upsert = AuctionPublicGuiController.class.getDeclaredMethod(
                        "indexUpsert", AuctionIndexedListing.class);
                upsert.setAccessible(true);
                upsert.invoke(controller, listedDuringRebuild);
                assertFalse((boolean) get(controller, "indexReady"), "only a completed rebuild is ready");

                // The pages were read before either change.
                controller.completeRebuild(List.of(soldDuringRebuild, untouched));
                assertTrue((boolean) get(controller, "indexReady"));
                assertFalse(((AtomicBoolean) get(controller, "rebuilding")).get());
                assertEquals(Set.of(listedDuringRebuild.listingId(), untouched.listingId()),
                        Set.copyOf(index.query(new AuctionSearchQuery("", List.of()), AuctionListingSort.RECENTLY_LISTED)
                                .stream().map(AuctionIndexedListing::listingId).toList()));
                assertTrue(((Map<?, ?>) get(controller, "rebuildJournal")).isEmpty());
            }
            verify(shared).flush();
        }
    }

    private record Rig(ShotzokAuctionModule module, Player player, UUID owner,
                       Map<NamespacedKey, Object> marker, AuctionPersistenceService persistence,
                       PlayerInventory inventory) {
    }

    private Rig rig() throws Exception {
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        when(plugin.getName()).thenReturn("ShotzokCore");
        when(plugin.namespace()).thenReturn("shotzokcore");
        when(plugin.getDataFolder()).thenReturn(dir.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(plugin.isEnabled()).thenReturn(true);
        org.bukkit.Server server = mock(org.bukkit.Server.class);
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
        Map<NamespacedKey, Object> marker = new HashMap<>();
        PersistentDataContainer data = mock(PersistentDataContainer.class);
        when(player.getPersistentDataContainer()).thenReturn(data);
        doAnswer(call -> { marker.put(call.getArgument(0), call.getArgument(2)); return null; })
                .when(data).set(any(NamespacedKey.class), eq(PersistentDataType.STRING), anyString());
        doAnswer(call -> { marker.put(call.getArgument(0), call.getArgument(2)); return null; })
                .when(data).set(any(NamespacedKey.class), eq(PersistentDataType.BYTE_ARRAY), any(byte[].class));
        when(data.get(any(NamespacedKey.class), eq(PersistentDataType.STRING)))
                .thenAnswer(call -> marker.get(call.getArgument(0)));
        when(data.get(any(NamespacedKey.class), eq(PersistentDataType.BYTE_ARRAY)))
                .thenAnswer(call -> marker.get(call.getArgument(0)));
        doAnswer(call -> { marker.remove(call.getArgument(0)); return null; })
                .when(data).remove(any(NamespacedKey.class));
        return new Rig(module, player, owner, marker, persistence, inventory);
    }

    private static void deliver(ShotzokAuctionModule module, Player player, AuctionDeliverySnapshot claim,
            AuctionPersistenceService persistence, AtomicInteger finished) throws Exception {
        Method deliver = ShotzokAuctionModule.class.getDeclaredMethod("deliverClaim", Player.class,
                AuctionDeliverySnapshot.class, AuctionPersistenceService.class, boolean.class, boolean.class,
                Runnable.class);
        deliver.setAccessible(true);
        deliver.invoke(module, player, claim, persistence, false, false, (Runnable) finished::incrementAndGet);
    }

    private static void setMarker(Map<NamespacedKey, Object> marker, UUID id, String phase, byte[] manifest) {
        marker.put(MARKER_ID, id.toString());
        marker.put(MARKER_PHASE, phase);
        marker.put(MARKER_MANIFEST, manifest.clone());
    }

    private static AuctionDeliverySnapshot delivery(UUID owner, AuctionDeliveryState state) {
        byte[] bytes = {5};
        return new AuctionDeliverySnapshot(UUID.randomUUID(), UUID.randomUUID(), owner,
                AuctionDeliveryKind.SELLER_RETURN, state, bytes, sha256(bytes),
                Optional.of(UUID.randomUUID()), Instant.now(), "");
    }

    private static AuctionListingSnapshot listing(UUID listingId, UUID seller, byte[] bytes,
            AuctionListingState state) {
        return new AuctionListingSnapshot(1, listingId, seller, new MoneyAmount(100), "minecraft:diamond", 1,
                1, 4000, bytes, sha256(bytes), state, state == AuctionListingState.PREPARING ? 0 : 1,
                Instant.now().minusSeconds(60), Instant.now().plusSeconds(600),
                Optional.empty(), Optional.empty(), "");
    }

    private static AuctionIndexedListing indexed(int sequence) {
        return new AuctionIndexedListing(UUID.randomUUID(), 1, UUID.randomUUID(), new MoneyAmount(100),
                sequence, Instant.now().minusSeconds(sequence), "minecraft:diamond", 1,
                Set.of("diamond"), Set.of(), Map.of(), List.of());
    }

    private static AuctionStorageResult result(UUID id, AuctionStorageStatus status,
            AuctionListingSnapshot listing) {
        return new AuctionStorageResult(id, status, Optional.ofNullable(listing), Optional.empty(), "");
    }

    private static byte[] sha256(byte[] value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value);
        } catch (Exception exception) {
            throw new AssertionError(exception);
        }
    }

    @SuppressWarnings("unchecked")
    private static Set<UUID> barriers(Object object) throws Exception {
        return (Set<UUID>) get(object, "barriers");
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
