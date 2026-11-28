package com.shotzok.economy.sell;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.ShulkerBox;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

final class SellShulkerTransferTest {
    private static final NamespacedKey REMAINDER =
            new NamespacedKey("shotzokcore", "sell_shulker_remainder");
    private static final NamespacedKey CONTENT =
            new NamespacedKey("shotzokcore", "sell_shulker_content");

    @BeforeAll
    static void installPaperRegistry() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void contentsCanBeEscrowedAndReassembledInTheirOriginalSlot() {
        SellShulkerTransfer transfer = new SellShulkerTransfer(REMAINDER, CONTENT);
        UUID sessionId = UUID.randomUUID();
        UUID groupId = UUID.randomUUID();
        ItemStack bamboo = item(Material.BAMBOO, 12);
        ItemStack cobblestone = item(Material.COBBLESTONE, 4);
        StatefulShulker original = shulker(new ItemStack[] {bamboo, cobblestone});
        StatefulShulker remainder = shulker(new ItemStack[27]);
        when(original.item().clone()).thenReturn(remainder.item());
        when(remainder.item().clone()).thenReturn(remainder.item());
        ItemStack escrow = item(Material.BAMBOO, 12);
        when(bamboo.clone()).thenReturn(escrow);
        when(escrow.clone()).thenReturn(escrow);

        List<ItemStack> read = transfer.contents(original.item()).orElseThrow();
        ItemStack returned = transfer.remainder(
                original.item(),
                java.util.stream.IntStream.range(0, 27)
                        .mapToObj(slot -> slot == 1 ? cobblestone : null)
                        .toList(),
                sessionId,
                groupId);
        ItemStack escrowed = transfer.escrowContent(
                read.getFirst(), sessionId, groupId, 0);

        assertEquals(groupId, transfer.remainderMarker(returned).orElseThrow().groupId());
        SellShulkerTransfer.Marker marker =
                transfer.contentMarker(escrowed).orElseThrow();
        assertEquals(sessionId, marker.sessionId());
        assertEquals(0, marker.slot());

        ItemStack cleanContent = transfer.stripContentMarker(escrowed);
        ItemStack rebuilt = transfer.restoreContent(returned, marker.slot(), cleanContent);
        rebuilt = transfer.stripRemainderMarker(rebuilt);

        assertFalse(transfer.contentMarker(cleanContent).isPresent());
        assertFalse(transfer.remainderMarker(rebuilt).isPresent());
        assertArrayEquals(
                new ItemStack[] {escrow, cobblestone},
                java.util.Arrays.copyOf(remainder.contents().get(), 2));
    }

    @Test
    void unresolvedLootTableAndMalformedInternalMarkerFailClosed() {
        SellShulkerTransfer transfer = new SellShulkerTransfer(REMAINDER, CONTENT);
        StatefulShulker shulker = shulker(new ItemStack[27]);
        when(shulker.item().hasData(
                io.papermc.paper.datacomponent.DataComponentTypes.CONTAINER_LOOT))
                .thenReturn(true);
        org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> transfer.contents(shulker.item()));

        shulker.data().put(REMAINDER, new byte[] {1, 2, 3});
        org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> transfer.remainderMarker(shulker.item()));
    }

    private static StatefulShulker shulker(ItemStack[] initial) {
        ItemStack item = mock(ItemStack.class);
        when(item.getType()).thenReturn(Material.BLUE_SHULKER_BOX);
        when(item.getAmount()).thenReturn(1);
        BlockStateMeta meta = mock(BlockStateMeta.class);
        ShulkerBox state = mock(ShulkerBox.class);
        Inventory inventory = mock(Inventory.class);
        AtomicReference<ItemStack[]> contents = new AtomicReference<>(
                java.util.Arrays.copyOf(initial, 27));
        Map<NamespacedKey, Object> data = new HashMap<>();
        PersistentDataContainer persistentData = dataContainer(data);
        when(item.getItemMeta()).thenReturn(meta);
        when(item.setItemMeta(meta)).thenReturn(true);
        when(meta.getBlockState()).thenReturn(state);
        when(state.getInventory()).thenReturn(inventory);
        when(inventory.getStorageContents()).thenAnswer(
                ignored -> java.util.Arrays.copyOf(contents.get(), 27));
        doAnswer(invocation -> {
            contents.set(java.util.Arrays.copyOf(
                    invocation.getArgument(0, ItemStack[].class), 27));
            return null;
        }).when(inventory).setStorageContents(any(ItemStack[].class));
        when(meta.getPersistentDataContainer()).thenReturn(persistentData);
        return new StatefulShulker(item, contents, data);
    }

    private static ItemStack item(Material material, int amount) {
        ItemStack item = mock(ItemStack.class);
        ItemMeta meta = mock(ItemMeta.class);
        Map<NamespacedKey, Object> data = new HashMap<>();
        PersistentDataContainer persistentData = dataContainer(data);
        when(item.getType()).thenReturn(material);
        when(item.getAmount()).thenReturn(amount);
        when(item.getItemMeta()).thenReturn(meta);
        when(item.setItemMeta(meta)).thenReturn(true);
        when(meta.getPersistentDataContainer()).thenReturn(persistentData);
        when(item.clone()).thenReturn(item);
        return item;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static PersistentDataContainer dataContainer(
            Map<NamespacedKey, Object> values
    ) {
        PersistentDataContainer data = mock(PersistentDataContainer.class);
        doAnswer(invocation -> {
            Object value = invocation.getArgument(2);
            values.put(
                    invocation.getArgument(0, NamespacedKey.class),
                    value instanceof byte[] bytes ? bytes.clone() : value);
            return null;
        }).when(data).set(any(NamespacedKey.class), any(PersistentDataType.class), any());
        when(data.get(any(NamespacedKey.class), any(PersistentDataType.class)))
                .thenAnswer(invocation -> {
                    Object value = values.get(
                            invocation.getArgument(0, NamespacedKey.class));
                    return value instanceof byte[] bytes ? bytes.clone() : value;
                });
        doAnswer(invocation -> {
            values.remove(invocation.getArgument(0, NamespacedKey.class));
            return null;
        }).when(data).remove(any(NamespacedKey.class));
        return data;
    }

    private record StatefulShulker(
            ItemStack item,
            AtomicReference<ItemStack[]> contents,
            Map<NamespacedKey, Object> data
    ) {
    }
}
