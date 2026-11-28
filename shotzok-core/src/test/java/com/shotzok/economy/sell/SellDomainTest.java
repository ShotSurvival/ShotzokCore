package com.shotzok.economy.sell;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.economy.money.MoneyAmount;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.UUID;
import org.bukkit.Material;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class SellDomainTest {
    private static final String CATALOGUE_A = "a".repeat(64);
    private static final String CATALOGUE_B = "b".repeat(64);
    private static final UUID SALE_ID = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final UUID RECEIPT_ID = UUID.fromString("00000000-0000-0000-0000-000000000102");
    private static final UUID EVENT_ID = UUID.fromString("00000000-0000-0000-0000-000000000103");
    private static final UUID PLAYER_ID = UUID.fromString("00000000-0000-0000-0000-000000000104");

    @BeforeAll
    static void installPaperRegistry() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void priceSnapshotDefensivelyCopiesItsCatalogueAndExposesNoMutationPath() {
        EnumMap<Material, MoneyAmount> source = new EnumMap<>(Material.class);
        source.put(Material.STONE, MoneyAmount.ofCents(25));
        SellPriceSnapshot snapshot = new SellPriceSnapshot(source, CATALOGUE_A);

        source.put(Material.DIRT, MoneyAmount.ofCents(99));

        assertEquals(MoneyAmount.ofCents(25), snapshot.unitPrice(Material.STONE));
        assertThrows(IllegalArgumentException.class, () -> snapshot.unitPrice(Material.DIRT));
        assertThrows(
                UnsupportedOperationException.class,
                () -> snapshot.unitPrices().put(Material.DIRT, MoneyAmount.ofCents(99)));
        assertEquals(CATALOGUE_A, snapshot.fingerprint());
    }

    @Test
    void stackValuationIsExactAndFailsClosedAtBothMoneyAndLongBounds() {
        EnumMap<Material, MoneyAmount> prices = new EnumMap<>(Material.class);
        prices.put(Material.STONE, MoneyAmount.ofCents(25));
        prices.put(Material.DIAMOND, MoneyAmount.ofCents(MoneyAmount.HARD_MAX_CENTS));
        SellPriceSnapshot snapshot = new SellPriceSnapshot(prices, CATALOGUE_A);

        assertEquals(MoneyAmount.ofCents(1_600), snapshot.stackValue(Material.STONE, 64));
        assertThrows(IllegalArgumentException.class, () -> snapshot.stackValue(Material.STONE, 0));
        assertThrows(IllegalArgumentException.class, () -> snapshot.stackValue(Material.DIAMOND, 2));
        assertThrows(ArithmeticException.class, () -> snapshot.stackValue(Material.DIAMOND, 4096));
    }

    @Test
    void preparedItemOwnsItsSerializedBytesAndHash() {
        byte[] itemBytes = {1, 2, 3, 4};
        byte[] itemHash = SellPayloadCodec.sha256(itemBytes);
        SellPreparedItem item = new SellPreparedItem(
                0,
                10,
                7,
                Material.STONE,
                2,
                itemBytes,
                itemHash,
                MoneyAmount.ofCents(25),
                MoneyAmount.ofCents(50));

        itemBytes[0] = 99;
        itemHash[0] = 99;
        byte[] exposedBytes = item.itemBytes();
        byte[] exposedHash = item.itemSha256();
        exposedBytes[1] = 99;
        exposedHash[1] = 99;

        assertArrayEquals(new byte[] {1, 2, 3, 4}, item.itemBytes());
        assertArrayEquals(SellPayloadCodec.sha256(new byte[] {1, 2, 3, 4}), item.itemSha256());
        assertTrue(item.matchesBytes(new byte[] {1, 2, 3, 4}));
        assertFalse(item.matchesBytes(new byte[] {1, 2, 3, 5}));
    }

    @Test
    void preparedSaleFreezesCanonicalItemsTotalsAndPayloadHashes() {
        ArrayList<SellPreparedItem> mutableItems = new ArrayList<>();
        mutableItems.add(item(0, 10, 7, Material.STONE, 2, 25, 1));
        SellPreparedSale sale = sale(CATALOGUE_A, mutableItems);

        mutableItems.clear();
        byte[] requestHash = sale.requestSha256();
        byte[] manifestHash = sale.itemManifestSha256();
        requestHash[0] ^= 1;
        manifestHash[0] ^= 1;

        assertEquals(1, sale.items().size());
        assertEquals(2, sale.totalQuantity());
        assertEquals(MoneyAmount.ofCents(50), sale.total());
        assertThrows(
                UnsupportedOperationException.class,
                () -> sale.items().add(item(1, 11, 8, Material.DIRT, 1, 10, 2)));

        SellPreparedSale identical = sale(
                CATALOGUE_A,
                List.of(item(0, 10, 7, Material.STONE, 2, 25, 1)));
        SellPreparedSale repricedCatalogue = sale(
                CATALOGUE_B,
                List.of(item(0, 10, 7, Material.STONE, 2, 25, 1)));
        SellPreparedSale changedItem = sale(
                CATALOGUE_A,
                List.of(item(0, 10, 7, Material.STONE, 2, 25, 2)));

        assertArrayEquals(identical.requestSha256(), sale.requestSha256());
        assertArrayEquals(identical.itemManifestSha256(), sale.itemManifestSha256());
        assertNotEquals(
                SellPayloadCodec.hex(sale.requestSha256()),
                SellPayloadCodec.hex(repricedCatalogue.requestSha256()));
        assertNotEquals(
                SellPayloadCodec.hex(sale.itemManifestSha256()),
                SellPayloadCodec.hex(changedItem.itemManifestSha256()));
    }

    @Test
    void preparedSaleRejectsNonCanonicalOrdinalsAndDuplicateSlots() {
        SellPreparedItem ordinalOne = item(1, 10, 7, Material.STONE, 1, 25, 1);
        assertThrows(
                IllegalArgumentException.class,
                () -> sale(CATALOGUE_A, List.of(ordinalOne)));

        SellPreparedItem first = item(0, 10, 7, Material.STONE, 1, 25, 1);
        SellPreparedItem duplicateDisplay = item(1, 10, 8, Material.DIRT, 1, 10, 2);
        SellPreparedItem duplicateSource = item(1, 11, 7, Material.DIRT, 1, 10, 2);
        assertThrows(
                IllegalArgumentException.class,
                () -> sale(CATALOGUE_A, List.of(first, duplicateDisplay)));
        assertThrows(
                IllegalArgumentException.class,
                () -> sale(CATALOGUE_A, List.of(first, duplicateSource)));
    }

    @Test
    void nativeEscrowSupportsAll45SlotsWithoutInventingPlayerSourceSlots() {
        List<SellPreparedItem> nativeItems = new ArrayList<>();
        for (int ordinal = 0; ordinal < 45; ordinal++) {
            nativeItems.add(item(ordinal, ordinal, SellPreparedItem.NO_PLAYER_SOURCE_SLOT,
                    Material.STONE, 64, 25, ordinal));
        }
        SellPreparedSale prepared = sale(CATALOGUE_A, nativeItems);
        assertEquals(45 * 64, prepared.totalQuantity());
        assertEquals(45 * 64 * 25, prepared.total().cents());
        nativeItems.add(item(45, 45, SellPreparedItem.NO_PLAYER_SOURCE_SLOT,
                Material.STONE, 64, 25, 45));
        assertThrows(IllegalArgumentException.class, () -> sale(CATALOGUE_A, nativeItems));
        assertThrows(IllegalArgumentException.class, () ->
                item(0, 0, 36, Material.STONE, 1, 25, 0));
        assertThrows(IllegalArgumentException.class, () -> sale(CATALOGUE_A, List.of(
                item(0, 0, 0, Material.STONE, 1, 25, 0),
                item(1, 1, SellPreparedItem.NO_PLAYER_SOURCE_SLOT, Material.STONE, 1, 25, 1))));
    }

    private SellPreparedSale sale(String catalogue, List<SellPreparedItem> items) {
        return new SellPreparedSale(
                SALE_ID,
                RECEIPT_ID,
                EVENT_ID,
                PLAYER_ID,
                catalogue,
                items);
    }

    private SellPreparedItem item(
            int ordinal,
            int displaySlot,
            int sourceSlot,
            Material material,
            int quantity,
            long unitPriceCents,
            int byteSeed
    ) {
        byte[] bytes = {(byte) byteSeed, (byte) (byteSeed + 1)};
        return new SellPreparedItem(
                ordinal,
                displaySlot,
                sourceSlot,
                material,
                quantity,
                bytes,
                SellPayloadCodec.sha256(bytes),
                MoneyAmount.ofCents(unitPriceCents),
                MoneyAmount.ofCents(Math.multiplyExact(unitPriceCents, quantity)));
    }
}
