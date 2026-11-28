package com.shotzok.economy.sell;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.shotzok.economy.money.MoneyAmount;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;

final class NativeSellInventoryTest {
    @BeforeAll
    static void installPaperRegistry() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void snapshotRoundTripsAndRestoresAllVisiblePlayerSlots() {
        PlayerInventory source = mock(PlayerInventory.class);

        SellInventorySnapshot snapshot = SellInventorySnapshot.capture(source);
        SellInventorySnapshot decoded = SellInventorySnapshot.decode(snapshot.encoded());
        PlayerInventory target = mock(PlayerInventory.class);
        decoded.restore(target);

        verify(target).setItem(0, null);
        verify(target).setItem(35, null);
        assertEquals(0, decoded.items().size());
        assertThrows(IllegalArgumentException.class, () -> {
            byte[] corrupt = snapshot.encoded();
            corrupt[0] = 99;
            SellInventorySnapshot.decode(corrupt);
        });
    }

    @Test
    void nativeMultisetsPermitVanillaSplitsMergesAndShiftDoubleCollection() {
        List<ItemStack> baseline = List.of(
                stack("stone", Material.STONE, 64),
                stack("stone", Material.STONE, 32),
                stack("dirt", Material.DIRT, 7));
        List<ItemStack> rearranged = List.of(
                stack("stone", Material.STONE, 1),
                stack("stone", Material.STONE, 64),
                stack("stone", Material.STONE, 31),
                stack("dirt", Material.DIRT, 7));

        assertTrue(ShotzokSellModule.sameItemMultiset(baseline, rearranged));
        assertTrue(ShotzokSellModule.isItemMultisetSubset(
                List.of(stack("stone", Material.STONE, 95)), baseline));
        assertFalse(ShotzokSellModule.sameItemMultiset(
                baseline, List.of(stack("stone", Material.STONE, 96))));

        List<ItemStack> canonical = ShotzokSellModule.canonicalNativeStacks(rearranged);
        assertEquals(3, canonical.size());
        assertEquals(64, canonical.get(0).getAmount());
        assertEquals(32, canonical.get(1).getAmount());
    }

    @Test
    void pickupSurplusIsPreservedWithoutExpandingPastPlayerStorage() {
        List<ItemStack> baseline = List.of(
                stack("stone", Material.STONE, 64),
                stack("dirt", Material.DIRT, 7));
        List<ItemStack> withPickups = List.of(
                stack("stone", Material.STONE, 64),
                stack("stone", Material.STONE, 32),
                stack("dirt", Material.DIRT, 7),
                stack("bamboo", Material.BAMBOO, 5));

        assertTrue(ShotzokSellModule.isItemMultisetSubset(baseline, withPickups));
        List<ItemStack> extras = ShotzokSellModule.unmatchedNativeExtras(
                withPickups, baseline);
        assertTrue(ShotzokSellModule.sameItemMultiset(
                List.of(
                        stack("stone", Material.STONE, 32),
                        stack("bamboo", Material.BAMBOO, 5)),
                extras));
        assertTrue(ShotzokSellModule.fitsNativeStorage(withPickups));

        List<ItemStack> tooManyDistinctStacks = new ArrayList<>();
        for (int index = 0; index < SellInventorySnapshot.SLOT_COUNT + 1; index++) {
            tooManyDistinctStacks.add(stack("unique-" + index, Material.STONE, 1));
        }
        assertFalse(ShotzokSellModule.fitsNativeStorage(tooManyDistinctStacks));
    }

    @Test
    void nativeSessionAndSaleAreAtomicallyLinkedAndSurviveRestart(
            @TempDir Path directory
    ) throws Exception {
        UUID playerId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        SellInventorySnapshot baseline = SellInventorySnapshot.empty();
        SellPreparedSale sale = sale(playerId, 4);

        try (SellPersistenceTestFixture fixture = SellPersistenceTestFixture.ready(directory)) {
            NativeSellSessionResult opened = SellPersistenceTestFixture.await(
                    fixture.sells().openNativeSession(
                            sessionId,
                            playerId,
                            baseline.encoded(),
                            baseline.sha256()));
            assertEquals(SellStorageStatus.APPLIED, opened.status());
            assertEquals(NativeSellSessionState.OPEN,
                    opened.session().orElseThrow().state());

            NativeSellSessionResult duplicate = SellPersistenceTestFixture.await(
                    fixture.sells().openNativeSession(
                            sessionId,
                            playerId,
                            baseline.encoded(),
                            baseline.sha256()));
            assertEquals(SellStorageStatus.ALREADY_APPLIED, duplicate.status());

            SellStorageResult prepared = SellPersistenceTestFixture.await(
                    fixture.sells().prepareNative(
                            sale,
                            sessionId,
                            baseline.encoded(),
                            baseline.sha256()));
            assertTrue(prepared.accepted());
            NativeSellSessionSnapshot linked = SellPersistenceTestFixture.await(
                    fixture.sells().activeNativeSession(playerId)).orElseThrow();
            assertEquals(NativeSellSessionState.PREPARED, linked.state());
            assertEquals(sale.saleId(), linked.saleId());

            assertTrue(fixture.restart().storageHealthy());
            NativeSellSessionSnapshot recovered = SellPersistenceTestFixture.await(
                    fixture.sells().nativeSessionForSale(sale.saleId())).orElseThrow();
            assertEquals(sessionId, recovered.sessionId());
            assertEquals(NativeSellSessionState.PREPARED, recovered.state());

            NativeSellSessionResult finished = SellPersistenceTestFixture.await(
                    fixture.sells().transitionNativeSession(
                            sessionId,
                            NativeSellSessionState.PREPARED,
                            NativeSellSessionState.FINISHED,
                            ""));
            assertTrue(finished.accepted());
            assertTrue(SellPersistenceTestFixture.await(
                    fixture.sells().activeNativeSession(playerId)).isEmpty());
        }
    }

