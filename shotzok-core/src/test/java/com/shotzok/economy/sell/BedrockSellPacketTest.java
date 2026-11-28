package com.shotzok.economy.sell;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.anyBoolean;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.EventManager;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.component.ComponentTypes;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.nbt.NBTCompound;
import com.github.retrooper.packetevents.protocol.nbt.NBTString;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientCreativeInventoryAction;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWindowItems;
import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.sell.projection.PacketItemWorthModule;
import com.shotzok.keyshop.expiry.KeyShopExpiryLineConfig;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Material;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class BedrockSellPacketTest {
    @BeforeEach void setup() {
        ItemWorthProjectorTest.installPaperRegistry();
        when(PacketEvents.getAPI().isInitialized()).thenReturn(true);
        when(PacketEvents.getAPI().getEventManager()).thenReturn(mock(EventManager.class));
    }

    @AfterEach void cleanup() { PacketEvents.setAPI(null); }

    @Test void bedrockSellKeepsSlotsAndCursorUnmodifiedThenRestoresWorthAfterClose() throws Exception {
        UUID player = UUID.randomUUID();
        ShotzokSellModule sell = sell();
        when(sell.bedrockSellView(player)).thenReturn(true);
        ItemStack small = ItemStack.builder().type(ItemTypes.STONE).amount(16).build();
        ItemStack large = ItemStack.builder().type(ItemTypes.STONE).amount(32).build();
        ItemStack cursor = ItemStack.builder().type(ItemTypes.STONE).amount(1).build();
        List<ItemStack> original = List.of(small, large);
        try (PacketItemWorthModule module = module(sell);
             var wrappers = mockConstruction(WrapperPlayServerWindowItems.class, (wrapper, context) -> {
                 when(wrapper.getItems()).thenReturn(original);
                 when(wrapper.getCarriedItem()).thenReturn(Optional.of(cursor));
             })) {
            PacketSendEvent bedrock = packet(player);
            listener(module).onPacketSend(bedrock);
            assertTrue(wrappers.constructed().isEmpty());
            verify(bedrock, never()).markForReEncode(anyBoolean());
            assertEquals(small.getComponents(), large.getComponents());
            assertEquals(small.getComponents(), cursor.getComponents());

            when(sell.bedrockSellView(player)).thenReturn(false);
            PacketSendEvent closed = packet(player);
            listener(module).onPacketSend(closed);
            var captor = org.mockito.ArgumentCaptor.forClass(List.class);
            verify(wrappers.constructed().getFirst()).setItems(captor.capture());
            ItemStack projectedSmall = (ItemStack) captor.getValue().get(0);
            ItemStack projectedLarge = (ItemStack) captor.getValue().get(1);
            assertNotEquals(projectedSmall.getComponents(), projectedLarge.getComponents());
            assertTrue(small.getComponent(ComponentTypes.LORE).orElseThrow().getLines().isEmpty());
            assertTrue(large.getComponent(ComponentTypes.LORE).orElseThrow().getLines().isEmpty());
            verify(wrappers.constructed().getFirst(), never()).setCarriedItem(any());
            verify(closed).markForReEncode(true);
        }
    }

    @Test void compatibilityNeverBypassesCreativeProtectionEvenWithoutSell() throws Exception {
        NBTCompound privateData = new NBTCompound();
        privateData.setTag("shotzokcore:sell_ui_control", new NBTString("private"));
        ItemStack protectedItem = ItemStack.builder().type(ItemTypes.STONE)
                .component(ComponentTypes.CUSTOM_DATA, privateData).build();
        for (ShotzokSellModule sell : new ShotzokSellModule[]{sell(), null}) {
            if (sell != null) when(sell.bedrockSellView(any())).thenReturn(true);
            try (PacketItemWorthModule module = module(sell);
                 var ignored = mockConstruction(WrapperPlayClientCreativeInventoryAction.class,
                         (wrapper, context) -> when(wrapper.getItemStack()).thenReturn(protectedItem))) {
                PacketReceiveEvent incoming = mock(PacketReceiveEvent.class);
                when(incoming.getPacketType()).thenReturn(PacketType.Play.Client.CREATIVE_INVENTORY_ACTION);
                listener(module).onPacketReceive(incoming);
                verify(incoming).setCancelled(true);
            }
        }
    }

    @Test void creativeProtectionStaysRegisteredWhenAllOutboundProjectionIsDisabled() throws Exception {
        NBTCompound privateData = new NBTCompound();
        privateData.setTag("shotzokcore:sell_ui_control", new NBTString("private"));
        ItemStack protectedItem = ItemStack.builder().type(ItemTypes.STONE)
                .component(ComponentTypes.CUSTOM_DATA, privateData).build();
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        try (PacketItemWorthModule module = new PacketItemWorthModule(
                     plugin, null, null, "", KeyShopExpiryLineConfig.disabled(), false);
             var windows = mockConstruction(WrapperPlayServerWindowItems.class);
             var ignored = mockConstruction(WrapperPlayClientCreativeInventoryAction.class,
                     (wrapper, context) -> when(wrapper.getItemStack()).thenReturn(protectedItem))) {
            verify(PacketEvents.getAPI().getEventManager()).registerListener(listener(module));
            PacketSendEvent outbound = packet(UUID.randomUUID());
            listener(module).onPacketSend(outbound);
            assertTrue(windows.constructed().isEmpty());
            verify(outbound, never()).markForReEncode(anyBoolean());

            PacketReceiveEvent incoming = mock(PacketReceiveEvent.class);
            when(incoming.getPacketType()).thenReturn(PacketType.Play.Client.CREATIVE_INVENTORY_ACTION);
            listener(module).onPacketReceive(incoming);
            verify(incoming).setCancelled(true);
        }
    }

    @Test void unrelatedOutboundPacketsLeaveBeforeAnyLookup() throws Exception {
        ShotzokSellModule sell = sell();
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        try (PacketItemWorthModule module = new PacketItemWorthModule(plugin, sell,
                new SellPriceSnapshot(Map.of(Material.STONE, MoneyAmount.ofCents(100)), "a".repeat(64)),
                "$", KeyShopExpiryLineConfig.defaults())) {
            for (var type : List.of(PacketType.Play.Server.CHUNK_DATA,
                    PacketType.Play.Server.UPDATE_LIGHT,
                    PacketType.Play.Server.ENTITY_RELATIVE_MOVE)) {
                PacketSendEvent event = mock(PacketSendEvent.class);
                when(event.getPacketType()).thenReturn(type);
                listener(module).onPacketSend(event);
                verify(event, never()).getUser();
                verify(event, never()).markForReEncode(anyBoolean());
            }
            verify(plugin, never()).moneyReady();
            verify(sell, never()).bedrockSellView(any());
            verify(sell, never()).clientReservationView(any());
        }
    }

    private ShotzokSellModule sell() {
        ShotzokSellModule sell = mock(ShotzokSellModule.class);
        when(sell.worthProjection()).thenReturn(new SellWorthProjectionConfig(true, "&a%worth%"));
        return sell;
    }

    private PacketItemWorthModule module(ShotzokSellModule sell) {
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        when(plugin.moneyReady()).thenReturn(true);
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        return new PacketItemWorthModule(plugin, sell,
                new SellPriceSnapshot(Map.of(Material.STONE, MoneyAmount.ofCents(100)), "a".repeat(64)),
                "$", KeyShopExpiryLineConfig.defaults());
    }

    private PacketSendEvent packet(UUID player) {
        PacketSendEvent event = mock(PacketSendEvent.class, RETURNS_DEEP_STUBS);
        when(event.getUser().getUUID()).thenReturn(player);
        when(event.getPacketType()).thenReturn(PacketType.Play.Server.WINDOW_ITEMS);
        return event;
    }

    private PacketListenerAbstract listener(PacketItemWorthModule module) throws Exception {
        var field = PacketItemWorthModule.class.getDeclaredField("listener");
        field.setAccessible(true);
        return (PacketListenerAbstract) field.get(module);
    }
}
