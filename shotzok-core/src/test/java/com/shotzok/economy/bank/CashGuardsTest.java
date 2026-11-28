package com.shotzok.economy.bank;

import com.shotzok.core.ShotzokCorePlugin;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.*;
import org.bukkit.inventory.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CashGuardsTest {
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = org.bukkit.event.block.Action.class,
            names = {"RIGHT_CLICK_AIR", "RIGHT_CLICK_BLOCK"})
    void rightClickConsumesNeitherTheBlockNorTheOffhandAndHandlesVanillaAirCancellation(org.bukkit.event.block.Action action) {
        var bank = mock(ShotzokBankModule.class);
        var guards = new CashGuards(bank, mock(ShotzokCorePlugin.class));
        var player = mock(Player.class); var cash = CashStacksTest.physical(CashStacksTest.bills(5));
        var block = action == org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK ? mock(org.bukkit.block.Block.class) : null;
        var event = new org.bukkit.event.player.PlayerInteractEvent(player, action, cash, block,
                org.bukkit.block.BlockFace.UP, EquipmentSlot.HAND);
        event.setCancelled(true); guards.interact(event);
        assertTrue(event.isCancelled()); verify(bank).depositHeldFromClick(player);
        var offhand = new org.bukkit.event.player.PlayerInteractEvent(player, action, cash, block,
                org.bukkit.block.BlockFace.UP, EquipmentSlot.OFF_HAND);
        guards.interact(offhand); assertTrue(offhand.isCancelled());
        verify(bank, times(1)).depositHeldFromClick(player);
    }
    @BeforeAll static void registry() { com.shotzok.economy.sell.PaperRegistryTestBootstrap.install(); }
    @Test void enderChestRejectsExtraCashButAllowsRemovingAndSwappingEqualValue() throws Exception {
        var bank = mock(ShotzokBankModule.class); when(bank.config()).thenReturn(BankConfig.read(BankConfigTest.defaults()));
        when(bank.format(anyLong())).thenReturn("$1,000,000");
        var guards = new CashGuards(bank, mock(ShotzokCorePlugin.class));
        var player = mock(Player.class); var inventory = mock(PlayerInventory.class); when(player.getInventory()).thenReturn(inventory);
        var top = mock(Inventory.class); when(top.getType()).thenReturn(InventoryType.ENDER_CHEST); when(top.getSize()).thenReturn(27);
        var view = mock(InventoryView.class); when(view.getTopInventory()).thenReturn(top);
        ItemStack[] stored = new ItemStack[27]; for (int i = 0; i < 15; i++) stored[i] = CashItemsTest.cash(64); stored[15] = CashItemsTest.cash(40);
        when(top.getContents()).thenReturn(stored); // Exactly $1,000,000.
        var one = CashItemsTest.cash(1); var sixtyFour = CashItemsTest.cash(64);
        var add = event(player, view, top, InventoryAction.PLACE_ALL); when(add.getCursor()).thenReturn(one);
        guards.click(add); verify(add).setCancelled(true);
        var remove = event(player, view, top, InventoryAction.COLLECT_TO_CURSOR); when(remove.getCursor()).thenReturn(one);
        guards.click(remove); verify(remove, never()).setCancelled(true);
        var swap = event(player, view, top, InventoryAction.SWAP_WITH_CURSOR); when(swap.getCursor()).thenReturn(sixtyFour); when(swap.getCurrentItem()).thenReturn(stored[0]);
        guards.click(swap); verify(swap, never()).setCancelled(true);
        var shift = event(player, view, inventory, InventoryAction.MOVE_TO_OTHER_INVENTORY); when(shift.isShiftClick()).thenReturn(true);
        when(shift.getRawSlot()).thenReturn(30); when(shift.getCurrentItem()).thenReturn(one);
        guards.click(shift); verify(shift).setCancelled(true);
    }
    @Test void cashNeverEntersItemFramesAllaysOrArmorStands() throws Exception {
        var bank = mock(ShotzokBankModule.class); var guards = new CashGuards(bank, mock(ShotzokCorePlugin.class));
        var player = mock(Player.class); var inventory = mock(PlayerInventory.class); when(player.getInventory()).thenReturn(inventory);
        var cash = CashItemsTest.cash(1); when(cash.getAmount()).thenReturn(5);
        when(inventory.getItem(org.bukkit.inventory.EquipmentSlot.HAND)).thenReturn(cash);
        var frame = mock(org.bukkit.entity.ItemFrame.class);
        var interact = new org.bukkit.event.player.PlayerInteractEntityEvent(player, frame, org.bukkit.inventory.EquipmentSlot.HAND);
        guards.interactEntity(interact); assertTrue(interact.isCancelled()); verify(bank).message(player, "restricted");
        var at = new org.bukkit.event.player.PlayerInteractAtEntityEvent(player, mock(org.bukkit.entity.Allay.class),
                new org.bukkit.util.Vector(), org.bukkit.inventory.EquipmentSlot.HAND);
        guards.interactAtEntity(at); assertTrue(at.isCancelled());
        var place = new io.papermc.paper.event.player.PlayerItemFrameChangeEvent(player, frame, cash,
                io.papermc.paper.event.player.PlayerItemFrameChangeEvent.ItemFrameChangeAction.PLACE);
        guards.itemFrame(place); assertTrue(place.isCancelled());
        var remove = new io.papermc.paper.event.player.PlayerItemFrameChangeEvent(player, frame, cash,
                io.papermc.paper.event.player.PlayerItemFrameChangeEvent.ItemFrameChangeAction.REMOVE);
        guards.itemFrame(remove); assertFalse(remove.isCancelled());
        var offhandEmpty = new org.bukkit.event.player.PlayerInteractEntityEvent(player, frame, org.bukkit.inventory.EquipmentSlot.OFF_HAND);
        guards.interactEntity(offhandEmpty); assertFalse(offhandEmpty.isCancelled());
    }
    @Test void breakingABarrelDropsEachCashStackWholeAndLeavesOtherItemsToVanilla() {
        var cash = CashStacksTest.physical(CashStacksTest.bills(40));
        var stone = mock(ItemStack.class); when(stone.getType()).thenReturn(org.bukkit.Material.STONE);
        ItemStack[] slots = new ItemStack[27]; slots[3] = cash; slots[9] = stone;
        var inventory = mock(Inventory.class); when(inventory.getSize()).thenReturn(27);
        when(inventory.getItem(anyInt())).thenAnswer(call -> slots[(int) call.getArgument(0)]);
        doAnswer(call -> { slots[(int) call.getArgument(0)] = call.getArgument(1); return null; }).when(inventory).setItem(anyInt(), any());
        var barrel = mock(org.bukkit.block.Barrel.class); when(barrel.getInventory()).thenReturn(inventory);
        var world = mock(org.bukkit.World.class);
        var block = mock(org.bukkit.block.Block.class); when(block.getState(false)).thenReturn(barrel);
        when(block.getLocation()).thenReturn(new org.bukkit.Location(world, 10, 64, 10));
        var guards = new CashGuards(mock(ShotzokBankModule.class), mock(ShotzokCorePlugin.class));
        guards.containerBreak(new org.bukkit.event.block.BlockBreakEvent(block, mock(Player.class)));
        assertNull(slots[3], "cash leaves the container before vanilla splits it");
        assertSame(stone, slots[9], "ordinary items stay for vanilla to spill");
        verify(world).dropItemNaturally(any(org.bukkit.Location.class), same(cash));
        verify(world, times(1)).dropItemNaturally(any(org.bukkit.Location.class), any(ItemStack.class));
    }
    @Test void shulkerBoxesKeepTheirCashInsideTheDroppedItem() {
        var inventory = mock(Inventory.class);
        var shulker = mock(org.bukkit.block.ShulkerBox.class); when(shulker.getInventory()).thenReturn(inventory);
        var block = mock(org.bukkit.block.Block.class); when(block.getState(false)).thenReturn(shulker);
        new CashGuards(mock(ShotzokBankModule.class), mock(ShotzokCorePlugin.class)).rescueCash(block);
        verifyNoInteractions(inventory);
    }
    @Test void cashOnlyLivesInRealStorageNotInPluginMenus() {
        var chest = mock(Inventory.class); when(chest.getType()).thenReturn(InventoryType.CHEST);
        when(chest.getHolder(false)).thenReturn(mock(org.bukkit.block.Chest.class));
        assertTrue(CashGuards.cashStorage(chest));
        var menu = mock(Inventory.class); when(menu.getType()).thenReturn(InventoryType.CHEST);
        when(menu.getHolder(false)).thenReturn(mock(InventoryHolder.class));
        assertFalse(CashGuards.cashStorage(menu), "a /sell-style plugin menu is a CHEST without a real holder");
        var own = mock(Inventory.class); when(own.getType()).thenReturn(InventoryType.PLAYER);
        assertTrue(CashGuards.cashStorage(own));
        var furnace = mock(Inventory.class); when(furnace.getType()).thenReturn(InventoryType.FURNACE);
        assertFalse(CashGuards.cashStorage(furnace)); assertFalse(CashGuards.cashStorage(null));
    }
    @Test void copperGolemsCannotUseContainersHoldingCash() throws Exception {
        var guards = new CashGuards(mock(ShotzokBankModule.class), mock(ShotzokCorePlugin.class));
        var block = mock(org.bukkit.block.Block.class); var chest = mock(org.bukkit.block.Chest.class); var contents = mock(Inventory.class);
        when(block.getState(false)).thenReturn(chest); when(chest.getInventory()).thenReturn(contents);
        var cash = CashItemsTest.cash(3);
        when(contents.getContents()).thenReturn(new ItemStack[] {null, cash});
        var event = new io.papermc.paper.event.entity.ItemTransportingEntityValidateTargetEvent(mock(org.bukkit.entity.CopperGolem.class), block);
        guards.golemTarget(event); assertFalse(event.isAllowed());
        when(contents.getContents()).thenReturn(new ItemStack[] {null});
        var clean = new io.papermc.paper.event.entity.ItemTransportingEntityValidateTargetEvent(mock(org.bukkit.entity.CopperGolem.class), block);
        guards.golemTarget(clean); assertTrue(clean.isAllowed());
    }
    @Test void entityContainersKeepOneIdentityWhileMoving() {
        var id = java.util.UUID.randomUUID(); var world = mock(org.bukkit.World.class);
        var worldId = java.util.UUID.randomUUID(); when(world.getUID()).thenReturn(worldId);
        var boat = mock(org.bukkit.entity.ChestBoat.class); when(boat.getUniqueId()).thenReturn(id);
        var boatInventory = mock(Inventory.class); when(boatInventory.getHolder(false)).thenReturn(boat);
        when(boatInventory.getLocation()).thenReturn(new org.bukkit.Location(world, 1, 64, 1));
        assertEquals("container:entity:" + id, CashGuards.containerKey(boatInventory));
        when(boatInventory.getLocation()).thenReturn(new org.bukkit.Location(world, 9, 64, 1)); // Drifted to another block.
        assertEquals("container:entity:" + id, CashGuards.containerKey(boatInventory));
        var chest = mock(Inventory.class); when(chest.getHolder(false)).thenReturn(mock(org.bukkit.block.Chest.class));
        when(chest.getLocation()).thenReturn(new org.bukkit.Location(world, 1.5, 64.2, -2.5));
        assertEquals("container:" + worldId + ":1:64:-3", CashGuards.containerKey(chest));
    }
    private static InventoryClickEvent event(Player player, InventoryView view, Inventory clicked, InventoryAction action) {
        var event = mock(InventoryClickEvent.class); when(event.getWhoClicked()).thenReturn(player); when(event.getView()).thenReturn(view);
        when(event.getClickedInventory()).thenReturn(clicked); when(event.getRawSlot()).thenReturn(0); when(event.getAction()).thenReturn(action);
        when(event.getClick()).thenReturn(ClickType.LEFT); return event;
    }
}
