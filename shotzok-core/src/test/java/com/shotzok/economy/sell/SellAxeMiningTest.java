package com.shotzok.economy.sell;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.ShotzokMoneyModule;
import com.shotzok.keyshop.provenance.KeyShopProvenanceService;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import org.bukkit.*;
import org.bukkit.block.*;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.inventory.*;
import org.junit.jupiter.api.*;
import org.mockito.MockedStatic;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SellAxeMiningTest {
    @BeforeAll static void bootstrap() { PaperRegistryTestBootstrap.install(); }

    @Test void miningPreparesSaleWithoutBreakingChestDroppingItemsOrRemovingContentsEarly() throws Exception {
        Fixture f = fixture();
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getWorld(f.world.getUID())).thenReturn(f.world);
            BlockBreakEvent event = new BlockBreakEvent(f.block, f.player);
            f.listener.mine(event);
            assertTrue(event.isCancelled()); assertFalse(event.isDropItems()); assertEquals(0, event.getExpToDrop());
            verify(f.persistence).prepareChest(any(), any());
            verify(f.inventory, never()).setStorageContents(any());
            verify(f.block, never()).setType(any());
            verify(f.player, never()).openInventory(any(Inventory.class));
            // Repeated mining cannot submit a second payment while the source is locked.
            f.listener.mine(new BlockBreakEvent(f.block, f.player));
            verify(f.persistence, times(1)).prepareChest(any(), any());
            // The global expiry pass must obey this same real journal lock,
            // including the LOW open hook that precedes guardOpen's veto.
            InventoryHolder holder = f.inventory.getHolder();
            ItemStack[] journalled = f.inventory.getStorageContents();
            when(f.inventory.getHolder(false)).thenReturn(holder);
            when(f.inventory.getContents()).thenReturn(journalled);
            when(f.provenance.spent(any(ItemStack.class), anyLong())).thenReturn(true);
            var reaper = new com.shotzok.keyshop.expiry.ExpiredGearReaper(f.provenance,
                    com.shotzok.keyshop.expiry.ExpiredGearNotifier.SILENT,
                    player -> false, f.listener::guarded);
            assertTrue(reaper.removeExpired(f.inventory).isEmpty());
            InventoryOpenEvent open = mock(InventoryOpenEvent.class);
            when(open.getPlayer()).thenReturn(f.player);
            when(open.getInventory()).thenReturn(f.inventory);
            reaper.onInventoryOpen(open);
            f.listener.guardOpen(open);
            verify(open).setCancelled(true);
            verify(f.inventory, never()).setItem(anyInt(), any());
        }
    }

    @Test void protectionVetoAndMissingPermissionNeverStartSale() throws Exception {
        Fixture f = fixture();
        BlockBreakEvent denied = new BlockBreakEvent(f.block, f.player);
        denied.setCancelled(true);
        f.listener.mine(denied);
        verifyNoInteractions(f.persistence);
        when(f.player.hasPermission(ShotzokSellModule.USE_PERMISSION)).thenReturn(false);
        BlockBreakEvent noPermission = new BlockBreakEvent(f.block, f.player);
        f.listener.mine(noPermission);
        assertTrue(noPermission.isCancelled());
        verifyNoInteractions(f.persistence);
    }

    @Test void ordinaryAxeStillBreaksNormallyAndOpeningChestDoesNotSell() throws Exception {
        Fixture f = fixture();
        when(f.provenance.verify(any(ItemStack.class), eq("sell_axe"))).thenReturn(false);
        BlockBreakEvent ordinary = new BlockBreakEvent(f.block, f.player);
        f.listener.mine(ordinary);
        assertFalse(ordinary.isCancelled());
        InventoryOpenEvent open = mock(InventoryOpenEvent.class);
        when(open.getInventory()).thenReturn(f.inventory);
        f.listener.guardOpen(open);
        verify(open, never()).setCancelled(true);
        verifyNoInteractions(f.persistence);
    }

    @Test void viewedChestRemainsIntactWithoutPreparingSale() throws Exception {
        Fixture f = fixture();
        when(f.inventory.getViewers()).thenReturn(List.of(f.player));
        BlockBreakEvent event = new BlockBreakEvent(f.block, f.player);
        f.listener.mine(event);
        assertTrue(event.isCancelled());
        verifyNoInteractions(f.persistence);
    }

    @Test void axeExpiringBetweenSweepsCannotBreakTheChestOrStartASale() throws Exception {
        Fixture f = fixture();
        when(f.provenance.spent(any(ItemStack.class), anyLong())).thenReturn(true);
        BlockBreakEvent event = new BlockBreakEvent(f.block, f.player);
        f.listener.mine(event);
        assertTrue(event.isCancelled());
        assertFalse(event.isDropItems());
        assertEquals(0, event.getExpToDrop());
        verifyNoInteractions(f.persistence);
        verify(f.inventory, never()).setStorageContents(any());
    }

    @Test void idleGuardNeverTakesABlockStateSnapshotForHopperTraffic() throws Exception {
        Fixture f = fixture();
        Inventory hopperTarget = mock(Inventory.class);
        assertFalse(f.listener.guarded(hopperTarget));
        verify(hopperTarget, never()).getHolder();
        verify(hopperTarget, never()).getHolder(anyBoolean());
    }

    @Test void undecodableJournalGuardsOnlyItsOwnChest() throws Exception {
        Fixture f = fixture();
        var buffer = new java.io.ByteArrayOutputStream();
        var out = new java.io.DataOutputStream(buffer);
        out.writeInt(1); out.writeInt(1);
        out.writeLong(f.world.getUID().getMostSignificantBits());
        out.writeLong(f.world.getUID().getLeastSignificantBits());
        out.writeInt(0); out.writeInt(0); out.writeInt(0);
        out.writeInt(5); // item length with no bytes behind it: undecodable
        out.flush();
        when(f.plugin.getLogger()).thenReturn(java.util.logging.Logger.getAnonymousLogger());

        assertTrue(f.listener.lockJournals(Map.of(UUID.randomUUID(), buffer.toByteArray())).isEmpty());

        assertTrue(f.listener.guarded(f.inventory));
        Inventory otherChest = mock(Inventory.class);
        Chest other = mock(Chest.class);
        Block otherBlock = mock(Block.class);
        when(otherBlock.getWorld()).thenReturn(f.world);
        when(otherBlock.getX()).thenReturn(10);
        when(other.getBlock()).thenReturn(otherBlock);
        when(otherChest.getHolder(false)).thenReturn(other);
        assertFalse(f.listener.guarded(otherChest));
    }

    @Test void terminallyUnavailableMoneyStopsGuardingEveryChestAndRefusesSales() throws Exception {
        Fixture f = fixture();
        var loaded = SellAxeListener.class.getDeclaredField("loaded"); loaded.setAccessible(true); loaded.set(f.listener, false);
        when(f.plugin.getLogger()).thenReturn(java.util.logging.Logger.getAnonymousLogger());
        assertTrue(f.listener.guarded(f.inventory), "every chest is guarded until the journal is known");
        when(f.sell.moneyTerminallyUnavailable()).thenReturn(true);
        var load = SellAxeListener.class.getDeclaredMethod("load"); load.setAccessible(true);
        load.invoke(f.listener);
        assertFalse(f.listener.guarded(f.inventory));
        loaded.set(f.listener, true);
        BlockBreakEvent event = new BlockBreakEvent(f.block, f.player);
        f.listener.mine(event);
        assertTrue(event.isCancelled());
        verifyNoInteractions(f.persistence);
    }

    @Test void preparedSaleCannotBePaidForAChestEmptiedByHandWithoutItsProof() throws Exception {
        Fixture f = fixture();
        ItemStack stone = ChestSaleSelectionTest.item(Material.STONE, 64);
        ItemStack[] before = new ItemStack[27]; before[0] = stone;
        ItemStack[] after = new ItemStack[27];
        var position = new ChestSalePlan.Position(f.world.getUID(), 0, 0, 0);
        SellAxeListener.Work work = new SellAxeListener.Work(List.of(position), null, new HashSet<>());
        work.id = UUID.randomUUID();
        work.plan = new ChestSalePlan(List.of(position), before, after);
        Chest chest = (Chest) f.block.getState();
        var data = mock(org.bukkit.persistence.PersistentDataContainer.class);
        when(chest.getPersistentDataContainer()).thenReturn(data);
        when(f.inventory.getStorageContents()).thenReturn(new ItemStack[27]); // someone took the stone
        var proven = SellAxeListener.class.getDeclaredMethod("postHalvesProven", SellAxeListener.Work.class);
        proven.setAccessible(true);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getWorld(f.world.getUID())).thenReturn(f.world);
            assertFalse((boolean) proven.invoke(f.listener, work));

            var proof = SellAxeListener.class.getDeclaredMethod("proof", SellAxeListener.Work.class, boolean.class);
            proof.setAccessible(true);
            String expected = (String) proof.invoke(null, work, false);
            when(data.get(any(NamespacedKey.class), eq(org.bukkit.persistence.PersistentDataType.STRING)))
                    .thenReturn(expected);
            assertTrue((boolean) proven.invoke(f.listener, work));

            when(f.inventory.getStorageContents()).thenReturn(before.clone()); // untouched: before state
            when(data.get(any(NamespacedKey.class), eq(org.bukkit.persistence.PersistentDataType.STRING))).thenReturn(null);
            assertTrue((boolean) proven.invoke(f.listener, work));
        }
    }

    private static Fixture fixture() throws Exception {
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        ShotzokSellModule sell = mock(ShotzokSellModule.class);
        ShotzokMoneyModule money = mock(ShotzokMoneyModule.class);
        SellPersistenceService persistence = mock(SellPersistenceService.class);
        when(money.sellPersistence()).thenReturn(Optional.of(persistence));
        when(persistence.prepareChest(any(), any())).thenReturn(new CompletableFuture<>());
        KeyShopProvenanceService provenance = mock(KeyShopProvenanceService.class);
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.isOnline()).thenReturn(true);
        when(player.getGameMode()).thenReturn(GameMode.SURVIVAL);
        when(player.hasPermission(ShotzokSellModule.USE_PERMISSION)).thenReturn(true);
        PlayerInventory playerInventory = mock(PlayerInventory.class);
        when(player.getInventory()).thenReturn(playerInventory);
        when(playerInventory.getContents()).thenReturn(new ItemStack[41]);
        ItemStack axe = ChestSaleSelectionTest.item(Material.GOLDEN_AXE, 1);
        when(playerInventory.getItemInMainHand()).thenReturn(axe);
        when(provenance.verify(axe, "sell_axe")).thenReturn(true);
        when(provenance.verifyCurrent(axe)).thenReturn(true);
        World world = mock(World.class);
        when(world.getUID()).thenReturn(UUID.randomUUID());
        Block block = mock(Block.class);
        when(block.getWorld()).thenReturn(world);
        when(world.getBlockAt(0, 0, 0)).thenReturn(block);
        Chest chest = mock(Chest.class);
        when(block.getState()).thenReturn(chest); when(chest.getBlock()).thenReturn(block);
        Inventory inventory = mock(Inventory.class);
        when(inventory.getHolder()).thenReturn(chest);
        when(inventory.getHolder(false)).thenReturn(chest);
        when(chest.getInventory()).thenReturn(inventory); when(chest.getBlockInventory()).thenReturn(inventory);
        ItemStack[] contents = new ItemStack[27]; contents[0] = ChestSaleSelectionTest.item(Material.STONE, 64);
        when(inventory.getStorageContents()).thenReturn(contents);
        when(sell.priceSnapshot()).thenReturn(new SellPriceSnapshot(new EnumMap<>(Map.of(Material.STONE, MoneyAmount.ofCents(1))), "e".repeat(64)));
        SellAxeListener listener = new SellAxeListener(plugin, sell, money, provenance, mock(SellShulkerTransfer.class));
        var loaded = SellAxeListener.class.getDeclaredField("loaded"); loaded.setAccessible(true); loaded.set(listener, true);
        return new Fixture(listener, persistence, provenance, player, block, inventory, world, plugin, sell);
    }
    record Fixture(SellAxeListener listener, SellPersistenceService persistence, KeyShopProvenanceService provenance,
                   Player player, Block block, Inventory inventory, World world,
                   ShotzokCorePlugin plugin, ShotzokSellModule sell) { }
}