    @Test
    void failedNativePrepareCannotCreateAnOrphanSaga(@TempDir Path directory)
            throws Exception {
        UUID playerId = UUID.randomUUID();
        SellPreparedSale sale = sale(playerId, 1);
        SellInventorySnapshot snapshot = SellInventorySnapshot.empty();
        try (SellPersistenceTestFixture fixture = SellPersistenceTestFixture.ready(directory)) {
            SellStorageResult rejected = SellPersistenceTestFixture.await(
                    fixture.sells().prepareNative(
                            sale,
                            UUID.randomUUID(),
                            snapshot.encoded(),
                            snapshot.sha256()));
            assertFalse(rejected.accepted());
            assertTrue(SellPersistenceTestFixture.await(
                    fixture.sells().sale(sale.saleId())).isEmpty());
        }
    }

    @Test
    void fullNativeMenuSurvivesRestartAndCreditsExactlyOnce(@TempDir Path directory)
            throws Exception {
        SellPreparedSale sale = fullNativeSale();
        UUID sessionId = UUID.randomUUID();
        SellInventorySnapshot post = SellInventorySnapshot.empty();
        try (SellPersistenceTestFixture fixture = SellPersistenceTestFixture.ready(directory)) {
            SellStorageResult unlinked = SellPersistenceTestFixture.await(fixture.sells().prepare(sale));
            assertEquals(SellStorageStatus.ILLEGAL_STATE, unlinked.status());
            assertEquals("NATIVE_SELL_SESSION_REQUIRED", unlinked.failureCode());
            assertTrue(SellPersistenceTestFixture.await(fixture.sells().sale(sale.saleId())).isEmpty());
            SellPersistenceTestFixture.await(fixture.sells().openNativeSession(
                    sessionId, sale.playerId(), post.encoded(), post.sha256()));
            assertTrue(SellPersistenceTestFixture.await(fixture.sells().prepareNative(
                    sale, sessionId, post.encoded(), post.sha256())).accepted());
            assertEquals(45, fixture.queryLong(
                    "SELECT COUNT(*) FROM sell_escrow_items WHERE source_slot IS NULL"));
            assertTrue(fixture.restart().storageHealthy());
            SellSagaSnapshot recovered = SellPersistenceTestFixture.await(
                    fixture.sells().sale(sale.saleId())).orElseThrow();
            assertEquals(sale.items(), recovered.items());
            org.junit.jupiter.api.Assertions.assertArrayEquals(
                    sale.itemManifestSha256(), recovered.itemManifestSha256());
            assertEquals(SellStorageStatus.ALREADY_APPLIED,
                    SellPersistenceTestFixture.await(fixture.sells().prepareNative(
                            sale, sessionId, post.encoded(), post.sha256())).status());
            assertTrue(SellPersistenceTestFixture.await(fixture.sells().transition(
                    sale.saleId(), SellSagaState.PREPARED, SellSagaState.ESCROWED,
                    SellPayloadCodec.recoveryProof(sale.saleId(), sale.itemManifestSha256(), "ESCROWED"),
                    "")).accepted());
            assertEquals(SellStorageStatus.APPLIED, SellPersistenceTestFixture.await(
                    fixture.sells().settleEscrowed(sale.saleId())).status());
            assertEquals(SellStorageStatus.ALREADY_APPLIED, SellPersistenceTestFixture.await(
                    fixture.sells().settleEscrowed(sale.saleId())).status());
            assertEquals(sale.total(), SellPersistenceTestFixture.await(
                    fixture.money().balance(sale.playerId())).balance().orElseThrow());
            assertEquals(1, fixture.queryLong("SELECT COUNT(*) FROM sell_receipts"));
            assertEquals(1, fixture.queryLong("SELECT COUNT(*) FROM sell_outbox"));
            assertTrue(fixture.restart().storageHealthy());
        }
    }

