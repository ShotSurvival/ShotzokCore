package com.shotzok.economy.bank;

import com.shotzok.core.ShotzokCorePlugin;
import java.util.*;
import org.bukkit.*;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.*;

/** Negative cases assert that two views of one storage slot are not duplicate money. */
class CashObservationTest {
    @BeforeAll static void registry() {
        com.shotzok.economy.sell.PaperRegistryTestBootstrap.install();
    }

    @Test void openingOwnEnderChestMustNotFlagItsCashAsDuplicated() {
        var bank = mock(ShotzokBankModule.class);
        var owner = player();
        var ender = owner.getEnderChest();
        var cash = CashStacksTest.physical(CashStacksTest.bills(3));
        var location = location();
        when(ender.getItem(0)).thenReturn(cash);
        when(ender.getLocation()).thenReturn(location);
        when(owner.getOpenInventory().getTopInventory()).thenReturn(ender);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of(owner));
            new CashGuards(bank, mock(ShotzokCorePlugin.class)).scanOne();
        }
        verify(bank, never()).flagStack(anyList(), anyString(), anyString());
    }

    @Test void staffViewingPlayerInventoryMustNotFlagTheSameSlotTwice() {
        var bank = mock(ShotzokBankModule.class);
        var owner = player();
        var moderator = player();
        var inventory = owner.getInventory();
        var cash = CashStacksTest.physical(CashStacksTest.bills(3));
        var location = location();
        when(inventory.getItem(9)).thenReturn(cash);
        when(inventory.getLocation()).thenReturn(location);
        when(moderator.getOpenInventory().getTopInventory()).thenReturn(inventory);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of(owner, moderator));
            var guards = new CashGuards(bank, mock(ShotzokCorePlugin.class));
            guards.scanOne();
            guards.scanOne();
        }
        verify(bank, never()).flagStack(anyList(), anyString(), anyString());
    }

    @Test void actualCopiesInDifferentPlayersInventoriesAreStillDetected() {
        var bank = mock(ShotzokBankModule.class);
        var first = player();
        var second = player();
        var tokens = CashStacksTest.bills(3);
        var original = CashStacksTest.physical(tokens);
        var copy = CashStacksTest.physical(tokens);
        when(first.getInventory().getItem(9)).thenReturn(original);
        when(second.getInventory().getItem(9)).thenReturn(copy);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of(first, second));
            var guards = new CashGuards(bank, mock(ShotzokCorePlugin.class));
            guards.scanOne();
            guards.scanOne();
        }
        verify(bank).flagStack(eq(tokens), eq("DUPLICATE"), anyString());
    }

    @Test void staffEnderChestWrapperMustNotCreateASecondStorageLocation() {
        var bank = mock(ShotzokBankModule.class);
        var owner = player();
        var moderator = player();
        var cash = CashStacksTest.physical(CashStacksTest.bills(3));
        when(owner.getEnderChest().getItem(0)).thenReturn(cash);
        var wrapper = mock(Inventory.class);
        var location = location();
        when(wrapper.getType()).thenReturn(InventoryType.ENDER_CHEST);
        when(wrapper.getSize()).thenReturn(27);
        when(wrapper.getItem(0)).thenReturn(cash);
        when(wrapper.getLocation()).thenReturn(location);
        when(moderator.getOpenInventory().getTopInventory()).thenReturn(wrapper);
        scan(bank, owner, moderator);
        verify(bank, never()).flagStack(anyList(), anyString(), anyString());
    }

    @Test void copiesInDifferentEnderInventoriesAtTheSameChestAreStillDetected() {
        var bank = mock(ShotzokBankModule.class);
        var first = player();
        var second = player();
        var tokens = CashStacksTest.bills(3);
        var original = CashStacksTest.physical(tokens);
        var copy = CashStacksTest.physical(tokens);
        var location = location();
        Inventory firstEnder = first.getEnderChest(), secondEnder = second.getEnderChest();
        when(firstEnder.getItem(0)).thenReturn(original);
        when(secondEnder.getItem(0)).thenReturn(copy);
        when(firstEnder.getLocation()).thenReturn(location);
        when(secondEnder.getLocation()).thenReturn(location);
        when(first.getOpenInventory().getTopInventory()).thenReturn(firstEnder);
        when(second.getOpenInventory().getTopInventory()).thenReturn(secondEnder);
        scan(bank, first, second);
        verify(bank).flagStack(eq(tokens), eq("DUPLICATE"), anyString());
    }

    @Test void copiesInDifferentSlotsOfOnePersonalInventoryAreStillDetected() {
        var bank = mock(ShotzokBankModule.class);
        var owner = player();
        var tokens = CashStacksTest.bills(3);
        var original = CashStacksTest.physical(tokens);
        var copy = CashStacksTest.physical(tokens);
        when(owner.getInventory().getItem(9)).thenReturn(original);
        when(owner.getInventory().getItem(10)).thenReturn(copy);
        scan(bank, owner);
        verify(bank).flagStack(eq(tokens), eq("DUPLICATE"), anyString());
    }

    @Test void multipleViewsOfAWorldChestAreOneLocationButAnotherChestIsDistinct() {
        var bank = mock(ShotzokBankModule.class);
        var first = player();
        var second = player();
        var tokens = CashStacksTest.bills(3);
        var cash = CashStacksTest.physical(tokens);
        var location = location();
        var one = chest(location, cash);
        var alias = chest(location, cash);
        when(first.getOpenInventory().getTopInventory()).thenReturn(one);
        when(second.getOpenInventory().getTopInventory()).thenReturn(alias);
        scan(bank, first, second);
        verify(bank, never()).flagStack(anyList(), anyString(), anyString());

        var other = chest(location(), cash);
        when(second.getOpenInventory().getTopInventory()).thenReturn(other);
        scan(bank, first, second);
        verify(bank).flagStack(eq(tokens), eq("DUPLICATE"), anyString());
    }

    @Test void eachShulkerIsDecodedOncePerScanNotOncePerSlot() {
        var bank = mock(ShotzokBankModule.class);
        var owner = player();
        ItemStack[] slots = filler(27);
        slots[5] = CashStacksTest.physical(CashStacksTest.bills(3));
        var stored = mock(io.papermc.paper.datacomponent.item.ItemContainerContents.class);
        when(stored.contents()).thenAnswer(ignored -> Arrays.asList(slots.clone()));
        var shulker = shulker(stored, 1);
        when(owner.getInventory().getItem(0)).thenReturn(shulker);
        scan(bank, owner);
        // Before, every one of the 27 children re-read and re-decoded its parent.
        verify(stored, times(1)).contents();
        verify(shulker, never()).getItemMeta();
        verify(bank, never()).flagStack(anyList(), anyString(), anyString());
    }

    @Test void copiesInsideTwoShulkersAreConfirmedLiveAndFlagged() {
        var bank = mock(ShotzokBankModule.class);
        var owner = player();
        var tokens = CashStacksTest.bills(3);
        ItemStack[] first = filler(27), second = filler(27);
        first[4] = CashStacksTest.physical(tokens);
        second[9] = CashStacksTest.physical(tokens);
        var firstBox = shulker(first); when(owner.getInventory().getItem(0)).thenReturn(firstBox);
        var secondBox = shulker(second); when(owner.getInventory().getItem(1)).thenReturn(secondBox);
        scan(bank, owner);
        String earlier = "player:" + owner.getUniqueId() + ":0/4";
        verify(bank).flagStack(eq(tokens), eq("DUPLICATE"), contains(earlier));
    }

    @Test void cashMovedBetweenShulkersIsNotADuplicate() {
        var bank = mock(ShotzokBankModule.class);
        var owner = player();
        var tokens = CashStacksTest.bills(3);
        ItemStack[] first = filler(27), second = filler(27);
        first[4] = CashStacksTest.physical(tokens);
        var firstBox = shulker(first); when(owner.getInventory().getItem(0)).thenReturn(firstBox);
        var secondBox = shulker(second); when(owner.getInventory().getItem(1)).thenReturn(secondBox);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of(owner));
            var guards = new CashGuards(bank, mock(ShotzokCorePlugin.class));
            guards.scanOne();
            // The bills leave the first shulker for the second: the earlier sighting
            // is re-read live, finds nothing, and is dropped instead of flagged.
            var stone = filler(1)[0]; second[9] = first[4]; first[4] = stone;
            guards.scanOne();
        }
        verify(bank, never()).flagStack(anyList(), anyString(), anyString());
    }

    @Test void aStackOfTwoShulkersHoldsEachChildTwice() {
        var bank = mock(ShotzokBankModule.class);
        var owner = player();
        var tokens = CashStacksTest.bills(2);
        ItemStack[] slots = filler(27);
        slots[0] = CashStacksTest.physical(tokens);
        var stored = mock(io.papermc.paper.datacomponent.item.ItemContainerContents.class);
        when(stored.contents()).thenAnswer(ignored -> Arrays.asList(slots.clone()));
        var stack = shulker(stored, 2); when(owner.getInventory().getItem(3)).thenReturn(stack);
        scan(bank, owner);
        verify(bank).flagStack(eq(tokens), eq("DUPLICATE"), anyString());
    }

    @Test void aLargeScanYieldsAtTheWorkCapAndResumesOnTheNextCall() {
        var bank = mock(ShotzokBankModule.class);
        var owner = player();
        var inventory = owner.getInventory();
        for (int slot = 0; slot < 41; slot++) { var box = shulker(filler(27)); when(inventory.getItem(slot)).thenReturn(box); }
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of(owner));
            var guards = new CashGuards(bank, mock(ShotzokCorePlugin.class));
            guards.scanOne();
            // 41 full shulkers are 41 * 28 observations, more than one call may make.
            assertTrue(guards.scanPending());
            verify(inventory, never()).getItem(40);
            verify(owner, never()).getItemOnCursor();
            guards.scanOne();
            assertFalse(guards.scanPending());
            verify(inventory).getItem(40);
            verify(owner).getItemOnCursor();
            verify(owner, times(1)).getEnderChest();
        }
    }

    private static ItemStack[] filler(int count) {
        ItemStack[] items = new ItemStack[count];
        for (int i = 0; i < count; i++) {
            var stone = mock(ItemStack.class); when(stone.getType()).thenReturn(Material.STONE); when(stone.getAmount()).thenReturn(64);
            items[i] = stone;
        }
        return items;
    }

    private static ItemStack shulker(ItemStack[] slots) {
        var stored = mock(io.papermc.paper.datacomponent.item.ItemContainerContents.class);
        when(stored.contents()).thenAnswer(ignored -> Arrays.asList(slots.clone()));
        return shulker(stored, 1);
    }

    private static ItemStack shulker(io.papermc.paper.datacomponent.item.ItemContainerContents stored, int amount) {
        var shulker = mock(ItemStack.class);
        when(shulker.getType()).thenReturn(Material.SHULKER_BOX); when(shulker.getAmount()).thenReturn(amount);
        when(shulker.getData(io.papermc.paper.datacomponent.DataComponentTypes.CONTAINER)).thenReturn(stored);
        return shulker;
    }

    private static Inventory chest(Location location, ItemStack cash) {
        var chest = mock(Inventory.class);
        when(chest.getType()).thenReturn(InventoryType.CHEST);
        when(chest.getLocation()).thenReturn(location);
        when(chest.getSize()).thenReturn(27);
        when(chest.getItem(0)).thenReturn(cash);
        return chest;
    }

    private static void scan(ShotzokBankModule bank, Player... players) {
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of(players));
            var guards = new CashGuards(bank, mock(ShotzokCorePlugin.class));
            for (Player ignored : players) guards.scanOne();
        }
    }

    private static Player player() {
        var player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.isOnline()).thenReturn(true);
        var inventory = mock(PlayerInventory.class);
        when(inventory.getType()).thenReturn(InventoryType.PLAYER);
        when(inventory.getSize()).thenReturn(41);
        when(player.getInventory()).thenReturn(inventory);
        var ender = mock(Inventory.class);
        when(ender.getType()).thenReturn(InventoryType.ENDER_CHEST);
        when(ender.getSize()).thenReturn(27);
        when(player.getEnderChest()).thenReturn(ender);
        var view = mock(InventoryView.class);
        when(player.getOpenInventory()).thenReturn(view);
        var crafting = mock(Inventory.class);
        when(crafting.getType()).thenReturn(InventoryType.CRAFTING);
        when(view.getTopInventory()).thenReturn(crafting);
        return player;
    }

    private static Location location() {
        var world = mock(World.class);
        when(world.getUID()).thenReturn(UUID.randomUUID());
        when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
        var location = mock(Location.class);
        when(location.getWorld()).thenReturn(world);
        when(location.getBlockX()).thenReturn(100);
        when(location.getBlockY()).thenReturn(64);
        when(location.getBlockZ()).thenReturn(100);
        return location;
    }
}
