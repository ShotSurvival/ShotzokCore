package com.shotzok.keyshop.expiry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import com.shotzok.keyshop.provenance.KeyShopProvenanceService;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.ItemContainerContents;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.block.Chest;
import org.bukkit.block.DoubleChest;
import org.bukkit.block.ShulkerBox;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ExpiredGearReaperTest {
    /** Fixed so a test never races the wall clock it is asserting against. */
    private static final long NOW = 1_700_000_000_000L;

    @BeforeAll
    static void installPaperRegistries() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void aWorldContainerIsSwept() {
        assertTrue(ExpiredGearReaper.storesRealItems(
                window(InventoryType.CHEST, mock(Chest.class))));
        assertTrue(ExpiredGearReaper.storesRealItems(
                window(InventoryType.BARREL, mock(Chest.class))));
        assertTrue(ExpiredGearReaper.storesRealItems(
                window(InventoryType.CHEST, mock(DoubleChest.class))));
    }

    @Test
    void openedEntityStorageIsSweptToo() {
        for (Class<? extends InventoryHolder> holder : List.of(
                org.bukkit.entity.ChestBoat.class,
                org.bukkit.entity.minecart.StorageMinecart.class,
                org.bukkit.entity.minecart.HopperMinecart.class,
                org.bukkit.entity.AbstractHorse.class)) {
            assertTrue(ExpiredGearReaper.storesRealItems(window(InventoryType.CHEST, mock(holder))));
        }
    }

    @Test
    void transferBarrierDefersEveryPlayerMutationUntilReleased() {
        KeyShopProvenanceService provenance = mock(KeyShopProvenanceService.class);
        Player player = mock(Player.class);
        PlayerInventory inventory = mock(PlayerInventory.class);
        ItemStack expired = gear("Pending transfer");
        when(player.getInventory()).thenReturn(inventory);
        when(inventory.getContents()).thenReturn(new ItemStack[] {expired});
        when(provenance.spent(expired, NOW)).thenReturn(true);
        AtomicBoolean locked = new AtomicBoolean(true);
        ExpiredGearReaper reaper = new ExpiredGearReaper(provenance, ExpiredGearNotifier.SILENT,
                () -> NOW, candidate -> locked.get(), candidate -> false);
        BlockBreakEvent broken = mock(BlockBreakEvent.class);
        when(broken.getPlayer()).thenReturn(player);
        PlayerItemHeldEvent held = mock(PlayerItemHeldEvent.class);
        when(held.getPlayer()).thenReturn(player);
        InventoryOpenEvent open = mock(InventoryOpenEvent.class);
        when(open.getPlayer()).thenReturn(player);
        InventoryClickEvent click = mock(InventoryClickEvent.class);
        when(click.getWhoClicked()).thenReturn(player);
        when(click.getClickedInventory()).thenReturn(inventory);
        when(inventory.getType()).thenReturn(InventoryType.PLAYER);

        assertEquals(0, reaper.sweepOnlinePlayer(player));
        reaper.onBlockBreak(broken);
        reaper.onItemHeld(held);
        reaper.onInventoryOpen(open);
        reaper.onInventoryClick(click);
        org.mockito.Mockito.verifyNoInteractions(provenance);
        verify(inventory, never()).setItem(anyInt(), any());

        locked.set(false);
        assertEquals(1, reaper.sweepOnlinePlayer(player));
        verify(inventory).setItem(0, null);
    }

    @Test
    void chestJournalIsProtectedEvenBeforeTheOpenEventIsVetoed() {
        KeyShopProvenanceService provenance = mock(KeyShopProvenanceService.class);
        ItemStack expired = gear("Journalled contents");
        when(provenance.spent(expired, NOW)).thenReturn(true);
        Inventory chest = contents(expired);
        when(chest.getHolder(false)).thenReturn(mock(Chest.class));
        AtomicBoolean locked = new AtomicBoolean(true);
        ExpiredGearReaper reaper = new ExpiredGearReaper(provenance, ExpiredGearNotifier.SILENT,
                () -> NOW, player -> false, inventory -> inventory == chest && locked.get());
        InventoryOpenEvent event = mock(InventoryOpenEvent.class);
        when(event.getPlayer()).thenReturn(mock(Player.class));
        when(event.getInventory()).thenReturn(chest);

        reaper.onInventoryOpen(event);
        assertTrue(reaper.removeExpired(chest).isEmpty());
        verify(chest, never()).setItem(anyInt(), any());
        locked.set(false);
        assertEquals(List.of(expired), reaper.removeExpired(chest));
    }

    @Test
    void aBudgetedOrTimedToolCannotMineWhileATransferHoldsTheInventory() {
        KeyShopProvenanceService provenance = mock(KeyShopProvenanceService.class);
        ItemStack budgeted = tagged(gear("Mythic pickaxe"));
        ItemStack timed = tagged(gear("Timed axe"));
        ItemStack plain = gear("Plain pickaxe");
        ItemStack forged = tagged(gear("Forged"));
        when(provenance.blockBudget(budgeted)).thenReturn(java.util.OptionalInt.of(3_500));
        when(provenance.expiresAt(budgeted)).thenReturn(java.util.OptionalLong.empty());
        when(provenance.blockBudget(timed)).thenReturn(java.util.OptionalInt.empty());
        when(provenance.expiresAt(timed)).thenReturn(java.util.OptionalLong.of(NOW + 1_000L));
        // A tag without a valid signature is not honoured as limited gear.
        when(provenance.blockBudget(forged)).thenReturn(java.util.OptionalInt.empty());
        when(provenance.expiresAt(forged)).thenReturn(java.util.OptionalLong.empty());
        AtomicBoolean locked = new AtomicBoolean(true);
        ExpiredGearReaper reaper = new ExpiredGearReaper(provenance, ExpiredGearNotifier.SILENT,
                () -> NOW, candidate -> locked.get(), candidate -> false);

        assertTrue(breakCancelled(reaper, budgeted));
        assertTrue(breakCancelled(reaper, timed));
        assertFalse(breakCancelled(reaper, plain));
        assertFalse(breakCancelled(reaper, forged));
        verify(provenance, never()).recordBlockBroken(any());

        locked.set(false);
        assertFalse(breakCancelled(reaper, budgeted),
                "the tool works normally again once the hold is released");
    }

    @Test
    void anUnverifiableLimitRefusesTheBreakButNeverTheItem() {
        KeyShopProvenanceService provenance = mock(KeyShopProvenanceService.class);
        ItemStack held = tagged(gear("Unreadable"));
        when(provenance.blockBudget(held)).thenThrow(new IllegalStateException("broken"));
        ExpiredGearReaper reaper = new ExpiredGearReaper(provenance, ExpiredGearNotifier.SILENT,
                () -> NOW, candidate -> true, candidate -> false);

        assertTrue(breakCancelled(reaper, held));
        verify(provenance, never()).spent(any(), anyLong());
    }

    private static boolean breakCancelled(ExpiredGearReaper reaper, ItemStack held) {
        Player player = mock(Player.class);
        PlayerInventory inventory = mock(PlayerInventory.class);
        when(player.getInventory()).thenReturn(inventory);
        when(inventory.getItemInMainHand()).thenReturn(held);
        BlockBreakEvent event = mock(BlockBreakEvent.class);
        when(event.getPlayer()).thenReturn(player);
        AtomicBoolean cancelled = new AtomicBoolean();
        doAnswer(call -> {
            cancelled.set(call.getArgument(0));
            return null;
        }).when(event).setCancelled(org.mockito.ArgumentMatchers.anyBoolean());
        reaper.refuseLimitedGearWhileBlocked(event);
        verify(inventory, never()).setItemInMainHand(any());
        return cancelled.get();
    }

    /** Gives a mocked stack the unsigned provenance tags a Keyshop item carries. */
    private static ItemStack tagged(ItemStack stack) {
        // The full container type is assignable to whatever view the stack
        // hands out, so this mock fits either Paper signature.
        org.bukkit.persistence.PersistentDataContainer data =
                mock(org.bukkit.persistence.PersistentDataContainer.class);
        when(data.has(any(org.bukkit.NamespacedKey.class))).thenReturn(true);
        doAnswer(call -> data).when(stack).getPersistentDataContainer();
        return stack;
    }

    @Test
    void unreadableMutationGuardLeavesItemsAlone() {
        KeyShopProvenanceService provenance = mock(KeyShopProvenanceService.class);
        ExpiredGearReaper reaper = new ExpiredGearReaper(provenance, ExpiredGearNotifier.SILENT,
                () -> NOW, player -> { throw new IllegalStateException("guard unavailable"); },
                inventory -> { throw new IllegalStateException("guard unavailable"); });
        assertEquals(0, reaper.sweepOnlinePlayer(mock(Player.class)));
        assertTrue(reaper.removeExpired(contents(gear("Expired"))).isEmpty());
        org.mockito.Mockito.verifyNoInteractions(provenance);
    }

    @Test
    void thePlayersOwnEnderChestIsSwept() {
        assertTrue(ExpiredGearReaper.storesRealItems(
                window(InventoryType.ENDER_CHEST, mock(Player.class))));
    }

    @Test
    void aPluginMenuIsNeverSwept() {
        /*
         * This is the whole reason the decision is made by holder rather than
         * by type: a menu built with createInventory reports type CHEST and is
         * otherwise indistinguishable from a real one. Sweeping it would delete
         * icons out from under the GUI that drew them - including the Auction
         * House browse view, whose entries are clones of escrowed items.
         */
        assertFalse(ExpiredGearReaper.storesRealItems(
                window(InventoryType.CHEST, mock(InventoryHolder.class))));
        assertFalse(ExpiredGearReaper.storesRealItems(
                window(InventoryType.CHEST, null)));
    }

    @Test
    void anEnderChestTypedWindowWithoutAPlayerHolderIsNotSwept() {
        assertFalse(ExpiredGearReaper.storesRealItems(
                window(InventoryType.ENDER_CHEST, mock(InventoryHolder.class))));
    }

    @Test
    void anInventoryThatThrowsIsLeftAlone() {
        // Destroying items is irreversible, so anything unreadable fails closed.
        Inventory hostile = mock(Inventory.class);
        when(hostile.getHolder(false)).thenThrow(new IllegalStateException("gone"));

        assertFalse(ExpiredGearReaper.storesRealItems(hostile));
    }

    @Test
    void aClickInThePlayersOwnInventoryIsHandled() {
        assertTrue(ExpiredGearReaper.holdsRealItems(
                window(InventoryType.PLAYER, mock(Player.class))));
        assertTrue(ExpiredGearReaper.holdsRealItems(
                window(InventoryType.CHEST, mock(Chest.class))));
    }

    @Test
    void aClickOnAPluginMenuIconIsIgnored() {
        // Blanking a menu's own icon and then cancelling the click that was
        // about to be handled would break the menu, not destroy anything real.
        assertFalse(ExpiredGearReaper.holdsRealItems(
                window(InventoryType.CHEST, mock(InventoryHolder.class))));
        // Clicking outside any inventory reports a null clicked inventory.
        assertFalse(ExpiredGearReaper.holdsRealItems(null));
    }

    @Test
    void withoutProvenanceNothingIsEverDestroyed() {
        // Keyshop provenance can be unavailable at startup. Timed gear must
        // then simply keep working, never be deleted on an unverifiable guess.
        ExpiredGearReaper reaper = new ExpiredGearReaper(null);

        assertFalse(reaper.expired(null));
        assertEquals(0, reaper.sweep(mock(Inventory.class)));
        assertEquals(0, reaper.sweep(null));
        assertEquals(List.of(), reaper.removeExpired(mock(Inventory.class)));
    }

    @Test
    void theSameGearInSeveralSlotsIsReportedOnce() {
        /*
         * A player who stashed two of the same expired axe should be told what
         * happened once. Repeating the line per stack buries the explanation,
         * which is the only reason the message exists.
         */
        List<ItemStack> reported = new ArrayList<>();
        ExpiredGearReaper reaper = new ExpiredGearReaper(
                null, (player, expired, reason) -> reported.add(expired));
        Player player = mock(Player.class);

        reaper.announce(player, List.of(named("Mythic Axe"), named("Mythic Axe")));
        assertEquals(1, reported.size());

        reaper.announce(player, List.of(named("Mythic Axe"), named("Mythic Pickaxe")));
        assertEquals(3, reported.size());
    }

    @Test
    void thereIsNothingToReportWithoutAPlayerOrAnItem() {
        List<ItemStack> reported = new ArrayList<>();
        ExpiredGearReaper reaper = new ExpiredGearReaper(
                null, (player, expired, reason) -> reported.add(expired));

        reaper.announce(null, List.of(named("Mythic Axe")));
        reaper.announce(mock(Player.class), List.of());
        reaper.announce(mock(Player.class), (ItemStack) null);

        assertEquals(List.of(), reported);
    }

    @Test
    void aNotifierThatThrowsCannotUndoTheRemoval() {
        // The item is already gone by the time this runs. A failure to explain
        // it must not propagate into the inventory event that destroyed it.
        ExpiredGearReaper reaper = new ExpiredGearReaper(null, (player, expired, reason) -> {
            throw new IllegalStateException("chat is down");
        });

        reaper.announce(mock(Player.class), named("Mythic Axe"));
    }

    @Test
    void everyExpiredSlotIsClearedAndTheSurvivorsAreLeftAlone() {
        KeyShopProvenanceService provenance = mock(KeyShopProvenanceService.class);
        ItemStack expiredAxe = gear("Mythic Axe");
        ItemStack ordinaryDirt = gear("Dirt");
        ItemStack expiredPickaxe = gear("Mythic Pickaxe");
        when(provenance.spent(expiredAxe, NOW)).thenReturn(true);
        when(provenance.spent(expiredPickaxe, NOW)).thenReturn(true);
        Inventory inventory = contents(expiredAxe, ordinaryDirt, expiredPickaxe);
        List<ItemStack> reported = new ArrayList<>();
        ExpiredGearReaper reaper = reaper(provenance, reported);

        List<ItemStack> destroyed = reaper.removeExpired(inventory);

        assertEquals(List.of(expiredAxe, expiredPickaxe), destroyed);
        verify(inventory).setItem(0, null);
        verify(inventory).setItem(2, null);
        verify(inventory, never()).setItem(eq(1), any());
    }

    @Test
    void sweepingReportsExactlyWhatItDestroyed() {
        KeyShopProvenanceService provenance = mock(KeyShopProvenanceService.class);
        ItemStack expiredAxe = gear("Mythic Axe");
        ItemStack secondAxe = gear("Mythic Axe");
        ItemStack expiredPickaxe = gear("Mythic Pickaxe");
        when(provenance.spent(expiredAxe, NOW)).thenReturn(true);
        when(provenance.spent(secondAxe, NOW)).thenReturn(true);
        when(provenance.spent(expiredPickaxe, NOW)).thenReturn(true);
        List<ItemStack> reported = new ArrayList<>();
        ExpiredGearReaper reaper = reaper(provenance, reported);

        int cleared = reaper.sweep(
                contents(expiredAxe, secondAxe, expiredPickaxe), mock(Player.class));

        // Three stacks emptied, but the duplicate axe is explained once.
        assertEquals(3, cleared);
        assertEquals(List.of(expiredAxe, expiredPickaxe), reported);
    }

    @Test
    void onlineSweepDestroysExpiredGearWithoutWaitingForInteraction() {
        KeyShopProvenanceService provenance = mock(KeyShopProvenanceService.class);
        ItemStack inventoryGear = gear("Inventory Destroyer");
        ItemStack enderGear = gear("Ender Destroyer");
        ItemStack cursorGear = gear("Cursor Destroyer");
        ItemStack chestGear = gear("Chest Destroyer");
        when(provenance.spent(inventoryGear, NOW)).thenReturn(true);
        when(provenance.spent(enderGear, NOW)).thenReturn(true);
        when(provenance.spent(cursorGear, NOW)).thenReturn(true);
        when(provenance.spent(chestGear, NOW)).thenReturn(true);

        Player player = mock(Player.class);
        PlayerInventory inventory = mock(PlayerInventory.class);
        when(inventory.getContents()).thenReturn(new ItemStack[] {inventoryGear});
        when(player.getInventory()).thenReturn(inventory);
        Inventory enderChest = contents(enderGear);
        when(player.getEnderChest()).thenReturn(enderChest);
        when(player.getItemOnCursor()).thenReturn(cursorGear);
        Inventory chest = contents(chestGear);
        when(chest.getHolder(false)).thenReturn(mock(Chest.class));
        InventoryView view = mock(InventoryView.class);
        when(view.getTopInventory()).thenReturn(chest);
        when(player.getOpenInventory()).thenReturn(view);
        List<ItemStack> reported = new ArrayList<>();

        int destroyed = reaper(provenance, reported).sweepOnlinePlayer(player);

        assertEquals(4, destroyed);
        verify(inventory).setItem(0, null);
        verify(enderChest).setItem(0, null);
        verify(player).setItemOnCursor(null);
        verify(chest).setItem(0, null);
        assertEquals(
                List.of(inventoryGear, enderGear, cursorGear, chestGear),
                reported);
    }

    @Test
    void shulkerSweepRemovesOnlyExpiredGearAndPreservesValidContents() {
        KeyShopProvenanceService provenance = mock(KeyShopProvenanceService.class);
        ItemStack expired = gear("Expired Destroyer");
        ItemStack valid = gear("Valid Destroyer");
        when(provenance.spent(expired, NOW)).thenReturn(true);
        StatefulShulker shulker = shulker(expired, valid);
        Inventory inventory = contents(shulker.item());
        List<ItemStack> reported = new ArrayList<>();

        List<ItemStack> destroyed = reaper(provenance, reported).removeExpired(inventory);

        assertEquals(List.of(expired), destroyed);
        assertNull(shulker.contents().get()[0]);
        assertEquals(valid, shulker.contents().get()[1]);
        verify(inventory).setItem(0, shulker.replacement());
        verify(shulker.item(), never()).setItemMeta(any());
        verify(provenance, atLeastOnce()).spent(valid, NOW);
    }

    @Test
    void shulkerWithNothingSpentIsNeverClonedOrDecodedIntoABlockState() {
        KeyShopProvenanceService provenance = mock(KeyShopProvenanceService.class);
        ItemStack valid = gear("Valid Destroyer");
        StatefulShulker shulker = shulker(valid, gear("Second Destroyer"));
        Inventory inventory = contents(shulker.item());

        assertEquals(List.of(), reaper(provenance, new ArrayList<>()).removeExpired(inventory));
        verify(shulker.item(), never()).clone();
        verify(shulker.item(), never()).getItemMeta();
        verify(shulker.replacement(), never()).getItemMeta();
        verify(inventory, never()).setItem(anyInt(), any());
    }

    @Test
    void shulkerWithoutAContainerComponentHoldsNothingToReap() {
        KeyShopProvenanceService provenance = mock(KeyShopProvenanceService.class);
        StatefulShulker shulker = shulker();
        when(shulker.item().getData(DataComponentTypes.CONTAINER)).thenReturn(null);
        Inventory inventory = contents(shulker.item());

        assertEquals(List.of(), reaper(provenance, new ArrayList<>()).removeExpired(inventory));
        verify(shulker.item(), never()).clone();
    }

    @Test
    void anUnreadableShulkerComponentDestroysNothing() {
        KeyShopProvenanceService provenance = mock(KeyShopProvenanceService.class);
        ItemStack expired = gear("Expired");
        when(provenance.spent(expired, NOW)).thenReturn(true);
        StatefulShulker shulker = shulker(expired);
        when(shulker.item().getData(DataComponentTypes.CONTAINER)).thenThrow(new IllegalStateException("gone"));
        Inventory inventory = contents(shulker.item());

        assertEquals(List.of(), reaper(provenance, new ArrayList<>()).removeExpired(inventory));
        verify(inventory, never()).setItem(anyInt(), any());
    }

    @Test
    void onlineSweepVisitsEveryPlayerOncePerSecondSpreadAcrossTheTicks() {
        List<Player> online = new ArrayList<>();
        for (int i = 0; i < 45; i++) {
            Player player = mock(Player.class);
            when(player.isOnline()).thenReturn(true);
            online.add(player);
        }
        java.util.Map<Player, Integer> visits = new java.util.HashMap<>();
        List<Integer> perTick = new ArrayList<>();
        int[] thisTick = {0};
        OnlineGearSweep sweep = new OnlineGearSweep(() -> online, player -> {
            visits.merge(player, 1, Integer::sum);
            thisTick[0]++;
        });
        for (int tick = 0; tick < OnlineGearSweep.TICKS_PER_ROUND; tick++) {
            thisTick[0] = 0;
            sweep.run();
            perTick.add(thisTick[0]);
        }
        assertEquals(45, visits.size());
        assertTrue(visits.values().stream().allMatch(count -> count == 1));
        // ceil(45 / 20) = 3: never more than that in a single tick.
        assertTrue(perTick.stream().allMatch(count -> count <= 3), perTick.toString());

        // Next second: a player who left is skipped, one who joined is picked up.
        Player left = online.remove(0);
        when(left.isOnline()).thenReturn(false);
        Player joined = mock(Player.class);
        when(joined.isOnline()).thenReturn(true);
        online.add(joined);
        for (int tick = 0; tick < OnlineGearSweep.TICKS_PER_ROUND; tick++) {
            sweep.run();
        }
        assertEquals(1, visits.get(left));
        assertEquals(1, visits.get(joined));
        assertTrue(online.stream().filter(player -> player != joined)
                .allMatch(player -> visits.get(player) == 2));
    }

    @Test
    void onlineSweepSurvivesAPlayerWhoseSweepThrows() {
        Player broken = mock(Player.class);
        when(broken.isOnline()).thenReturn(true);
        Player fine = mock(Player.class);
        when(fine.isOnline()).thenReturn(true);
        List<Player> swept = new ArrayList<>();
        OnlineGearSweep sweep = new OnlineGearSweep(() -> List.of(broken, fine), player -> {
            if (player == broken) {
                throw new IllegalStateException("unreadable");
            }
            swept.add(player);
        });
        for (int tick = 0; tick < OnlineGearSweep.TICKS_PER_ROUND; tick++) {
            sweep.run();
        }
        assertEquals(List.of(fine), swept);
    }

    @Test
    void shulkerOnCursorLosesOnlyVerifiedSpentContents() {
        KeyShopProvenanceService provenance = mock(KeyShopProvenanceService.class);
        ItemStack expired = gear("Expired");
        ItemStack valid = gear("Valid");
        when(provenance.spent(expired, NOW)).thenReturn(true);
        StatefulShulker shulker = shulker(expired, valid);
        Player player = mock(Player.class);
        when(player.getItemOnCursor()).thenReturn(shulker.item());
        List<ItemStack> reported = new ArrayList<>();

        assertEquals(1, reaper(provenance, reported).sweepOnlinePlayer(player));
        verify(player).setItemOnCursor(shulker.replacement());
        verify(shulker.item(), never()).setItemMeta(any());
        assertNull(shulker.contents().get()[0]);
        assertEquals(valid, shulker.contents().get()[1]);
        assertEquals(List.of(expired), reported);
    }

    @Test
    void failedShulkerRewriteNeverReplacesTheOriginalOrAnnouncesDestruction() {
        KeyShopProvenanceService provenance = mock(KeyShopProvenanceService.class);
        ItemStack expired = gear("Expired");
        when(provenance.spent(expired, NOW)).thenReturn(true);
        StatefulShulker shulker = shulker(expired);
        when(shulker.replacement().setItemMeta(any())).thenReturn(false);
        Player player = mock(Player.class);
        when(player.getItemOnCursor()).thenReturn(shulker.item());
        List<ItemStack> reported = new ArrayList<>();

        assertEquals(0, reaper(provenance, reported).sweepOnlinePlayer(player));
        verify(player, never()).setItemOnCursor(any());
        verify(shulker.item(), never()).setItemMeta(any());
        assertTrue(reported.isEmpty());
    }

    @Test
    void gearThatHasNotRunOutIsNeverTouched() {
        KeyShopProvenanceService provenance = mock(KeyShopProvenanceService.class);
        ItemStack liveAxe = gear("Mythic Axe");
        Inventory inventory = contents(liveAxe);
        List<ItemStack> reported = new ArrayList<>();

        assertEquals(List.of(), reaper(provenance, reported).removeExpired(inventory));
        verify(inventory, never()).setItem(anyInt(), any());
        assertEquals(List.of(), reported);
    }

    @Test
    void aProvenanceServiceThatThrowsDestroysNothing() {
        // Destruction is irreversible, so an unverifiable item fails closed.
        KeyShopProvenanceService provenance = mock(KeyShopProvenanceService.class);
        ItemStack axe = gear("Mythic Axe");
        when(provenance.spent(axe, NOW)).thenThrow(new IllegalStateException("closed"));
        Inventory inventory = contents(axe);

        assertEquals(List.of(), reaper(provenance, new ArrayList<>())
                .removeExpired(inventory));
        verify(inventory, never()).setItem(anyInt(), any());
    }

    @Test
    void theLastBlockDestroysTheExactStackThatWasCharged() {
        KeyShopProvenanceService provenance = mock(KeyShopProvenanceService.class);
        ItemStack charged = gear("Mythic Pickaxe");
        ItemStack staleHandView = gear("Mythic Pickaxe");
        when(provenance.recordBlockBroken(charged)).thenReturn(3_500);
        when(provenance.spent(charged, NOW)).thenReturn(true);

        Player player = mock(Player.class);
        PlayerInventory inventory = mock(PlayerInventory.class);
        when(player.getInventory()).thenReturn(inventory);
        // A second accessor may expose the pre-write stack. The reaper must
        // therefore decide against the exact object whose tally it increased.
        when(inventory.getItemInMainHand()).thenReturn(charged, staleHandView);
        BlockBreakEvent event = mock(BlockBreakEvent.class);
        when(event.getPlayer()).thenReturn(player);
        List<ItemStack> reported = new ArrayList<>();

        reaper(provenance, reported).onBlockBreak(event);

        verify(inventory).setItemInMainHand(charged);
        verify(inventory).setItemInMainHand(null);
        verify(provenance).spent(charged, NOW);
        verify(provenance, never()).spent(staleHandView, NOW);
        assertEquals(List.of(charged), reported);
    }

    @Test
    void aTimedToolStillBreaksOnAHitWithoutABlockBudget() {
        KeyShopProvenanceService provenance = mock(KeyShopProvenanceService.class);
        ItemStack expired = gear("Mythic Axe");
        when(provenance.recordBlockBroken(expired)).thenReturn(0);
        when(provenance.spent(expired, NOW)).thenReturn(true);

        Player player = mock(Player.class);
        PlayerInventory inventory = mock(PlayerInventory.class);
        when(player.getInventory()).thenReturn(inventory);
        when(inventory.getItemInMainHand()).thenReturn(expired);
        BlockBreakEvent event = mock(BlockBreakEvent.class);
        when(event.getPlayer()).thenReturn(player);
        List<ItemStack> reported = new ArrayList<>();

        reaper(provenance, reported).onBlockBreak(event);

        verify(inventory, never()).setItemInMainHand(expired);
        verify(inventory).setItemInMainHand(null);
        assertEquals(List.of(expired), reported);
    }

    @Test
    void anInventoryWhoseContentsCannotBeReadIsLeftAlone() {
        KeyShopProvenanceService provenance = mock(KeyShopProvenanceService.class);
        Inventory hostile = mock(Inventory.class);
        when(hostile.getContents()).thenThrow(new IllegalStateException("gone"));

        assertEquals(List.of(), reaper(provenance, new ArrayList<>())
                .removeExpired(hostile));
        verify(hostile, never()).setItem(anyInt(), any());
    }

    @Test
    void emptySlotsNeverCostASignatureCheck() {
        /*
         * Verifying is a full item serialization plus SHA-256 and HMAC. Every
         * slot of every inventory a player opens runs through here, and most
         * of them are empty, so nothing may reach the provenance service.
         */
        KeyShopProvenanceService provenance = mock(KeyShopProvenanceService.class);
        ItemStack air = mock(ItemStack.class);
        when(air.getType()).thenReturn(Material.AIR);
        ItemStack emptyStack = mock(ItemStack.class);
        when(emptyStack.getType()).thenReturn(Material.NETHERITE_AXE);
        when(emptyStack.getAmount()).thenReturn(0);

        ExpiredGearReaper reaper = reaper(provenance, new ArrayList<>());
        assertFalse(reaper.expired(air));
        assertFalse(reaper.expired(emptyStack));
        assertFalse(reaper.expired(null));

        verify(provenance, never()).spent(any(), anyLong());
    }

    private static ExpiredGearReaper reaper(
            KeyShopProvenanceService provenance,
            List<ItemStack> reported
    ) {
        return new ExpiredGearReaper(
                provenance,
                (player, expired, reason) -> reported.add(expired),
                () -> NOW);
    }

    private static Inventory contents(ItemStack... stacks) {
        Inventory inventory = mock(Inventory.class);
        when(inventory.getContents()).thenReturn(stacks);
        return inventory;
    }

    private static ItemStack gear(String displayName) {
        ItemStack stack = named(displayName);
        when(stack.getType()).thenReturn(Material.NETHERITE_AXE);
        when(stack.getAmount()).thenReturn(1);
        return stack;
    }

    private static ItemStack named(String displayName) {
        ItemStack stack = mock(ItemStack.class);
        ItemMeta meta = mock(ItemMeta.class);
        when(stack.getItemMeta()).thenReturn(meta);
        when(meta.hasDisplayName()).thenReturn(true);
        when(meta.displayName()).thenReturn(Component.text(displayName));
        return stack;
    }

    private static StatefulShulker shulker(ItemStack... initial) {
        ItemStack item = mock(ItemStack.class);
        when(item.getType()).thenReturn(Material.BLUE_SHULKER_BOX);
        when(item.getAmount()).thenReturn(1);
        ItemStack replacement = mock(ItemStack.class);
        when(item.clone()).thenReturn(replacement);
        BlockStateMeta meta = mock(BlockStateMeta.class);
        ShulkerBox state = mock(ShulkerBox.class);
        Inventory inventory = mock(Inventory.class);
        AtomicReference<ItemStack[]> contents = new AtomicReference<>(
                java.util.Arrays.copyOf(initial, 27));
        when(replacement.getItemMeta()).thenReturn(meta);
        when(replacement.setItemMeta(meta)).thenReturn(true);
        when(meta.getBlockState()).thenReturn(state);
        when(state.getInventory()).thenReturn(inventory);
        when(inventory.getStorageContents()).thenAnswer(
                ignored -> java.util.Arrays.copyOf(contents.get(), 27));
        doAnswer(invocation -> {
            contents.set(java.util.Arrays.copyOf(
                    invocation.getArgument(0, ItemStack[].class), 27));
            return null;
        }).when(inventory).setStorageContents(any(ItemStack[].class));
        // The item's own container component: what the read-only pre-check sees.
        ItemContainerContents stored = mock(ItemContainerContents.class);
        when(stored.contents()).thenAnswer(ignored -> java.util.Arrays.asList(contents.get()));
        when(item.getData(DataComponentTypes.CONTAINER)).thenReturn(stored);
        return new StatefulShulker(item, replacement, contents);
    }

    private static Inventory window(InventoryType type, InventoryHolder holder) {
        Inventory inventory = mock(Inventory.class);
        when(inventory.getHolder(false)).thenReturn(holder);
        when(inventory.getType()).thenReturn(type);
        return inventory;
    }

    private record StatefulShulker(
            ItemStack item,
            ItemStack replacement,
            AtomicReference<ItemStack[]> contents
    ) {
    }
}
