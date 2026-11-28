package com.shotzok.economy.sell.projection;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.PacketEventsAPI;
import com.github.retrooper.packetevents.manager.server.ServerManager;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.settings.PacketEventsSettings;
import com.shotzok.economy.sell.SellClientReservationView;
import io.github.retrooper.packetevents.impl.netty.NettyManagerImpl;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class SellInventoryMaskTest {
    @BeforeAll
    static void installPacketEvents() {
        PacketEventsAPI<?> api = mock(PacketEventsAPI.class);
        ServerManager serverManager = mock(ServerManager.class);
        PacketEventsSettings settings = new PacketEventsSettings()
                .customResourceProvider(path -> PacketEventsAPI.class.getResourceAsStream(
                        path.startsWith("/") ? path : "/" + path));
        when(api.getServerManager()).thenReturn(serverManager);
        when(api.getSettings()).thenReturn(settings);
        when(api.getNettyManager()).thenReturn(new NettyManagerImpl());
        when(serverManager.getVersion()).thenReturn(ServerVersion.V_1_21_11);
        PacketEvents.setAPI(api);
    }

    @AfterAll
    static void clearPacketEvents() {
        PacketEvents.setAPI(null);
    }

    @Test
    void mapsMainInventoryAndHotbarSlotsToTheOpenContainer() {
        assertEquals(54, SellInventoryMask.containerSlot(54, 9));
        assertEquals(80, SellInventoryMask.containerSlot(54, 35));
        assertEquals(81, SellInventoryMask.containerSlot(54, 0));
        assertEquals(89, SellInventoryMask.containerSlot(54, 8));
    }

    @Test
    void masksOnlyReservedSlotsInTheSellWindowWithoutMutatingSource() {
        ItemStack stone = mock(ItemStack.class);
        List<ItemStack> source = new ArrayList<>(
                java.util.Collections.nCopies(90, stone));
        SellClientReservationView view =
                new SellClientReservationView(UUID.randomUUID(), 54, Set.of(0, 9, 35));

        List<ItemStack> masked = SellInventoryMask.windowItems(source, 7, view);

        assertSame(stone, source.get(54));
        assertSame(stone, source.get(80));
        assertSame(stone, source.get(81));
        assertSame(ItemStack.EMPTY, masked.get(54));
        assertSame(ItemStack.EMPTY, masked.get(80));
        assertSame(ItemStack.EMPTY, masked.get(81));
        assertSame(stone, masked.get(55));
    }

    @Test
    void neverMasksPlayerInventoryOrUnrelatedWindowPackets() {
        ItemStack stone = mock(ItemStack.class);
        List<ItemStack> playerInventory = new ArrayList<>(
                java.util.Collections.nCopies(46, stone));
        SellClientReservationView view =
                new SellClientReservationView(UUID.randomUUID(), 54, Set.of(0));

        assertSame(
                playerInventory,
                SellInventoryMask.windowItems(playerInventory, 0, view));
        assertSame(
                stone,
                SellInventoryMask.containerSlot(stone, 0, 81, view));
        assertSame(
                ItemStack.EMPTY,
                SellInventoryMask.playerInventorySlot(stone, 0, view));
        assertSame(
                stone,
                SellInventoryMask.playerInventorySlot(stone, 1, view));
    }
}
