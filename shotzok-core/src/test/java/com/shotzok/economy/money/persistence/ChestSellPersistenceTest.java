package com.shotzok.economy.money.persistence;

import com.shotzok.economy.money.*;
import com.shotzok.economy.sell.*;
import java.nio.file.Path;
import java.util.*;
import org.bukkit.Material;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static com.shotzok.economy.money.persistence.MoneyTestFixture.await;
import static org.junit.jupiter.api.Assertions.*;

class ChestSellPersistenceTest {
    @TempDir Path root;
    @BeforeAll static void registry() throws Exception {
        var install = Class.forName("com.shotzok.economy.sell.PaperRegistryTestBootstrap").getDeclaredMethod("install");
        install.setAccessible(true); install.invoke(null);
    }
    @Test void restartAndReplaysKeepOnePaymentReceiptAndSourceUntilRelease() throws Exception {
        try (var fixture = MoneyTestFixture.ready(root)) {
            fixture.start();
            var service = fixture.service();
            SellPreparedSale sale = sale();
            assertTrue(await(service.prepareChest(sale, new byte[]{1,2,3})).accepted());
            assertTrue(await(service.activeSale(sale.playerId())).isEmpty(), "Chest recovery must never mutate player slots");
            assertFalse(await(service.releaseChest(sale.saleId())).accepted());
            assertFalse(await(service.transition(sale.saleId(), SellSagaState.PREPARED, SellSagaState.ESCROWED, null, "")).accepted());
            assertTrue(await(service.transition(sale.saleId(), SellSagaState.PREPARED, SellSagaState.ESCROWED,
                    SellPayloadCodec.recoveryProof(sale.saleId(), sale.itemManifestSha256(), "ESCROWED"), "")).accepted());
            assertTrue(await(service.settleEscrowed(sale.saleId())).accepted());
            assertEquals(MoneyIntegrityStatus.HEALTHY, await(service.reconciliationReport()).status());
            fixture.restart(); service = fixture.service();
            assertArrayEquals(new byte[]{1,2,3}, await(service.pendingChestSales()).get(sale.saleId()));
            assertEquals(SellStorageStatus.ALREADY_APPLIED, await(service.settleEscrowed(sale.saleId())).status());
            assertEquals(1, fixture.queryLong("SELECT COUNT(*) FROM sell_receipts"));
            assertEquals(1, fixture.queryLong("SELECT COUNT(*) FROM sell_outbox"));
            assertEquals(550, await(service.balance(sale.playerId())).balance().orElseThrow().cents());
            assertTrue(await(service.releaseChest(sale.saleId())).accepted());
            assertTrue(await(service.pendingChestSales()).isEmpty());
            assertEquals(MoneyIntegrityStatus.HEALTHY, await(service.reconciliationReport()).status());
        }
    }
    @Test void changedSourceAndPlayerSlotPayloadsAreRejected() throws Exception {
        try (var fixture = MoneyTestFixture.ready(root)) {
            fixture.start(); var service = fixture.service(); var sale = sale();
            assertTrue(await(service.prepareChest(sale, new byte[]{1})).accepted());
            assertEquals(SellStorageStatus.CONFLICTING_IDEMPOTENCY_KEY,
                    await(service.prepareChest(sale, new byte[]{2})).status());
            assertArrayEquals(new byte[]{1}, await(service.pendingChestSales()).get(sale.saleId()));
            assertTrue(await(service.prepareChest(sale, new byte[]{1})).accepted());
            assertEquals(MoneyIntegrityStatus.HEALTHY, await(service.reconciliationReport()).status());
        }
    }
    private static SellPreparedSale sale() {
        byte[] bytes = {1,2,3,4};
        var item = new SellPreparedItem(0, 0, -1, Material.STONE, 2, bytes, SellPayloadCodec.sha256(bytes),
                MoneyAmount.ofCents(275), MoneyAmount.ofCents(550));
        return new SellPreparedSale(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                "e".repeat(64), List.of(item));
    }
}
