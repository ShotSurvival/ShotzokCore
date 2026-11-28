package com.shotzok.economy.auction;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.money.ShotzokMoneyModule;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import com.shotzok.economy.sell.PlayerDataDurabilityVerifier;
import com.shotzok.settings.ClientSupport;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Uses the real claim coordinator with controlled persistence acknowledgements. */
class AuctionDeliveryRecoveryRegressionTest {
    @BeforeAll static void bootstrap() { PaperRegistryTestBootstrap.install(); }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void expiredEscrowClosesWithoutInsertionEvenWithFullInventoryOrExpiryDuringLease(
            boolean expiredBeforeLease, @TempDir Path dir) throws Exception {
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        when(plugin.getName()).thenReturn("ShotzokCore");
        when(plugin.namespace()).thenReturn("shotzokcore");
        when(plugin.getDataFolder()).thenReturn(dir.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(plugin.isEnabled()).thenReturn(true);
        org.bukkit.Server server = mock(org.bukkit.Server.class);
        when(plugin.getServer()).thenReturn(server);
        ShotzokAuctionModule module = new ShotzokAuctionModule(plugin, mock(ShotzokMoneyModule.class),
                null, mock(ClientSupport.class), Optional::empty);
        var expired = mock(com.shotzok.keyshop.expiry.ExpiredGearReaper.class);
        set(module, "expiredGear", expired);
        Player player = mock(Player.class);
        UUID owner = UUID.randomUUID();
        when(player.getUniqueId()).thenReturn(owner);
        when(player.isOnline()).thenReturn(true);
        when(server.getPlayer(owner)).thenReturn(player);
        PlayerInventory inventory = mock(PlayerInventory.class);
        when(player.getInventory()).thenReturn(inventory);
        when(player.getPersistentDataContainer()).thenReturn(mock(PersistentDataContainer.class));
        AuctionDeliverySnapshot durable = leased(owner, (byte) 1);
        AuctionDeliverySnapshot pending = new AuctionDeliverySnapshot(durable.deliveryId(), durable.listingId(),
                owner, durable.kind(), AuctionDeliveryState.PENDING, durable.itemBytes(), durable.itemSha256(),
                Optional.empty(), Instant.now(), "");
        AuctionPersistenceService persistence = mock(AuctionPersistenceService.class);
        CompletableFuture<AuctionStorageResult> lease = new CompletableFuture<>();
        when(persistence.leaseDelivery(eq(pending.deliveryId()), eq(owner), any())).thenReturn(lease);
        when(persistence.completeDelivery(eq(pending.deliveryId()), eq(owner), any(), any()))
                .thenReturn(CompletableFuture.completedFuture(new AuctionStorageResult(pending.deliveryId(),
                        AuctionStorageStatus.APPLIED, Optional.empty(), Optional.empty(), "")));
        ItemStack item = mock(ItemStack.class);
        when(expired.expired(item)).thenReturn(expiredBeforeLease);
        AuctionInventoryPlan plan = mock(AuctionInventoryPlan.class);
        var deliver = ShotzokAuctionModule.class.getDeclaredMethod("deliverClaim", Player.class,
                AuctionDeliverySnapshot.class, AuctionPersistenceService.class, boolean.class, boolean.class, Runnable.class);
        deliver.setAccessible(true);
        AtomicInteger finished = new AtomicInteger();
        try (var bukkit = mockStatic(Bukkit.class); var stacks = mockStatic(ItemStack.class);
             var plans = mockStatic(AuctionInventoryPlan.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            stacks.when(() -> ItemStack.deserializeBytes(pending.itemBytes())).thenReturn(item);
            plans.when(() -> AuctionInventoryPlan.create(inventory, item)).thenReturn(expiredBeforeLease ? null : plan);
            deliver.invoke(module, player, pending, persistence, false, false, (Runnable) finished::incrementAndGet);
            assertTrue(module.inventoryBlocked(owner));
            when(expired.expired(item)).thenReturn(true);
            var token = org.mockito.ArgumentCaptor.forClass(UUID.class);
            verify(persistence).leaseDelivery(eq(pending.deliveryId()), eq(owner), token.capture());
            AuctionDeliverySnapshot leasedRow = new AuctionDeliverySnapshot(durable.deliveryId(), durable.listingId(),
                    owner, durable.kind(), AuctionDeliveryState.LEASED, durable.itemBytes(), durable.itemSha256(),
                    Optional.of(token.getValue()), Instant.now(), "");
            lease.complete(new AuctionStorageResult(pending.deliveryId(), AuctionStorageStatus.APPLIED,
                    Optional.empty(), Optional.of(leasedRow), ""));
            verify(plan, never()).apply(any());
            verify(persistence).completeDelivery(eq(pending.deliveryId()), eq(owner), any(), any());
            verify(expired).announce(player, item);
            assertFalse(module.inventoryBlocked(owner));
            assertEquals(1, finished.get());
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void uncertainDeliveryBlocksOtherClaimsAndReconcilesItsReceiptFirst(boolean failCompletion, @TempDir Path dir) throws Exception {
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        when(plugin.getName()).thenReturn("ShotzokCore");
        when(plugin.namespace()).thenReturn("shotzokcore");
        when(plugin.getDataFolder()).thenReturn(dir.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(plugin.isEnabled()).thenReturn(true);
        org.bukkit.Server server = mock(org.bukkit.Server.class);
        when(plugin.getServer()).thenReturn(server);
        ShotzokAuctionModule module = new ShotzokAuctionModule(plugin, mock(ShotzokMoneyModule.class),
                null, mock(ClientSupport.class), Optional::empty);
        var expired = mock(com.shotzok.keyshop.expiry.ExpiredGearReaper.class);
        set(module, "expiredGear", expired);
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
        PlayerDataDurabilityVerifier verifier = mock(PlayerDataDurabilityVerifier.class);
        AtomicInteger checks = new AtomicInteger();
        when(verifier.verify(eq(owner), any())).thenAnswer(call -> CompletableFuture.completedFuture(
                new PlayerDataDurabilityVerifier.Result(checks.getAndIncrement() == 0 && !failCompletion
                        ? PlayerDataDurabilityVerifier.Status.UNAVAILABLE : PlayerDataDurabilityVerifier.Status.VERIFIED, "audit")));
        set(module, "verifier", verifier);
        AuctionPersistenceService persistence = mock(AuctionPersistenceService.class);
        AtomicInteger completions = new AtomicInteger();
        when(persistence.completeDelivery(any(), eq(owner), any(), any())).thenAnswer(call ->
                CompletableFuture.completedFuture(new AuctionStorageResult(call.getArgument(0),
                        completions.getAndIncrement() == 0 && failCompletion ? AuctionStorageStatus.STORAGE_UNAVAILABLE
                                : AuctionStorageStatus.APPLIED, Optional.empty(), Optional.empty(), "")));
        AuctionDeliverySnapshot first = leased(owner, (byte) 1);
        AuctionDeliverySnapshot second = leased(owner, (byte) 2);
        stubStillLeased(persistence, owner, first, second);
        when(persistence.delivery(first.deliveryId(), owner)).thenReturn(CompletableFuture.completedFuture(Optional.of(first)));
        when(persistence.claims(owner, 100)).thenReturn(CompletableFuture.completedFuture(java.util.List.of()));
        AuctionConfig config = mock(AuctionConfig.class, RETURNS_DEEP_STUBS);
        when(config.message(any())).thenReturn(new AuctionMessage("", AuctionMessageDelivery.DISABLED));
        set(module, "config", config);
        ItemStack firstItem = mock(ItemStack.class);
        ItemStack secondItem = mock(ItemStack.class);
        AuctionInventoryPlan firstPlan = mock(AuctionInventoryPlan.class);
        AuctionInventoryPlan secondPlan = mock(AuctionInventoryPlan.class);
        var deliver = ShotzokAuctionModule.class.getDeclaredMethod("deliverClaim", Player.class,
                AuctionDeliverySnapshot.class, AuctionPersistenceService.class, boolean.class, boolean.class, Runnable.class);
        deliver.setAccessible(true);
        try (var bukkit = mockStatic(Bukkit.class); var stacks = mockStatic(ItemStack.class);
             var plans = mockStatic(AuctionInventoryPlan.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            stacks.when(() -> ItemStack.deserializeBytes(first.itemBytes())).thenReturn(firstItem);
            stacks.when(() -> ItemStack.deserializeBytes(second.itemBytes())).thenReturn(secondItem);
            plans.when(() -> AuctionInventoryPlan.create(inventory, firstItem)).thenReturn(firstPlan);
            plans.when(() -> AuctionInventoryPlan.create(inventory, secondItem)).thenReturn(secondPlan);
            Runnable finished = () -> {};
            deliver.invoke(module, player, first, persistence, false, false, finished);
            verify(firstPlan).apply(inventory);
            assertTrue(module.inventoryBlocked(owner));
            module.releaseBarrier(owner);
            assertTrue(module.inventoryBlocked(owner), "A GUI completion cannot unlock uncertain items");
            verify(persistence, times(failCompletion ? 1 : 0)).completeDelivery(eq(first.deliveryId()), any(), any(), any());
            // A second claim must not overwrite the sole receipt marker.
            deliver.invoke(module, player, second, persistence, false, false, finished);
            assertEquals(first.deliveryId().toString(), marker.get(new NamespacedKey("shotzokcore", "auction_recovery_id")));
            // The held first claim cannot insert again.
            deliver.invoke(module, player, first, persistence, false, false, finished);
            verify(firstPlan, times(1)).apply(inventory);
            verify(secondPlan, never()).apply(inventory);
            // Simulate fresh process guards with the saved receipt still on the player.
            barriers(module).clear();
            set(module, "uncertainDeliveries", new java.util.HashSet<UUID>());
            deliver.invoke(module, player, second, persistence, false, false, finished);
            verify(persistence).delivery(first.deliveryId(), owner);
            verify(firstPlan, times(1)).apply(inventory);
            verify(secondPlan, never()).apply(inventory);
            assertFalse(module.inventoryBlocked(owner));
            assertTrue(marker.isEmpty());
            // Only after the exact old receipt settles can a new delivery begin.
            deliver.invoke(module, player, second, persistence, false, false, finished);
            verify(secondPlan).apply(inventory);
        }
    }

    /** SQLite still holds each row LEASED to its own token, as AuctionSqlStore.leaseDelivery answers. */
    private static void stubStillLeased(AuctionPersistenceService persistence, UUID owner,
            AuctionDeliverySnapshot... rows) {
        when(persistence.leaseDelivery(any(), eq(owner), any())).thenAnswer(call -> {
            for (AuctionDeliverySnapshot row : rows) {
                if (row.deliveryId().equals(call.getArgument(0))) {
                    boolean same = row.leaseToken().filter(call.getArgument(2)::equals).isPresent();
                    return CompletableFuture.completedFuture(new AuctionStorageResult(row.deliveryId(),
                            same ? AuctionStorageStatus.ALREADY_APPLIED : AuctionStorageStatus.ILLEGAL_STATE,
                            Optional.empty(), Optional.of(row), ""));
                }
            }
            return CompletableFuture.completedFuture(new AuctionStorageResult(call.getArgument(0),
                    AuctionStorageStatus.NOT_FOUND, Optional.empty(), Optional.empty(), ""));
        });
    }

    private static AuctionDeliverySnapshot leased(UUID owner, byte value) {
        byte[] hash = new byte[32]; hash[0] = value;
        return new AuctionDeliverySnapshot(UUID.randomUUID(), UUID.randomUUID(), owner,
                AuctionDeliveryKind.BUYER_PURCHASE, AuctionDeliveryState.LEASED, new byte[] {value}, hash,
                Optional.of(UUID.randomUUID()), Instant.now(), "");
    }
    @SuppressWarnings("unchecked") private static Set<UUID> barriers(Object object) throws Exception {
        Field field = object.getClass().getDeclaredField("barriers"); field.setAccessible(true); return (Set<UUID>) field.get(object);
    }
    private static void set(Object object, String name, Object value) throws Exception {
        Field field = object.getClass().getDeclaredField(name); field.setAccessible(true); field.set(object, value);
    }
}