    @Test
    void fullNativeEscrowRemainsDurableWhenMoneyRejectsAfterRestart(@TempDir Path directory)
            throws Exception {
        SellPreparedSale sale = fullNativeSale();
        UUID sessionId = UUID.randomUUID();
        SellInventorySnapshot snapshot = SellInventorySnapshot.empty();
        try (SellPersistenceTestFixture fixture = SellPersistenceTestFixture.ready(directory)) {
            SellPersistenceTestFixture.await(fixture.sells().openNativeSession(
                    sessionId, sale.playerId(), snapshot.encoded(), snapshot.sha256()));
            SellPersistenceTestFixture.await(fixture.sells().prepareNative(
                    sale, sessionId, snapshot.encoded(), snapshot.sha256()));
            SellPersistenceTestFixture.await(fixture.sells().transition(
                    sale.saleId(), SellSagaState.PREPARED, SellSagaState.ESCROWED,
                    SellPayloadCodec.recoveryProof(sale.saleId(), sale.itemManifestSha256(), "ESCROWED"),
                    ""));
            assertTrue(fixture.restart(SellPersistenceTestFixture.config(10_000L, 1L)).storageHealthy());
            SellStorageResult rejected = SellPersistenceTestFixture.await(
                    fixture.sells().settleEscrowed(sale.saleId()));
            assertEquals(SellStorageStatus.MONEY_REJECTED, rejected.status());
            assertEquals(SellSagaState.RETURN_PENDING, rejected.saga().orElseThrow().state());
            assertEquals(sale.items(), rejected.saga().orElseThrow().items());
            assertEquals(0, fixture.queryLong("SELECT COUNT(*) FROM sell_receipts"));
            assertTrue(fixture.restart().storageHealthy());
            assertEquals(sale.items(), SellPersistenceTestFixture.await(
                    fixture.sells().sale(sale.saleId())).orElseThrow().items());
        }
    }

    private static SellPreparedSale fullNativeSale() {
        List<SellPreparedItem> items = new ArrayList<>();
        for (int ordinal = 0; ordinal < 45; ordinal++) {
            byte[] bytes = {(byte) ordinal, 64};
            items.add(new SellPreparedItem(ordinal, ordinal, SellPreparedItem.NO_PLAYER_SOURCE_SLOT,
                    ordinal % 2 == 0 ? Material.STONE : Material.DIRT, 64,
                    bytes, SellPayloadCodec.sha256(bytes), MoneyAmount.ofCents(1), MoneyAmount.ofCents(64)));
        }
        return new SellPreparedSale(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), "a".repeat(64), items);
    }

    @Test
    void nativeJournalTamperFailsStartupIntegrity(@TempDir Path directory)
            throws Exception {
        UUID playerId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        SellInventorySnapshot snapshot = SellInventorySnapshot.empty();
        try (SellPersistenceTestFixture fixture = SellPersistenceTestFixture.ready(directory)) {
            assertTrue(SellPersistenceTestFixture.await(
                    fixture.sells().openNativeSession(
                            sessionId,
                            playerId,
                            snapshot.encoded(),
                            snapshot.sha256())).accepted());
            assertThrows(java.sql.SQLException.class, () -> fixture.executeSql(
                    "UPDATE sell_native_sessions SET state = 'FINISHED' "
                            + "WHERE state = 'OPEN'"));

            fixture.executeSql("DROP TRIGGER sell_native_identity_immutable");
            fixture.executeSql(
                    "UPDATE sell_native_sessions SET baseline_sha256 = zeroblob(32)");
            assertFalse(fixture.restart().storageHealthy());
        }
    }

    private static SellPreparedSale sale(UUID playerId, int amount) {
        byte[] bytes = new byte[] {1, 2, 3, (byte) amount};
        MoneyAmount unit = MoneyAmount.ofCents(1L);
        SellPreparedItem item = new SellPreparedItem(
                0,
                0,
                0,
                Material.STONE,
                amount,
                bytes,
                SellPayloadCodec.sha256(bytes),
                unit,
                MoneyAmount.ofCents(amount));
        return new SellPreparedSale(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                playerId,
                "a".repeat(64),
                List.of(item));
    }

    private static ItemStack stack(String identity, Material material, int initialAmount) {
        ItemStack stack = mock(ItemStack.class);
        AtomicInteger amount = new AtomicInteger(initialAmount);
        when(stack.getType()).thenReturn(material);
        when(stack.getAmount()).thenAnswer(ignored -> amount.get());
        org.mockito.Mockito.doAnswer(invocation -> {
            amount.set(invocation.getArgument(0));
            return null;
        }).when(stack).setAmount(org.mockito.ArgumentMatchers.anyInt());
        when(stack.getMaxStackSize()).thenReturn(64);
        when(stack.clone()).thenAnswer(ignored -> stack(identity, material, amount.get()));
        when(stack.isSimilar(org.mockito.ArgumentMatchers.any())).thenAnswer(invocation -> {
            ItemStack other = invocation.getArgument(0);
            return other != null
                    && material == other.getType()
                    && other.getItemMeta() != null
                    && identity.equals(other.getItemMeta().getAsString());
        });
        org.bukkit.inventory.meta.ItemMeta meta = mock(org.bukkit.inventory.meta.ItemMeta.class);
        when(meta.getAsString()).thenReturn(identity);
        when(stack.getItemMeta()).thenReturn(meta);
        return stack;
    }
}
