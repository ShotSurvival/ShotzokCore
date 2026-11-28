package com.shotzok.economy.shop;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.money.ShotzokMoneyModule;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class MoneyShopEventRecoveryTest {
    @BeforeAll static void bootstrap() { PaperRegistryTestBootstrap.install(); }

    @Test void deliveryWaitsForEventAndOtherInventoryTransfers() throws Exception {
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        when(plugin.getName()).thenReturn("ShotzokCore");
        when(plugin.namespace()).thenReturn("shotzokcore");
        when(plugin.isEventWorld("shotzok_event_audit")).thenReturn(true);
        var module = new ShotzokMoneyShopModule(plugin, mock(ShotzokMoneyModule.class));
        var constructor = Class.forName(ShotzokMoneyShopModule.class.getName() + "$PurchasePort")
                .getDeclaredConstructor(ShotzokMoneyShopModule.class);
        constructor.setAccessible(true);
        MoneyShopPurchases.Port port = (MoneyShopPurchases.Port) constructor.newInstance(module);
        Player player = mock(Player.class);
        UUID id = UUID.randomUUID();
        when(player.getUniqueId()).thenReturn(id);
        when(player.isOnline()).thenReturn(true);
        World world = mock(World.class);
        when(world.getName()).thenReturn("shotzok_event_audit");
        when(player.getWorld()).thenReturn(world);
        InventoryView view = mock(InventoryView.class);
        Inventory top = mock(Inventory.class);
        when(player.getOpenInventory()).thenReturn(view);
        when(view.getTopInventory()).thenReturn(top);
        when(top.getType()).thenReturn(InventoryType.CRAFTING);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getPlayer(id)).thenReturn(player);
            assertTrue(port.online(id));
            when(plugin.hasEventInventory(id)).thenReturn(true);
            assertFalse(port.online(id), "Event ownership holds delivery even after returning to the survival world");
            when(plugin.hasEventInventory(id)).thenReturn(false);
            when(plugin.hasAuctionInventoryTransfer(id)).thenReturn(true);
            assertFalse(port.online(id));
            when(plugin.hasAuctionInventoryTransfer(id)).thenReturn(false);
            when(plugin.hasSellInventoryTransfer(id)).thenReturn(true);
            assertFalse(port.online(id));
            when(plugin.hasSellInventoryTransfer(id)).thenReturn(false);
            assertTrue(port.online(id), "Delivery becomes eligible after the other transfer finishes");
        }
    }
}
