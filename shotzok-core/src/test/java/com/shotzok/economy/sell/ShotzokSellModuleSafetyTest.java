package com.shotzok.economy.sell;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.sound.ConfiguredSound;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.ShotzokMoneyModule;
import com.shotzok.economy.money.config.MoneyConfig;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedConstruction;

class ShotzokSellModuleSafetyTest {
    private static final String CATALOGUE = "d".repeat(64);

    @BeforeAll
    static void installPaperRegistry() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void sellReservationGuiUsesFiveRows() {
        assertEquals(45, ShotzokSellModule.INVENTORY_SIZE);
    }

    @Test
    void originNavigationWaitsForCashDeliveryAfterPublishingTheDurableReceipt() throws Exception {
        var fixture = moduleFixture();
        var total = MoneyAmount.ofCents(250_000);
        var receipt = new CompletedSellReceipt(1, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), total, List.of(new CompletedSellReceipt.Line("minecraft:stone", 1, total)),
                new byte[32], CATALOGUE, Instant.now(), new byte[32]);
        var receiptLoad = new CompletableFuture<Optional<CompletedSellReceipt>>();
        var payout = new CompletableFuture<Boolean>();
        when(fixture.persistence().receipt(receipt.saleId())).thenReturn(receiptLoad);
        when(fixture.plugin().paySellCash(receipt)).thenReturn(payout);
        var manager = mock(org.bukkit.plugin.PluginManager.class);
        when(fixture.plugin().getServer().getPluginManager()).thenReturn(manager);
        Runnable navigate = mock(Runnable.class);
        invoke(fixture.module(), "publishDurableReceipt", new Class<?>[]{UUID.class, Runnable.class},
                receipt.saleId(), navigate);
        verify(navigate, never()).run();
        verify(fixture.plugin(), never()).paySellCash(any());
        receiptLoad.complete(Optional.of(receipt));
        verify(manager).callEvent(any(CompletedSellEvent.class));
        verify(fixture.plugin()).paySellCash(receipt);
        verify(navigate, never()).run();
        payout.complete(true);
        verify(navigate).run();
    }

    @Test
    void unavailableReceiptStillReturnsToTheOriginMenuWithoutPayingCash() throws Exception {
        var fixture = moduleFixture();
        UUID sale = UUID.randomUUID();
        when(fixture.persistence().receipt(sale)).thenReturn(CompletableFuture.completedFuture(Optional.empty()));
        Runnable navigate = mock(Runnable.class);
        invoke(fixture.module(), "publishDurableReceipt", new Class<?>[]{UUID.class, Runnable.class}, sale, navigate);
        verify(navigate).run();
        verify(fixture.plugin(), never()).paySellCash(any());
    }

    @Test
    void bedrockClicksResyncOnceAfterVanillaAndStopWhenTheViewCloses() throws Exception {
        ModuleFixture fixture = moduleFixture();
        Player owner = player(UUID.randomUUID());
        when(owner.isOnline()).thenReturn(true);
        Inventory top = inventory(UUID.randomUUID());
        Object session = addSession(fixture.module(), owner, top,
                ((SellInventoryHolder) top.getHolder(false)).sessionId());
        InventoryView view = mock(InventoryView.class);
        when(view.getTopInventory()).thenReturn(top);
        when(owner.getOpenInventory()).thenReturn(view);
        org.bukkit.event.inventory.InventoryOpenEvent open = mock(org.bukkit.event.inventory.InventoryOpenEvent.class);
        when(open.getInventory()).thenReturn(top);
        when(open.getPlayer()).thenReturn(owner);
        try (var clients = org.mockito.Mockito.mockStatic(com.shotzok.core.BedrockClients.class)) {
            clients.when(() -> com.shotzok.core.BedrockClients.isBedrock(owner.getUniqueId())).thenReturn(true);
            fixture.module().onNativeInventoryOpen(open);
        }
        assertTrue(fixture.module().bedrockSellView(owner.getUniqueId()));
        java.util.List<Runnable> queued = new java.util.ArrayList<>();
        when(fixture.scheduler().runTask(eq(fixture.plugin()), any(Runnable.class))).thenAnswer(call -> {
            queued.add(call.getArgument(1));
            return mock(BukkitTask.class);
        });
        InventoryClickEvent shift = click(owner, top, 45, owner.getInventory(), 0, ClickType.SHIFT_LEFT);
        fixture.module().onInventoryClick(shift);
        fixture.module().onInventoryClick(shift);
        verify(shift, never()).setCancelled(true);
        assertEquals(1, queued.size());
        verify(owner, never()).updateInventory();
        queued.remove(0).run();
        verify(owner, times(1)).updateInventory();

        InventoryClickEvent drop = click(owner, top, 0, top, 0, ClickType.CONTROL_DROP);
        fixture.module().onInventoryClick(drop);
        verify(drop).setCancelled(true);
        setSessionPhase(session, "CLOSING");
        InventoryCloseEvent close = mock(InventoryCloseEvent.class);
        when(close.getInventory()).thenReturn(top);
        when(close.getPlayer()).thenReturn(owner);
        fixture.module().onInventoryClose(close);
        assertFalse(fixture.module().bedrockSellView(owner.getUniqueId()));
        // Pending click refresh is stale; only the close refresh restores normal tooltips.
        queued.remove(0).run();
        verify(owner, times(1)).updateInventory();
        queued.remove(0).run();
        verify(owner, times(2)).updateInventory();
    }

    @Test
    void nativeShulkerRewriteFailureCannotSellContentsAndReturnTheOriginalBox() throws Exception {
        ModuleFixture fixture = moduleFixture();
        Player owner = player(UUID.randomUUID());
        Object session = addSession(fixture.module(), owner, inventory(UUID.randomUUID()), UUID.randomUUID());
        SellShulkerTransfer transfer = mock(SellShulkerTransfer.class);
        setField(fixture.module(), "shulkerTransfer", transfer);
        ItemStack shell = ChestSaleSelectionTest.item(Material.SHULKER_BOX, 1);
        ItemStack stone = ChestSaleSelectionTest.item(Material.STONE, 2);
        java.util.ArrayList<ItemStack> contents = new java.util.ArrayList<>(java.util.Collections.nCopies(27, null));
        contents.set(0, stone);
        when(transfer.contents(shell)).thenReturn(Optional.of(contents));
        when(transfer.escrowContent(eq(stone), any(), any(), eq(0))).thenReturn(stone);
        when(transfer.remainder(eq(shell), any(), any(), any())).thenThrow(new IllegalStateException("unreadable shell"));
        java.util.ArrayList<ItemStack> sold = new java.util.ArrayList<>();
        java.util.ArrayList<ItemStack> returned = new java.util.ArrayList<>();
        java.util.ArrayList<ItemStack> rejected = new java.util.ArrayList<>();
        invoke(fixture.module(), "splitShulkerSelection",
                new Class<?>[]{nestedClass("Session"), ItemStack.class, List.class, List.class, List.class, List.class, List.class},
                session, shell, sold, returned, rejected, new java.util.ArrayList<String>(), new java.util.ArrayList<ItemStack>());
        assertTrue(sold.isEmpty()); assertTrue(returned.isEmpty()); assertEquals(List.of(shell), rejected);
    }

    @Test
    void nativeShulkerCannotSellAnAnvilRenamedContainedStack() throws Exception {
        ModuleFixture fixture = moduleFixture();
        Player owner = player(UUID.randomUUID());
        Object session = addSession(fixture.module(), owner, inventory(UUID.randomUUID()), UUID.randomUUID());
        SellShulkerTransfer transfer = mock(SellShulkerTransfer.class);
        setField(fixture.module(), "shulkerTransfer", transfer);
        ItemStack shell = ChestSaleSelectionTest.item(Material.SHULKER_BOX, 1);
        ItemStack renamed = ChestSaleSelectionTest.item(Material.STONE, 64);
        when(renamed.getItemMeta().hasDisplayName()).thenReturn(true);
        java.util.ArrayList<ItemStack> contents = new java.util.ArrayList<>(java.util.Collections.nCopies(27, null));
        contents.set(0, renamed);
        when(transfer.contents(shell)).thenReturn(Optional.of(contents));
        java.util.ArrayList<ItemStack> sold = new java.util.ArrayList<>();
        java.util.ArrayList<ItemStack> rejected = new java.util.ArrayList<>();
        invoke(fixture.module(), "splitShulkerSelection",
                new Class<?>[]{nestedClass("Session"), ItemStack.class, List.class, List.class, List.class, List.class, List.class},
                session, shell, sold, new java.util.ArrayList<ItemStack>(), rejected,
                new java.util.ArrayList<String>(), new java.util.ArrayList<ItemStack>());
        assertTrue(sold.isEmpty()); assertEquals(List.of(shell), rejected);
    }

    @Test
    void liveReceiptEventPublishesOnlyForTheFirstDurableCompletion() {
        UUID saleId = UUID.randomUUID();
        SellSagaSnapshot completed = mock(SellSagaSnapshot.class);
        when(completed.state()).thenReturn(SellSagaState.COMPLETED);

        assertTrue(ShotzokSellModule.shouldPublishLiveReceipt(
                new SellStorageResult(
                        saleId,
                        SellStorageStatus.APPLIED,
                        Optional.of(completed),
                        "")));
        assertFalse(ShotzokSellModule.shouldPublishLiveReceipt(
                new SellStorageResult(
                        saleId,
                        SellStorageStatus.ALREADY_APPLIED,
                        Optional.of(completed),
                        "")));
        assertFalse(java.util.Arrays.stream(
                        ShotzokSellModule.class.getDeclaredFields())
                .anyMatch(field -> field.getName().equals(
                        "deliveredLiveEvents")));
    }

    void staleInventoryWithReplayedHolderCannotRouteClickDragOrClose() throws Exception {
        ModuleFixture fixture = moduleFixture();
        Player owner = player(UUID.randomUUID());
        UUID sessionId = UUID.randomUUID();
        Inventory currentInventory = inventory(sessionId);
        Object session = addSession(fixture.module(), owner, currentInventory, sessionId);

        Inventory staleInventory = inventory(sessionId);
        InventoryClickEvent staleClick = click(owner, staleInventory, 0);
        InventoryDragEvent staleDrag = mock(InventoryDragEvent.class);
        InventoryView staleDragView = mock(InventoryView.class);
        when(staleDrag.getView()).thenReturn(staleDragView);
        when(staleDragView.getTopInventory()).thenReturn(staleInventory);
        InventoryCloseEvent staleClose = mock(InventoryCloseEvent.class);
        when(staleClose.getInventory()).thenReturn(staleInventory);

        fixture.module().onInventoryClick(staleClick);
        fixture.module().onInventoryDrag(staleDrag);
        fixture.module().onInventoryClose(staleClose);

        verify(staleClick, never()).setCancelled(true);
        verify(staleDrag, never()).setCancelled(true);
        assertSame(session, sessions(fixture.module()).get(owner.getUniqueId()));

        InventoryClickEvent currentClick = click(owner, currentInventory, 0);
        fixture.module().onInventoryClick(currentClick);
        verify(currentClick).setCancelled(true);
    }

    @Test
    void currentSessionInventoryCannotBeDrivenByAnotherPlayer() throws Exception {
        ModuleFixture fixture = moduleFixture();
        Player owner = player(UUID.randomUUID());
        Player otherPlayer = player(UUID.randomUUID());
        UUID sessionId = UUID.randomUUID();
        Inventory inventory = inventory(sessionId);
        Object session = addSession(fixture.module(), owner, inventory, sessionId);

        InventoryClickEvent foreignClick = click(otherPlayer, inventory, 53);
        fixture.module().onInventoryClick(foreignClick);

        verify(foreignClick).setCancelled(true);
        verify(fixture.persistence(), never()).prepare(any());
        assertEquals("RESERVING", phase(session));
        assertSame(session, sessions(fixture.module()).get(owner.getUniqueId()));
    }

    @Test
    void ordinaryDamageDoesNotCloseSellOrMakeThePlayerInvulnerable()
            throws Exception {
        ModuleFixture fixture = moduleFixture();
        Player owner = player(UUID.randomUUID());
        when(owner.getHealth()).thenReturn(20.0D);
        UUID sessionId = UUID.randomUUID();
        addSession(fixture.module(), owner, inventory(sessionId), sessionId);
        EntityDamageEvent damage = mock(EntityDamageEvent.class);
        when(damage.getEntity()).thenReturn(owner);
        when(damage.getFinalDamage()).thenReturn(5.0D);

        fixture.module().onBarrierDamage(damage);

        verify(damage, never()).setCancelled(true);
        verify(owner, never()).closeInventory();
        assertTrue(sessions(fixture.module()).containsKey(owner.getUniqueId()));
    }

    @Test
    void openSellMenuDoesNotRefuseVanillaGroundItemPickup() throws Exception {
        ModuleFixture fixture = moduleFixture();
        Player owner = player(UUID.randomUUID());
        UUID sessionId = UUID.randomUUID();
        addSession(fixture.module(), owner, inventory(sessionId), sessionId);
        EntityPickupItemEvent pickup = mock(EntityPickupItemEvent.class);
        when(pickup.getEntity()).thenReturn(owner);

        fixture.module().onBarrierPickup(pickup);

        verify(pickup, never()).setCancelled(true);
    }

    @Test
    void nativeDoubleClickSchedulesAuthoritativeCursorResync() throws Exception {
        ModuleFixture fixture = moduleFixture();
        Player owner = player(UUID.randomUUID());
        when(owner.isOnline()).thenReturn(true);
        UUID sessionId = UUID.randomUUID();
        Inventory top = inventory(sessionId);
        InventoryView openView = mock(InventoryView.class);
        when(owner.getOpenInventory()).thenReturn(openView);
        when(openView.getTopInventory()).thenReturn(top);
        addSession(fixture.module(), owner, top, sessionId);

        fixture.module().onInventoryClick(click(
                owner,
                top,
                45,
                owner.getInventory(),
                0,
                ClickType.DOUBLE_CLICK));

        verify(owner).updateInventory();
    }

    void normalClicksUseVirtualPickupPlaceAndReturnWithoutMovingAuthority()
            throws Exception {
        ModuleFixture fixture = moduleFixture();
        PlayerState state = statefulPlayer(fixture, UUID.randomUUID());
        Inventory top = inventory(UUID.randomUUID());
        Object session = addSession(
                fixture.module(), state.player(), top,
                ((SellInventoryHolder) top.getHolder(false)).sessionId());
        SellEligibilityPolicy eligibility = mock(SellEligibilityPolicy.class);
        when(eligibility.evaluate(any(), any())).thenReturn(
                SellEligibilityPolicy.Result.allowed());
        setField(fixture.module(), "eligibility", eligibility);
        ItemStack source = mock(ItemStack.class);
        when(source.getType()).thenReturn(Material.STONE);
        when(source.getAmount()).thenReturn(16);
        when(source.clone()).thenReturn(source);
        when(source.serializeAsBytes()).thenReturn(
                "virtual-stone".getBytes(StandardCharsets.UTF_8));
        supportEditableMeta(source);
        state.slots().put(12, source);

        fixture.module().onInventoryClick(click(
                state.player(), top, 45, state.player().getInventory(), 12,
                ClickType.LEFT));

        assertEquals(1, reservationCount(session));
        assertSame(source, state.slots().get(12));
        assertTrue(fixture.module().isControlItem(state.cursor().get()));

        org.bukkit.event.player.PlayerDropItemEvent drop =
                mock(org.bukkit.event.player.PlayerDropItemEvent.class);
        when(drop.getPlayer()).thenReturn(state.player());
        org.bukkit.event.player.PlayerSwapHandItemsEvent swap =
                mock(org.bukkit.event.player.PlayerSwapHandItemsEvent.class);
        when(swap.getPlayer()).thenReturn(state.player());
        fixture.module().onBarrierDrop(drop);
        fixture.module().onBarrierSwap(swap);
        verify(drop).setCancelled(true);
        verify(swap).setCancelled(true);

        fixture.module().onInventoryClick(click(
                state.player(), top, 7, top, 7, ClickType.LEFT));

        assertNull(state.cursor().get());
        assertEquals(7, reservationDisplaySlot(session, 12));
        verify(top).setItem(eq(7), any(ItemStack.class));

        fixture.module().onInventoryClick(click(
                state.player(), top, 7, top, 7, ClickType.LEFT));
        assertTrue(fixture.module().isControlItem(state.cursor().get()));

        fixture.module().onInventoryClick(click(
                state.player(), top, 45, state.player().getInventory(), 12,
                ClickType.LEFT));

        assertNull(state.cursor().get());
        assertEquals(0, reservationCount(session));
        assertSame(source, state.slots().get(12));
        verify(state.player().getInventory(), never()).setItem(
                eq(12), any(ItemStack.class));
    }

    void dragAndShiftClickMoveReservationsWithoutMovingAuthority()
            throws Exception {
        ModuleFixture fixture = moduleFixture();
        PlayerState state = statefulPlayer(fixture, UUID.randomUUID());
        Inventory top = inventory(UUID.randomUUID());
        Object session = addSession(
                fixture.module(), state.player(), top,
                ((SellInventoryHolder) top.getHolder(false)).sessionId());
        SellEligibilityPolicy eligibility = mock(SellEligibilityPolicy.class);
        when(eligibility.evaluate(any(), any())).thenReturn(
                SellEligibilityPolicy.Result.allowed());
        setField(fixture.module(), "eligibility", eligibility);
        ItemStack source = mock(ItemStack.class);
        when(source.getType()).thenReturn(Material.STONE);
        when(source.getAmount()).thenReturn(2);
        when(source.clone()).thenReturn(source);
        when(source.serializeAsBytes()).thenReturn(
                "virtual-diamond".getBytes(StandardCharsets.UTF_8));
        supportEditableMeta(source);
        state.slots().put(3, source);

        InventoryClickEvent shift = click(
                state.player(), top, 45, state.player().getInventory(), 3,
                ClickType.SHIFT_LEFT);
        fixture.module().onInventoryClick(shift);
        verify(shift).setCancelled(true);
        assertEquals(1, reservationCount(session));
        assertEquals(0, reservationDisplaySlot(session, 3));
        assertSame(source, state.slots().get(3));

        InventoryClickEvent shiftBack = click(
                state.player(), top, 0, top, 0,
                ClickType.SHIFT_LEFT);
        fixture.module().onInventoryClick(shiftBack);
        assertEquals(0, reservationCount(session));

        fixture.module().onInventoryClick(click(
                state.player(), top, 45, state.player().getInventory(), 3,
                ClickType.NUMBER_KEY));
        assertEquals(0, reservationCount(session));

        fixture.module().onInventoryClick(click(
                state.player(), top, 45, state.player().getInventory(), 3,
                ClickType.LEFT));
        InventoryDragEvent drag = mock(InventoryDragEvent.class);
        InventoryView view = mock(InventoryView.class);
        when(drag.getWhoClicked()).thenReturn(state.player());
        when(drag.getView()).thenReturn(view);
        when(view.getTopInventory()).thenReturn(top);
        when(drag.getRawSlots()).thenReturn(java.util.Set.of(8, 9));

        fixture.module().onInventoryDrag(drag);

        verify(drag).setCancelled(true);
        assertNull(state.cursor().get());
        assertEquals(8, reservationDisplaySlot(session, 3));
        assertSame(source, state.slots().get(3));
    }

    void shiftDoubleClickWithHeldStackMovesAllSimilarStacksBothWays()
            throws Exception {
        ModuleFixture fixture = moduleFixture();
        PlayerState state = statefulPlayer(fixture, UUID.randomUUID());
        Inventory top = inventory(UUID.randomUUID());
        Object session = addSession(
                fixture.module(), state.player(), top,
                ((SellInventoryHolder) top.getHolder(false)).sessionId());
        SellEligibilityPolicy eligibility = mock(SellEligibilityPolicy.class);
        when(eligibility.evaluate(any(), any())).thenReturn(
                SellEligibilityPolicy.Result.allowed());
        setField(fixture.module(), "eligibility", eligibility);

        ItemStack firstStone = sellStack(Material.STONE, 16, "bulk-stone-a");
        ItemStack secondStone = sellStack(Material.STONE, 32, "bulk-stone-b");
        ItemStack diamond = sellStack(Material.DIAMOND, 4, "bulk-diamond");
        when(firstStone.isSimilar(any(ItemStack.class))).thenAnswer(invocation -> {
            ItemStack other = invocation.getArgument(0, ItemStack.class);
            return other == firstStone || other == secondStone;
        });
        when(secondStone.isSimilar(any(ItemStack.class))).thenAnswer(invocation -> {
            ItemStack other = invocation.getArgument(0, ItemStack.class);
            return other == firstStone || other == secondStone;
        });
        state.slots().put(3, firstStone);
        state.slots().put(4, secondStone);
        state.slots().put(5, diamond);

        fixture.module().onInventoryClick(click(
                state.player(), top, 45, state.player().getInventory(), 3,
                ClickType.LEFT));
        fixture.module().onInventoryClick(click(
                state.player(), top, 55, state.player().getInventory(), 4,
                ClickType.SHIFT_LEFT));

        assertEquals(1, reservationCount(session));
        assertTrue(fixture.module().isControlItem(state.cursor().get()));

        fixture.module().onInventoryClick(click(
                state.player(), top, 55, state.player().getInventory(), 4,
                ClickType.SHIFT_LEFT));

        assertEquals(2, reservationCount(session));
        assertEquals(0, reservationDisplaySlot(session, 3));
        assertEquals(1, reservationDisplaySlot(session, 4));
        assertNull(state.cursor().get());
        assertSame(firstStone, state.slots().get(3));
        assertSame(secondStone, state.slots().get(4));
        assertSame(diamond, state.slots().get(5));

        fixture.module().onInventoryClick(click(
                state.player(), top, 0, top, 0, ClickType.LEFT));
        fixture.module().onInventoryClick(click(
                state.player(), top, 1, top, 1, ClickType.SHIFT_LEFT));

        assertEquals(2, reservationCount(session));
        assertTrue(fixture.module().isControlItem(state.cursor().get()));

        fixture.module().onInventoryClick(click(
                state.player(), top, 1, top, 1, ClickType.SHIFT_LEFT));

        assertEquals(0, reservationCount(session));
        assertNull(state.cursor().get());
        verify(state.player().getInventory(), never()).setItem(
                anyInt(), any(ItemStack.class));
    }

    void ordinaryClickAndDoubleClickNeverTriggerMatchingBulkMove()
            throws Exception {
        ModuleFixture fixture = moduleFixture();
        PlayerState state = statefulPlayer(fixture, UUID.randomUUID());
        Inventory top = inventory(UUID.randomUUID());
        Object session = addSession(
                fixture.module(), state.player(), top,
                ((SellInventoryHolder) top.getHolder(false)).sessionId());
        SellEligibilityPolicy eligibility = mock(SellEligibilityPolicy.class);
        when(eligibility.evaluate(any(), any())).thenReturn(
                SellEligibilityPolicy.Result.allowed());
        setField(fixture.module(), "eligibility", eligibility);

        ItemStack firstStone = sellStack(Material.STONE, 16, "plain-stone-a");
        ItemStack secondStone = sellStack(Material.STONE, 32, "plain-stone-b");
        when(firstStone.isSimilar(any(ItemStack.class))).thenReturn(true);
        when(secondStone.isSimilar(any(ItemStack.class))).thenReturn(true);
        state.slots().put(3, firstStone);
        state.slots().put(4, secondStone);

        fixture.module().onInventoryClick(click(
                state.player(), top, 45, state.player().getInventory(), 3,
                ClickType.LEFT));
        fixture.module().onInventoryClick(click(
                state.player(), top, 55, state.player().getInventory(), 4,
                ClickType.DOUBLE_CLICK));

        assertEquals(1, reservationCount(session));
        assertTrue(fixture.module().isControlItem(state.cursor().get()));

        fixture.module().onInventoryClick(click(
                state.player(), top, 55, state.player().getInventory(), 4,
                ClickType.LEFT));

        assertEquals(0, reservationCount(session));
        assertNull(state.cursor().get());
        assertSame(firstStone, state.slots().get(3));
        assertSame(secondStone, state.slots().get(4));
    }

    void closingWhileHoldingVirtualCursorReturnsItAndDoesNotSellIt()
            throws Exception {
        ModuleFixture fixture = moduleFixture();
        PlayerState state = statefulPlayer(fixture, UUID.randomUUID());
        Inventory top = inventory(UUID.randomUUID());
        Object session = addSession(
                fixture.module(), state.player(), top,
                ((SellInventoryHolder) top.getHolder(false)).sessionId());
        SellEligibilityPolicy eligibility = mock(SellEligibilityPolicy.class);
        when(eligibility.evaluate(any(), any())).thenReturn(
                SellEligibilityPolicy.Result.allowed());
        setField(fixture.module(), "eligibility", eligibility);
        ItemStack source = mock(ItemStack.class);
        when(source.getType()).thenReturn(Material.STONE);
        when(source.getAmount()).thenReturn(3);
        when(source.clone()).thenReturn(source);
        when(source.serializeAsBytes()).thenReturn(
                "virtual-gold".getBytes(StandardCharsets.UTF_8));
        supportEditableMeta(source);
        state.slots().put(4, source);

        fixture.module().onInventoryClick(click(
                state.player(), top, 45, state.player().getInventory(), 4,
                ClickType.LEFT));
        fixture.module().onInventoryClose(close(
                top, InventoryCloseEvent.Reason.PLAYER));

        assertNull(state.cursor().get());
        assertSame(source, state.slots().get(4));
        assertEquals("CLOSED", phase(session));
        verify(fixture.persistence(), never()).prepare(any());
    }

    void repeatedPlayerCloseCallbacksCreateOnlyOnePreparedSale() throws Exception {
        ModuleFixture fixture = moduleFixture();
        Player owner = player(UUID.randomUUID());
        UUID sessionId = UUID.randomUUID();
        Inventory inventory = inventory(sessionId);
        Object session = addSession(fixture.module(), owner, inventory, sessionId);
        reserveStone(session, owner, 4, 3, 125L);
        CompletableFuture<SellStorageResult> pending = new CompletableFuture<>();
        when(fixture.persistence().prepare(any())).thenReturn(pending);
        InventoryCloseEvent close = close(inventory, InventoryCloseEvent.Reason.PLAYER);

        fixture.module().onInventoryClose(close);
        fixture.module().onInventoryClose(close);

        verify(fixture.persistence()).prepare(any(SellPreparedSale.class));
        assertEquals("PREPARING", phase(session));
        assertTrue(saleId(session) instanceof UUID);
        assertTrue(playerDataBarriers(fixture.module()).contains(owner.getUniqueId()));
    }

    void forcedCloseReasonsNeverSubmitReservedItems() throws Exception {
        for (InventoryCloseEvent.Reason reason : InventoryCloseEvent.Reason.values()) {
            if (reason == InventoryCloseEvent.Reason.PLAYER) {
                continue;
            }
            ModuleFixture fixture = moduleFixture();
            Player owner = player(UUID.randomUUID());
            UUID sessionId = UUID.randomUUID();
            Inventory inventory = inventory(sessionId);
            Object session = addSession(
                    fixture.module(),
                    owner,
                    inventory,
                    sessionId);
            reserveStone(session, owner, 4, 3, 125L);

            fixture.module().onInventoryClose(close(inventory, reason));

            verify(fixture.persistence(), never()).prepare(any());
            assertEquals("CLOSED", phase(session));
            assertTrue(sessions(fixture.module()).isEmpty());
            assertTrue(playerDataBarriers(fixture.module()).isEmpty());
        }
    }

    void rejectedCloseTriggeredPrepareReleasesTheTemporaryBarrier()
            throws Exception {
        ModuleFixture fixture = moduleFixture();
        Player owner = player(UUID.randomUUID());
        UUID sessionId = UUID.randomUUID();
        Inventory inventory = inventory(sessionId);
        Object session = addSession(
                fixture.module(),
                owner,
                inventory,
                sessionId);
        reserveStone(session, owner, 4, 3, 125L);
        when(fixture.persistence().prepare(any())).thenReturn(
                CompletableFuture.completedFuture(new SellStorageResult(
                        UUID.randomUUID(),
                        SellStorageStatus.STORAGE_UNAVAILABLE,
                        Optional.empty(),
                        "TEST_REJECTION")));

        fixture.module().onInventoryClose(
                close(inventory, InventoryCloseEvent.Reason.PLAYER));

        assertEquals("CLOSED", phase(session));
        assertTrue(sessions(fixture.module()).isEmpty());
        assertTrue(playerDataBarriers(fixture.module()).isEmpty());
        verify(owner, times(2)).sendActionBar(
                any(net.kyori.adventure.text.Component.class));
    }

    void nonEmptyCursorCannotEnterTheEscrowSaveBarrier() throws Exception {
        ModuleFixture fixture = moduleFixture();
        Player owner = player(UUID.randomUUID());
        UUID sessionId = UUID.randomUUID();
        Inventory inventory = inventory(sessionId);
        Object session = addSession(fixture.module(), owner, inventory, sessionId);
        reserveStone(session, owner, 4, 3, 125L);
        ItemStack cursor = mock(ItemStack.class);
        when(cursor.getType()).thenReturn(Material.DIAMOND);
        when(owner.getItemOnCursor()).thenReturn(cursor);

        fixture.module().onInventoryClose(
                close(inventory, InventoryCloseEvent.Reason.PLAYER));

        verify(fixture.persistence(), never()).prepare(any());
        assertEquals("CLOSED", phase(session));
        assertNull(saleId(session));
    }

    void completedPrepareForReplacedSessionCancelsOnlyTheOldSale() throws Exception {
        ModuleFixture fixture = moduleFixture();
        Player owner = player(UUID.randomUUID());
        when(owner.isOnline()).thenReturn(true);
        UUID originalSessionId = UUID.randomUUID();
        Inventory originalInventory = inventory(originalSessionId);
        Object originalSession = addSession(
                fixture.module(),
                owner,
                originalInventory,
                originalSessionId);
        PlayerInventory playerInventory = reserveStone(
                originalSession,
                owner,
                5,
                2,
                125L);
        CompletableFuture<SellStorageResult> pending = new CompletableFuture<>();
        when(fixture.persistence().prepare(any())).thenReturn(pending);
        ArgumentCaptor<Runnable> scheduled = ArgumentCaptor.forClass(Runnable.class);
        when(fixture.scheduler().runTask(
                eq(fixture.plugin()),
                scheduled.capture())).thenReturn(mock(BukkitTask.class));

        fixture.module().onInventoryClose(
                close(originalInventory, InventoryCloseEvent.Reason.PLAYER));
        ArgumentCaptor<SellPreparedSale> prepared = ArgumentCaptor.forClass(
                SellPreparedSale.class);
        verify(fixture.persistence()).prepare(prepared.capture());
        UUID replacementSessionId = UUID.randomUUID();
        Object replacement = addSession(
                fixture.module(),
                owner,
                inventory(replacementSessionId),
                replacementSessionId);
        SellPreparedSale sale = prepared.getValue();
        pending.complete(new SellStorageResult(
                sale.saleId(),
                SellStorageStatus.APPLIED,
                Optional.empty(),
                ""));
        scheduled.getValue().run();

        verify(fixture.persistence()).transition(
                eq(sale.saleId()),
                eq(SellSagaState.PREPARED),
                eq(SellSagaState.CANCELLED),
                isNull(),
                eq("SESSION_ENDED_BEFORE_ESCROW"));
        verify(playerInventory, never()).setItem(anyInt(), any(ItemStack.class));
        assertSame(replacement, sessions(fixture.module()).get(owner.getUniqueId()));
    }

    void asyncPrepareCompletionOnlyEnqueuesTheInventoryContinuation() throws Exception {
        ModuleFixture fixture = moduleFixture();
        Player owner = player(UUID.randomUUID());
        UUID sessionId = UUID.randomUUID();
        Inventory inventory = inventory(sessionId);
        Object session = addSession(fixture.module(), owner, inventory, sessionId);
        PlayerInventory playerInventory = reserveStone(session, owner, 7, 2, 250L);
        CompletableFuture<SellStorageResult> pending = new CompletableFuture<>();
        when(fixture.persistence().prepare(any())).thenReturn(pending);
        AtomicReference<Thread> schedulingThread = new AtomicReference<>();
        when(fixture.scheduler().runTask(
                eq(fixture.plugin()),
                any(Runnable.class))).thenAnswer(invocation -> {
                    schedulingThread.set(Thread.currentThread());
                    return mock(BukkitTask.class);
                });
        InventoryCloseEvent close = close(inventory, InventoryCloseEvent.Reason.PLAYER);

        fixture.module().onInventoryClose(close);
        ArgumentCaptor<SellPreparedSale> prepared = ArgumentCaptor.forClass(
                SellPreparedSale.class);
        verify(fixture.persistence()).prepare(prepared.capture());
        AtomicReference<Throwable> workerFailure = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            try {
                SellPreparedSale sale = prepared.getValue();
                pending.complete(new SellStorageResult(
                        sale.saleId(),
                        SellStorageStatus.APPLIED,
                        Optional.empty(),
                        ""));
            } catch (Throwable failure) {
                workerFailure.set(failure);
            }
        }, "sell-storage-completion");
        worker.start();
        worker.join();

        assertNull(workerFailure.get());
        assertSame(worker, schedulingThread.get());
        assertEquals("PREPARING", phase(session));
        verify(fixture.scheduler()).runTask(
                eq(fixture.plugin()),
                any(Runnable.class));
        verify(playerInventory).getItem(7);
        verify(playerInventory, never()).setItem(anyInt(), any(ItemStack.class));
    }

    @Test
    void fullInventoryLeavesReturnPendingWithoutOverwritingOrClaimingRecovery()
            throws Exception {
        ModuleFixture fixture = moduleFixture();
        UUID playerId = UUID.randomUUID();
        Player player = player(playerId);
        PlayerInventory inventory = mock(PlayerInventory.class);
        ItemStack occupied = mock(ItemStack.class);
        when(occupied.getType()).thenReturn(Material.STONE);
        when(inventory.getItem(anyInt())).thenReturn(occupied);
        when(player.getInventory()).thenReturn(inventory);
        when(player.isOnline()).thenReturn(true);
        SellSagaSnapshot returnPending = saga(playerId, SellSagaState.RETURN_PENDING, 12);

        invoke(
                fixture.module(),
                "returnEscrow",
                new Class<?>[] {Player.class, SellSagaSnapshot.class},
                player,
                returnPending);

        verify(inventory, never()).setItem(anyInt(), any(ItemStack.class));
        verify(player, never()).saveData();
        verify(fixture.persistence(), never()).transition(
                any(),
                any(),
                any(),
                any(),
                any());
        verify(player).sendActionBar(any(net.kyori.adventure.text.Component.class));
        assertEquals(SellSagaState.RETURN_PENDING, returnPending.state());
    }

    @Test
    void exactPlayerdataReadbackGatesEscrowBeforeMoneySettlement()
            throws Exception {
        ModuleFixture fixture = moduleFixture();
        UUID playerId = UUID.randomUUID();
        PlayerState state = statefulPlayer(fixture, playerId);
        ItemStack original = stack(Material.STONE, 3, "durable-stone");
        state.slots().put(6, original);
        SellPreparedSale sale = preparedSale(playerId, 6, original);
        Object session = addSession(
                fixture.module(),
                state.player(),
                inventory(UUID.randomUUID()),
                UUID.randomUUID());
        when(fixture.verifier().verify(any(), any())).thenReturn(
                CompletableFuture.completedFuture(
                        new PlayerDataDurabilityVerifier.Result(
                                PlayerDataDurabilityVerifier.Status.VERIFIED,
                                "")));
        when(fixture.persistence().transition(
                any(), any(), any(), any(), any())).thenAnswer(invocation ->
                CompletableFuture.completedFuture(new SellStorageResult(
                        invocation.getArgument(0),
                        SellStorageStatus.APPLIED,
                        Optional.empty(),
                        "")));
        CompletableFuture<SellStorageResult> pendingSettlement =
                new CompletableFuture<>();
        when(fixture.persistence().settleEscrowed(sale.saleId()))
                .thenReturn(pendingSettlement);

        try (MockedConstruction<ItemStack> ignored = mockItemConstruction()) {
            invoke(
                    fixture.module(),
                    "escrowOnMain",
                    new Class<?>[] {nestedClass("Session"), SellPreparedSale.class},
                    session,
                    sale);
        }

        assertNull(state.slots().get(6));
        verify(state.player(), times(2)).saveData();
        ArgumentCaptor<PlayerDataDurabilityVerifier.Marker> markers =
                ArgumentCaptor.forClass(PlayerDataDurabilityVerifier.Marker.class);
        verify(fixture.verifier(), times(2)).verify(
                eq(playerId),
                markers.capture());
        assertEquals(
                List.of("PLACEHOLDERS", "ESCROWED"),
                markers.getAllValues().stream()
                        .map(PlayerDataDurabilityVerifier.Marker::phase)
                        .toList());
        verify(fixture.persistence()).transition(
                eq(sale.saleId()),
                eq(SellSagaState.PREPARED),
                eq(SellSagaState.ESCROWED),
                any(),
                eq(""));
        verify(fixture.persistence()).settleEscrowed(sale.saleId());
        verify(state.player(), never()).kick(any(net.kyori.adventure.text.Component.class));
    }

    @Test
    void swallowedPlayerdataSaveFailureCannotAdvanceOrCredit()
            throws Exception {
        ModuleFixture fixture = moduleFixture();
        UUID playerId = UUID.randomUUID();
        PlayerState state = statefulPlayer(fixture, playerId);
        ItemStack original = stack(Material.STONE, 2, "stale-stone");
        state.slots().put(4, original);
        SellPreparedSale sale = preparedSale(playerId, 4, original);
        Object session = addSession(
                fixture.module(),
                state.player(),
                inventory(UUID.randomUUID()),
                UUID.randomUUID());
        when(fixture.verifier().verify(any(), any())).thenReturn(
                CompletableFuture.completedFuture(
                        new PlayerDataDurabilityVerifier.Result(
                                PlayerDataDurabilityVerifier.Status.NOT_DURABLE,
                                "PLAYERDATA_MARKER_NOT_DURABLE")));

        try (MockedConstruction<ItemStack> ignored = mockItemConstruction()) {
            invoke(
                    fixture.module(),
                    "escrowOnMain",
                    new Class<?>[] {nestedClass("Session"), SellPreparedSale.class},
                    session,
                    sale);
        }

        assertEquals(Material.BARRIER, state.slots().get(4).getType());
        verify(state.player()).saveData();
        verify(fixture.persistence(), never()).transition(
                eq(sale.saleId()),
                eq(SellSagaState.PREPARED),
                eq(SellSagaState.ESCROWED),
                any(),
                any());
        verify(fixture.persistence(), never()).settleEscrowed(any());
        verify(state.player()).kick(any(net.kyori.adventure.text.Component.class));
    }

    @Test
    void mixedReturnPlaceholderStateFailsClosedWithoutRestoring()
            throws Exception {
        ModuleFixture fixture = moduleFixture();
        UUID playerId = UUID.randomUUID();
        PlayerState state = statefulPlayer(fixture, playerId);
        SellSagaSnapshot saga = saga(
                playerId,
                SellSagaState.RETURN_PENDING,
                8);
        state.slots().put(8, stack(Material.DIAMOND, 1, "foreign"));
        invoke(
                fixture.module(),
                "setRecoveryMarker",
                new Class<?>[] {Player.class, SellSagaSnapshot.class, String.class},
                state.player(),
                saga,
                "PLACEHOLDERS");
        when(fixture.persistence().transition(
                any(), any(), any(), any(), any())).thenAnswer(invocation ->
                CompletableFuture.completedFuture(new SellStorageResult(
                        invocation.getArgument(0),
                        SellStorageStatus.APPLIED,
                        Optional.of(saga),
                        "")));

        invoke(
                fixture.module(),
                "recoverReturnPending",
                new Class<?>[] {Player.class, SellSagaSnapshot.class, String.class},
                state.player(),
                saga,
                "PLACEHOLDERS");

        assertEquals(Material.DIAMOND, state.slots().get(8).getType());
        assertEquals(1, state.slots().size());
        verify(state.player(), never()).saveData();
        verify(fixture.persistence()).transition(
                eq(saga.saleId()),
                eq(SellSagaState.RETURN_PENDING),
                eq(SellSagaState.MANUAL_HOLD),
                any(),
                eq("AMBIGUOUS_RETURN_RECOVERY"));
        verify(fixture.verifier(), never()).verify(any(), any());
        verify(state.player()).kick(any(net.kyori.adventure.text.Component.class));
    }

    @Test
    void cancelledSagaWithMissingOriginalsNeverClearsItsRecoveryMarker()
            throws Exception {
        ModuleFixture fixture = moduleFixture();
        PlayerState state = statefulPlayer(fixture, UUID.randomUUID());
        SellSagaSnapshot saga = saga(
                state.player().getUniqueId(),
                SellSagaState.CANCELLED,
                6);
        invoke(
                fixture.module(),
                "setRecoveryMarker",
                new Class<?>[] {Player.class, SellSagaSnapshot.class, String.class},
                state.player(),
                saga,
                "PLACEHOLDERS");

        invoke(
                fixture.module(),
                "recover",
                new Class<?>[] {Player.class, SellSagaSnapshot.class},
                state.player(),
                saga);

        assertEquals(saga.saleId(), recoverySaleId(fixture.module(), state.player()));
        verify(state.player(), never()).saveData();
        verify(state.player()).kick(any(net.kyori.adventure.text.Component.class));
        assertTrue(playerDataBarriers(fixture.module()).contains(
                state.player().getUniqueId()));
    }

    @Test
    void keyshopEligibilityIsRecheckedAfterDurablePrepareCompletes()
            throws Exception {
        ModuleFixture fixture = moduleFixture();
        UUID playerId = UUID.randomUUID();
        PlayerState state = statefulPlayer(fixture, playerId);
        ItemStack original = stack(Material.STONE, 1, "revoked-keyshop");
        state.slots().put(5, original);
        SellPreparedSale sale = preparedSale(playerId, 5, original);
        Object session = addSession(
                fixture.module(),
                state.player(),
                inventory(UUID.randomUUID()),
                UUID.randomUUID());
        setSessionPhase(session, "PREPARING");
        setField(session, "saleId", sale.saleId());
        SellEligibilityPolicy eligibility = mock(SellEligibilityPolicy.class);
        when(eligibility.evaluate(any(), any())).thenReturn(
                SellEligibilityPolicy.Result.rejected("CUSTOM_NAME"));
        setField(fixture.module(), "eligibility", eligibility);

        invoke(
                fixture.module(),
                "handlePrepared",
                new Class<?>[] {
                        nestedClass("Session"),
                        SellPreparedSale.class,
                        SellStorageResult.class,
                        Throwable.class
                },
                session,
                sale,
                new SellStorageResult(
                        sale.saleId(),
                        SellStorageStatus.APPLIED,
                        Optional.empty(),
                        ""),
                null);

        assertSame(original, state.slots().get(5));
        verify(fixture.persistence()).transition(
                eq(sale.saleId()),
                eq(SellSagaState.PREPARED),
                eq(SellSagaState.CANCELLED),
                any(),
                eq("SOURCE_CHANGED"));
        verify(state.player(), never()).saveData();
        verify(fixture.verifier(), never()).verify(any(), any());
    }

    @Test
    void openReservationCannotRetainMoreThanAggregateEscrowBound()
            throws Exception {
        ModuleFixture fixture = moduleFixture();
        UUID playerId = UUID.randomUUID();
        PlayerState state = statefulPlayer(fixture, playerId);
        Object session = addSession(
                fixture.module(),
                state.player(),
                inventory(UUID.randomUUID()),
                UUID.randomUUID());
        SellEligibilityPolicy eligibility = mock(SellEligibilityPolicy.class);
        when(eligibility.evaluate(any(), any())).thenReturn(
                SellEligibilityPolicy.Result.allowed());
        setField(fixture.module(), "eligibility", eligibility);
        byte[] maximumItem = new byte[SellPreparedItem.MAXIMUM_SERIALIZED_BYTES];
        for (int slot = 0; slot < 5; slot++) {
            ItemStack item = mock(ItemStack.class);
            when(item.getType()).thenReturn(Material.STONE);
            when(item.getAmount()).thenReturn(1);
            when(item.clone()).thenReturn(item);
            when(item.serializeAsBytes()).thenReturn(maximumItem);
            supportEditableMeta(item);
            state.slots().put(slot, item);
        }

        try (MockedConstruction<ItemStack> ignored = mockItemConstruction()) {
            for (int slot = 0; slot < 5; slot++) {
                invoke(
                        fixture.module(),
                        "pickUpSourceReservation",
                        new Class<?>[] {nestedClass("Session"), int.class},
                        session,
                        slot);
                invoke(
                        fixture.module(),
                        "placeCursorReservation",
                        new Class<?>[] {nestedClass("Session"), int.class},
                        session,
                        slot);
            }
        }

        assertEquals(4, reservationCount(session));
        verify(state.player()).sendActionBar(
                any(net.kyori.adventure.text.Component.class));
    }

    void clientReservationHidesOnlyAViewAndIsClearedWhenTheMenuCloses()
            throws Exception {
        ModuleFixture fixture = moduleFixture();
        UUID playerId = UUID.randomUUID();
        PlayerState state = statefulPlayer(fixture, playerId);
        UUID sessionId = UUID.randomUUID();
        Inventory inventory = inventory(sessionId);
        Object session = addSession(
                fixture.module(),
                state.player(),
                inventory,
                sessionId);
        SellEligibilityPolicy eligibility = mock(SellEligibilityPolicy.class);
        when(eligibility.evaluate(any(), any())).thenReturn(
                SellEligibilityPolicy.Result.allowed());
        setField(fixture.module(), "eligibility", eligibility);
        ItemStack stack = mock(ItemStack.class);
        byte[] bytes = "reserved-stone".getBytes(StandardCharsets.UTF_8);
        when(stack.getType()).thenReturn(Material.STONE);
        when(stack.getAmount()).thenReturn(4);
        when(stack.clone()).thenReturn(stack);
        when(stack.serializeAsBytes()).thenReturn(bytes);
        supportEditableMeta(stack);
        state.slots().put(12, stack);

        try (MockedConstruction<ItemStack> ignored = mockItemConstruction()) {
            invoke(
                    fixture.module(),
                    "pickUpSourceReservation",
                    new Class<?>[] {nestedClass("Session"), int.class},
                    session,
                    12);
        }

        SellClientReservationView clientView = fixture.module()
                .clientReservationView(playerId)
                .orElseThrow();
        assertEquals(java.util.Set.of(12), clientView.reservedPlayerSlots());
        verify(state.player().getInventory(), never()).setItem(
                eq(12),
                any(ItemStack.class));

        InventoryCloseEvent close = mock(InventoryCloseEvent.class);
        when(close.getInventory()).thenReturn(inventory);
        fixture.module().onInventoryClose(close);

        assertTrue(fixture.module().clientReservationView(playerId).isEmpty());
    }

    @Test
    void playerdataBarrierCancelsEntityTransferAndItemMutationRoutes()
            throws Exception {
        ModuleFixture fixture = moduleFixture();
        PlayerState state = statefulPlayer(fixture, UUID.randomUUID());
        playerDataBarriers(fixture.module()).add(
                state.player().getUniqueId());
        org.bukkit.event.player.PlayerInteractEntityEvent interact =
                mock(org.bukkit.event.player.PlayerInteractEntityEvent.class);
        when(interact.getPlayer()).thenReturn(state.player());
        org.bukkit.event.player.PlayerArmorStandManipulateEvent armor =
                mock(org.bukkit.event.player.PlayerArmorStandManipulateEvent.class);
        when(armor.getPlayer()).thenReturn(state.player());
        org.bukkit.event.player.PlayerItemDamageEvent damage =
                mock(org.bukkit.event.player.PlayerItemDamageEvent.class);
        when(damage.getPlayer()).thenReturn(state.player());

        fixture.module().onBarrierInteractEntity(interact);
        fixture.module().onBarrierArmorStand(armor);
        fixture.module().onBarrierItemDamage(damage);

        verify(interact).setCancelled(true);
        verify(armor).setCancelled(true);
        verify(damage).setCancelled(true);
    }

    @Test
    void overlappingVerifierRequestRetriesInsteadOfFreezingNewRecovery()
            throws Exception {
        ModuleFixture fixture = moduleFixture();
        PlayerState state = statefulPlayer(fixture, UUID.randomUUID());
        UUID saleId = UUID.randomUUID();
        byte[] manifest = new byte[32];
        CompletableFuture<PlayerDataDurabilityVerifier.Result> first =
                new CompletableFuture<>();
        when(fixture.verifier().verify(any(), any())).thenReturn(
                first,
                CompletableFuture.completedFuture(
                        new PlayerDataDurabilityVerifier.Result(
                                PlayerDataDurabilityVerifier.Status.VERIFIED,
                                "")));
        ArgumentCaptor<Runnable> retry = ArgumentCaptor.forClass(Runnable.class);
        when(fixture.scheduler().runTaskLater(
                eq(fixture.plugin()),
                retry.capture(),
                eq(2L))).thenReturn(mock(BukkitTask.class));
        AtomicInteger firstContinuation = new AtomicInteger();
        AtomicInteger secondContinuation = new AtomicInteger();
        invoke(
                fixture.module(),
                "setRecoveryMarker",
                new Class<?>[] {
                        Player.class,
                        UUID.class,
                        byte[].class,
                        String.class
                },
                state.player(),
                saleId,
                manifest,
                "ESCROWED");

        invoke(
                fixture.module(),
                "verifyPlayerData",
                new Class<?>[] {
                        Player.class,
                        UUID.class,
                        byte[].class,
                        String.class,
                        java.util.function.Consumer.class
                },
                state.player(),
                saleId,
                manifest,
                "ESCROWED",
                (java.util.function.Consumer<PlayerDataDurabilityVerifier.Result>)
                        ignored -> firstContinuation.incrementAndGet());
        invoke(
                fixture.module(),
                "verifyPlayerData",
                new Class<?>[] {
                        Player.class,
                        UUID.class,
                        byte[].class,
                        String.class,
                        java.util.function.Consumer.class
                },
                state.player(),
                saleId,
                manifest,
                "ESCROWED",
                (java.util.function.Consumer<PlayerDataDurabilityVerifier.Result>)
                        ignored -> secondContinuation.incrementAndGet());
        first.complete(new PlayerDataDurabilityVerifier.Result(
                PlayerDataDurabilityVerifier.Status.VERIFIED,
                ""));
        retry.getValue().run();

        assertEquals(1, firstContinuation.get());
        assertEquals(1, secondContinuation.get());
        verify(fixture.verifier(), times(2)).verify(
                eq(state.player().getUniqueId()),
                any());
    }

    @Test
    void obsoleteVerifierRetryReentersRecoveryInsteadOfCheckingAStalePhase()
            throws Exception {
        ModuleFixture fixture = moduleFixture();
        PlayerState state = statefulPlayer(fixture, UUID.randomUUID());
        UUID saleId = UUID.randomUUID();
        byte[] manifest = new byte[32];
        CompletableFuture<PlayerDataDurabilityVerifier.Result> first =
                new CompletableFuture<>();
        when(fixture.verifier().verify(any(), any())).thenReturn(first);
        ArgumentCaptor<Runnable> retry = ArgumentCaptor.forClass(Runnable.class);
        when(fixture.scheduler().runTaskLater(
                eq(fixture.plugin()),
                retry.capture(),
                eq(2L))).thenReturn(mock(BukkitTask.class));
        AtomicInteger staleContinuation = new AtomicInteger();
        invoke(
                fixture.module(),
                "setRecoveryMarker",
                new Class<?>[] {
                        Player.class,
                        UUID.class,
                        byte[].class,
                        String.class
                },
                state.player(),
                saleId,
                manifest,
                "ESCROWED");

        invoke(
                fixture.module(),
                "verifyPlayerData",
                new Class<?>[] {
                        Player.class,
                        UUID.class,
                        byte[].class,
                        String.class,
                        java.util.function.Consumer.class
                },
                state.player(),
                saleId,
                manifest,
                "ESCROWED",
                (java.util.function.Consumer<PlayerDataDurabilityVerifier.Result>)
                        ignored -> { });
        invoke(
                fixture.module(),
                "verifyPlayerData",
                new Class<?>[] {
                        Player.class,
                        UUID.class,
                        byte[].class,
                        String.class,
                        java.util.function.Consumer.class
                },
                state.player(),
                saleId,
                manifest,
                "ESCROWED",
                (java.util.function.Consumer<PlayerDataDurabilityVerifier.Result>)
                        ignored -> staleContinuation.incrementAndGet());
        first.complete(new PlayerDataDurabilityVerifier.Result(
                PlayerDataDurabilityVerifier.Status.VERIFIED,
                ""));
        invoke(
                fixture.module(),
                "setRecoveryMarker",
                new Class<?>[] {
                        Player.class,
                        UUID.class,
                        byte[].class,
                        String.class
                },
                state.player(),
                saleId,
                manifest,
                "RETURNED");
        setField(fixture.module(), "accepting", false);

        retry.getValue().run();

        assertEquals(0, staleContinuation.get());
        verify(fixture.verifier(), times(1)).verify(
                eq(state.player().getUniqueId()),
                any());
        verify(state.player(), never()).kick(any(net.kyori.adventure.text.Component.class));
    }

    private static ModuleFixture moduleFixture() throws Exception {
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        ShotzokMoneyModule money = mock(ShotzokMoneyModule.class);
        SellPersistenceService persistence = mock(SellPersistenceService.class);
        Server server = mock(Server.class);
        BukkitScheduler scheduler = mock(BukkitScheduler.class);
        MoneyConfig moneyConfig = mock(MoneyConfig.class);
        PlayerDataDurabilityVerifier verifier =
                mock(PlayerDataDurabilityVerifier.class);
        when(plugin.getName()).thenReturn("ShotzokCore");
        when(plugin.namespace()).thenReturn("shotzokcore");
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(plugin.getServer()).thenReturn(server);
        when(plugin.isEnabled()).thenReturn(true);
        when(server.isPrimaryThread()).thenReturn(true);
        when(server.getScheduler()).thenReturn(scheduler);
        when(scheduler.runTask(eq(plugin), any(Runnable.class))).thenAnswer(invocation -> {
            invocation.<Runnable>getArgument(1).run();
            return mock(BukkitTask.class);
        });
        when(money.sellPersistence()).thenReturn(Optional.of(persistence));
        when(persistence.nativeSessionForSale(any())).thenReturn(
                CompletableFuture.completedFuture(Optional.empty()));
        when(money.config()).thenReturn(Optional.of(moneyConfig));
        when(moneyConfig.maximumTransaction()).thenReturn(
                MoneyAmount.ofCents(1_000_000L));
        ShotzokSellModule module = new ShotzokSellModule(plugin, money, null);
        setField(module, "config", config());
        setField(module, "eligibility", new SellEligibilityPolicy(null));
        setField(module, "accepting", true);
        setField(module, "playerDataVerifier", verifier);
        return new ModuleFixture(module, plugin, persistence, scheduler, verifier);
    }

    private static SellConfig config() {
        EnumMap<Material, MoneyAmount> prices = new EnumMap<>(Material.class);
        prices.put(Material.STONE, MoneyAmount.ofCents(125L));
        return new SellConfig(
                true,
                "<green>Sell",
                "$",
                actionBar("<red>Players only"),
                actionBar("<red>No permission"),
                actionBar("<red>Unavailable"),
                actionBar("<red>Invalid item"),
                actionBar("<red>Nothing selected"),
                actionBar("<gray>Preparing"),
                actionBar("<green>Sold %total%"),
                actionBar("<yellow>Your items remain secured"),
                sound(),
                sound(),
                sound(),
                sound(),
                new SellHistoryConfig(
                        "History %page%",
                        "&cUsage: /sell [history]",
                        "Sale %sequence%",
                        List.of("%total%", "%items%"),
                        Material.CHEST,
                        48, historyButton(Material.ARROW),
                        49, historyButton(Material.SUNFLOWER),
                        50, historyButton(Material.ARROW),
                        53, historyButton(Material.BARRIER),
                        22, historyButton(Material.PAPER),
                        new SellHistorySounds(
                                sound(), sound(), sound(),
                                sound(), sound(), sound())),
                new SellWorthProjectionConfig(
                        true, "&a" + SellWorthProjectionConfig.WORTH_PLACEHOLDER),
                new SellPriceSnapshot(prices, CATALOGUE));
    }

    private static SellHistoryButton historyButton(Material material) {
        return new SellHistoryButton(material, "Button", List.of());
    }

    private static ConfiguredSound sound() {
        return new ConfiguredSound(true, mock(org.bukkit.Sound.class), 1.0F, 1.0F);
    }

    private static SellMessage actionBar(String text) {
        return new SellMessage(text, SellMessageDelivery.ACTION_BAR);
    }

    private static Player player(UUID playerId) {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(playerId);
        return player;
    }

    private static Inventory inventory(UUID sessionId) {
        Inventory inventory = mock(Inventory.class);
        SellInventoryHolder holder = new SellInventoryHolder(sessionId);
        holder.attach(inventory);
        when(inventory.getHolder(false)).thenReturn(holder);
        return inventory;
    }

    private static InventoryClickEvent click(
            Player player,
            Inventory topInventory,
            int rawSlot
    ) {
        return click(
                player,
                topInventory,
                rawSlot,
                rawSlot >= 0 && rawSlot < 45 ? topInventory : null,
                rawSlot,
                ClickType.LEFT);
    }

    private static InventoryClickEvent click(
            Player player,
            Inventory topInventory,
            int rawSlot,
            Inventory clickedInventory,
            int slot,
            ClickType click
    ) {
        InventoryClickEvent event = mock(InventoryClickEvent.class);
        InventoryView view = mock(InventoryView.class);
        when(event.getWhoClicked()).thenReturn(player);
        when(event.getView()).thenReturn(view);
        when(view.getTopInventory()).thenReturn(topInventory);
        when(event.getRawSlot()).thenReturn(rawSlot);
        when(event.getClickedInventory()).thenReturn(clickedInventory);
        when(event.getSlot()).thenReturn(slot);
        when(event.getClick()).thenReturn(click);
        return event;
    }

    private static InventoryCloseEvent close(
            Inventory inventory,
            InventoryCloseEvent.Reason reason
    ) {
        InventoryCloseEvent event = mock(InventoryCloseEvent.class);
        when(event.getInventory()).thenReturn(inventory);
        when(event.getReason()).thenReturn(reason);
        return event;
    }

    private static Object addSession(
            ShotzokSellModule module,
            Player player,
            Inventory inventory,
            UUID sessionId
    ) throws Exception {
        Class<?> sessionClass = nestedClass("Session");
        Constructor<?> constructor = sessionClass.getDeclaredConstructor(
                UUID.class,
                Player.class,
                Inventory.class,
                SellPriceSnapshot.class);
        constructor.setAccessible(true);
        Object session = constructor.newInstance(
                sessionId,
                player,
                inventory,
                config().prices());
        sessions(module).put(player.getUniqueId(), session);
        return session;
    }

    private static PlayerInventory reserveStone(
            Object session,
            Player owner,
            int sourceSlot,
            int quantity,
            long unitCents
    ) throws Exception {
        byte[] bytes = ("stone-" + sourceSlot + "-" + quantity)
                .getBytes(StandardCharsets.UTF_8);
        ItemStack stack = mock(ItemStack.class);
        when(stack.clone()).thenReturn(stack);
        when(stack.getType()).thenReturn(Material.STONE);
        when(stack.getAmount()).thenReturn(quantity);
        when(stack.serializeAsBytes()).thenReturn(bytes.clone());
        PlayerInventory playerInventory = mock(PlayerInventory.class);
        when(playerInventory.getItem(sourceSlot)).thenReturn(stack);
        when(owner.getInventory()).thenReturn(playerInventory);

        Class<?> reservationClass = nestedClass("Reservation");
        Constructor<?> constructor = reservationClass.getDeclaredConstructor(
                int.class,
                int.class,
                ItemStack.class,
                byte[].class,
                MoneyAmount.class,
                MoneyAmount.class);
        constructor.setAccessible(true);
        Object reservation = constructor.newInstance(
                sourceSlot,
                0,
                stack,
                bytes,
                MoneyAmount.ofCents(unitCents),
                MoneyAmount.ofCents(Math.multiplyExact(unitCents, quantity)));
        Field reservations = session.getClass().getDeclaredField(
                "reservationsBySource");
        reservations.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<Integer, Object> bySource = (Map<Integer, Object>) reservations.get(session);
        bySource.put(sourceSlot, reservation);
        return playerInventory;
    }

    private static SellSagaSnapshot saga(
            UUID playerId,
            SellSagaState state,
            int sourceSlot
    ) {
        byte[] bytes = ("escrow-" + sourceSlot).getBytes(StandardCharsets.UTF_8);
        SellPreparedItem item = new SellPreparedItem(
                0,
                0,
                sourceSlot,
                Material.STONE,
                1,
                bytes,
                SellPayloadCodec.sha256(bytes),
                MoneyAmount.ofCents(125L),
                MoneyAmount.ofCents(125L));
        List<SellPreparedItem> items = List.of(item);
        return new SellSagaSnapshot(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                playerId,
                state,
                2,
                CATALOGUE,
                SellPayloadCodec.sha256("request".getBytes(StandardCharsets.UTF_8)),
                SellPayloadCodec.itemManifest(items),
                MoneyAmount.ofCents(125L),
                items,
                Instant.EPOCH,
                "MONEY_REJECTED");
    }

    private static SellPreparedSale preparedSale(
            UUID playerId,
            int sourceSlot,
            ItemStack stack
    ) {
        byte[] bytes = stack.serializeAsBytes();
        MoneyAmount unit = MoneyAmount.ofCents(125L);
        SellPreparedItem item = new SellPreparedItem(
                0,
                0,
                sourceSlot,
                stack.getType(),
                stack.getAmount(),
                bytes,
                SellPayloadCodec.sha256(bytes),
                unit,
                MoneyAmount.ofCents(Math.multiplyExact(
                        unit.cents(),
                        stack.getAmount())));
        return new SellPreparedSale(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                playerId,
                CATALOGUE,
                List.of(item));
    }

    private static PlayerState statefulPlayer(
            ModuleFixture fixture,
            UUID playerId
    ) {
        Player player = player(playerId);
        when(player.isOnline()).thenReturn(true);
        when(fixture.plugin().getServer().getPlayer(playerId)).thenReturn(player);
        Map<Integer, ItemStack> slots = new java.util.HashMap<>();
        PlayerInventory inventory = mock(PlayerInventory.class);
        when(inventory.getItem(anyInt())).thenAnswer(invocation ->
                slots.get(invocation.getArgument(0, Integer.class)));
        doAnswer(invocation -> {
            int slot = invocation.getArgument(0, Integer.class);
            ItemStack stack = invocation.getArgument(1, ItemStack.class);
            if (stack == null || stack.getType().isAir()) {
                slots.remove(slot);
            } else {
                slots.put(slot, stack);
            }
            return null;
        }).when(inventory).setItem(
                anyInt(),
                org.mockito.ArgumentMatchers.nullable(ItemStack.class));
        when(player.getInventory()).thenReturn(inventory);

        Map<NamespacedKey, Object> values = new java.util.HashMap<>();
        PersistentDataContainer data = dataContainer(values);
        when(player.getPersistentDataContainer()).thenReturn(data);
        AtomicReference<ItemStack> cursor = new AtomicReference<>();
        when(player.getItemOnCursor()).thenAnswer(ignored -> cursor.get());
        doAnswer(invocation -> {
            cursor.set(invocation.getArgument(0, ItemStack.class));
            return null;
        }).when(player).setItemOnCursor(
                org.mockito.ArgumentMatchers.nullable(ItemStack.class));
        return new PlayerState(player, slots, values, cursor);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void supportEditableMeta(ItemStack stack) {
        Map<NamespacedKey, Object> values = new java.util.HashMap<>();
        PersistentDataContainer data = dataContainer(values);
        ItemMeta meta = mock(ItemMeta.class);
        when(meta.getPersistentDataContainer()).thenReturn(data);
        doAnswer(invocation -> {
            java.util.function.Consumer<ItemMeta> editor = invocation.getArgument(0);
            editor.accept(meta);
            return true;
        }).when(stack).editMeta(any(java.util.function.Consumer.class));
        when(stack.getPersistentDataContainer()).thenReturn(data);
    }

    private static ItemStack sellStack(
            Material material,
            int amount,
            String serialized
    ) {
        ItemStack stack = mock(ItemStack.class);
        when(stack.getType()).thenReturn(material);
        when(stack.getAmount()).thenReturn(amount);
        when(stack.clone()).thenReturn(stack);
        when(stack.serializeAsBytes()).thenReturn(
                serialized.getBytes(StandardCharsets.UTF_8));
        supportEditableMeta(stack);
        return stack;
    }

    private static ItemStack stack(
            Material material,
            int amount,
            String serialization
    ) {
        ItemStack stack = mock(ItemStack.class);
        when(stack.getType()).thenReturn(material);
        when(stack.getAmount()).thenReturn(amount);
        when(stack.serializeAsBytes()).thenReturn(
                serialization.getBytes(StandardCharsets.UTF_8));
        return stack;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static MockedConstruction<ItemStack> mockItemConstruction() {
        return org.mockito.Mockito.mockConstruction(
                ItemStack.class,
                (stack, context) -> {
                    Material material = (Material) context.arguments().getFirst();
                    when(stack.getType()).thenReturn(material);
                    when(stack.getAmount()).thenReturn(1);
                    Map<NamespacedKey, Object> values = new java.util.HashMap<>();
                    PersistentDataContainer data = dataContainer(values);
                    ItemMeta meta = mock(ItemMeta.class);
                    when(meta.getPersistentDataContainer()).thenReturn(data);
                    doAnswer(invocation -> {
                        java.util.function.Consumer<ItemMeta> editor =
                                invocation.getArgument(0);
                        editor.accept(meta);
                        return true;
                    }).when(stack).editMeta(any(java.util.function.Consumer.class));
                    when(stack.getPersistentDataContainer()).thenReturn(data);
                });
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static PersistentDataContainer dataContainer(
            Map<NamespacedKey, Object> values
    ) {
        PersistentDataContainer data = mock(PersistentDataContainer.class);
        doAnswer(invocation -> {
            NamespacedKey key = invocation.getArgument(0, NamespacedKey.class);
            Object value = invocation.getArgument(2);
            values.put(
                    key,
                    value instanceof byte[] bytes ? bytes.clone() : value);
            return null;
        }).when(data).set(
                any(NamespacedKey.class),
                any(PersistentDataType.class),
                any());
        when(data.get(
                any(NamespacedKey.class),
                any(PersistentDataType.class))).thenAnswer(invocation -> {
                    Object value = values.get(
                            invocation.getArgument(0, NamespacedKey.class));
                    return value instanceof byte[] bytes ? bytes.clone() : value;
                });
        doAnswer(invocation -> {
            values.remove(invocation.getArgument(0, NamespacedKey.class));
            return null;
        }).when(data).remove(any(NamespacedKey.class));
        when(data.has(any(NamespacedKey.class))).thenAnswer(invocation ->
                values.containsKey(invocation.getArgument(0, NamespacedKey.class)));
        return data;
    }

    private static String phase(Object session) throws Exception {
        Field field = session.getClass().getDeclaredField("phase");
        field.setAccessible(true);
        return field.get(session).toString();
    }

    @SuppressWarnings("unchecked")
    private static UUID recoverySaleId(
            ShotzokSellModule module,
            Player player
    ) throws Exception {
        Optional<UUID> result = (Optional<UUID>) invoke(
                module,
                "recoverySaleId",
                new Class<?>[] {Player.class},
                player);
        return result.orElseThrow();
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void setSessionPhase(Object session, String name)
            throws Exception {
        Field field = session.getClass().getDeclaredField("phase");
        field.setAccessible(true);
        field.set(session, Enum.valueOf((Class<? extends Enum>) field.getType(), name));
    }

    private static Object saleId(Object session) throws Exception {
        Field field = session.getClass().getDeclaredField("saleId");
        field.setAccessible(true);
        return field.get(session);
    }

    private static int reservationCount(Object session) throws Exception {
        Field field = session.getClass().getDeclaredField("reservationsBySource");
        field.setAccessible(true);
        return ((Map<?, ?>) field.get(session)).size();
    }

    private static int reservationDisplaySlot(Object session, int sourceSlot)
            throws Exception {
        Field field = session.getClass().getDeclaredField("reservationsBySource");
        field.setAccessible(true);
        Object reservation = ((Map<?, ?>) field.get(session)).get(sourceSlot);
        Method display = reservation.getClass().getDeclaredMethod("displaySlot");
        display.setAccessible(true);
        return (int) display.invoke(reservation);
    }

    @SuppressWarnings("unchecked")
    private static java.util.Set<UUID> playerDataBarriers(
            ShotzokSellModule module
    ) throws Exception {
        Field field = ShotzokSellModule.class.getDeclaredField(
                "playerDataBarriers");
        field.setAccessible(true);
        return (java.util.Set<UUID>) field.get(module);
    }

    @SuppressWarnings("unchecked")
    private static Map<UUID, Object> sessions(ShotzokSellModule module)
            throws Exception {
        Field field = ShotzokSellModule.class.getDeclaredField("sessions");
        field.setAccessible(true);
        return (Map<UUID, Object>) field.get(module);
    }

    private static Class<?> nestedClass(String simpleName) {
        for (Class<?> candidate : ShotzokSellModule.class.getDeclaredClasses()) {
            if (candidate.getSimpleName().equals(simpleName)) {
                return candidate;
            }
        }
        throw new IllegalArgumentException("Missing nested class: " + simpleName);
    }

    private static ItemStack surplusStack(int amount) {
        ItemStack stack = mock(ItemStack.class);
        when(stack.getType()).thenReturn(Material.STONE);
        when(stack.getAmount()).thenReturn(amount);
        when(stack.clone()).thenReturn(stack);
        return stack;
    }

    private static ItemStack nativeStoneStack(String serialization) {
        ItemStack stack = sellStack(Material.STONE, 64, serialization);
        when(stack.getMaxStackSize()).thenReturn(64);
        when(stack.isSimilar(any(ItemStack.class))).thenReturn(false);
        return stack;
    }

    /**
     * Stateful 36-slot addItem: fills the first free slot, otherwise returns
     * the whole stack as leftover (the fixture stacks never merge).
     */
    private static void statefulAddItem(PlayerState state) {
        when(state.player().getInventory().addItem(any(ItemStack.class)))
                .thenAnswer(invocation -> {
                    ItemStack item = invocation.getArgument(0, ItemStack.class);
                    java.util.HashMap<Integer, ItemStack> leftover = new java.util.HashMap<>();
                    for (int slot = 0; slot < SellInventorySnapshot.SLOT_COUNT; slot++) {
                        if (!state.slots().containsKey(slot)) {
                            state.slots().put(slot, item);
                            return leftover;
                        }
                    }
                    leftover.put(0, item);
                    return leftover;
                });
    }

    private static InventoryCloseEvent playerClose(Inventory inventory, Player player) {
        InventoryCloseEvent event = close(inventory, InventoryCloseEvent.Reason.PLAYER);
        when(event.getPlayer()).thenReturn(player);
        return event;
    }

    @Test
    void escapeWithACursorThatNoLongerFitsDropsItInsteadOfDestroyingIt()
            throws Exception {
        ModuleFixture fixture = moduleFixture();
        PlayerState state = statefulPlayer(fixture, UUID.randomUUID());
        org.bukkit.World world = mock(org.bukkit.World.class);
        org.bukkit.Location location = mock(org.bukkit.Location.class);
        when(state.player().getWorld()).thenReturn(world);
        when(state.player().getLocation()).thenReturn(location);
        for (int slot = 0; slot < SellInventorySnapshot.SLOT_COUNT; slot++) {
            state.slots().put(slot, nativeStoneStack("inventory-" + slot));
        }
        ItemStack selected = nativeStoneStack("selected");
        ItemStack held = nativeStoneStack("held-on-cursor");
        Inventory top = inventory(UUID.randomUUID());
        when(top.getStorageContents()).thenReturn(new ItemStack[] {selected});
        Object session = addSession(fixture.module(), state.player(), top,
                ((SellInventoryHolder) top.getHolder(false)).sessionId());
        state.cursor().set(held);
        statefulAddItem(state);
        when(fixture.persistence().transitionNativeSession(any(), any(), any(), any()))
                .thenReturn(CompletableFuture.completedFuture(new NativeSellSessionResult(
                        SellStorageStatus.APPLIED, Optional.empty(), "")));

        List<Runnable> nextTick = new ArrayList<>();
        when(fixture.scheduler().runTask(eq(fixture.plugin()), any(Runnable.class)))
                .thenAnswer(invocation -> {
                    nextTick.add(invocation.getArgument(1));
                    return mock(BukkitTask.class);
                });

        fixture.module().onInventoryClose(playerClose(top, state.player()));

        // Paper returns the cursor only after this event, through a drop that
        // the session barrier cancels and a fallback that discards what does
        // not fit. It must find no cursor to return.
        assertNull(state.cursor().get());
        assertEquals("CLOSING", phase(session));
        for (int task = 0; task < nextTick.size(); task++) {
            nextTick.get(task).run(); // May schedule further ticks.
        }

        verify(fixture.persistence(), never()).prepareNative(any(), any(), any(), any());
        verify(fixture.persistence()).transitionNativeSession(any(),
                eq(NativeSellSessionState.OPEN), eq(NativeSellSessionState.RESTORED),
                eq("CURSOR_RETURN_NO_SPACE"));
        assertEquals("CLOSED", phase(session));
        ArgumentCaptor<ItemStack> dropped = ArgumentCaptor.forClass(ItemStack.class);
        verify(world, org.mockito.Mockito.atLeastOnce())
                .dropItemNaturally(eq(location), dropped.capture());
        List<ItemStack> everywhere = new ArrayList<>(state.slots().values());
        everywhere.addAll(dropped.getAllValues());
        assertTrue(everywhere.contains(held), "the cursor stack must survive");
        assertTrue(everywhere.contains(selected), "the Sell chest stack must survive");
        assertEquals((SellInventorySnapshot.SLOT_COUNT + 2) * 64,
                everywhere.stream().mapToInt(ItemStack::getAmount).sum());
    }

    @Test
    void escapeWithACursorThatFitsReturnsItToStorageAndStillSells() throws Exception {
        ModuleFixture fixture = moduleFixture();
        PlayerState state = statefulPlayer(fixture, UUID.randomUUID());
        ItemStack selected = nativeStoneStack("selected");
        ItemStack held = nativeStoneStack("held-on-cursor");
        Inventory top = inventory(UUID.randomUUID());
        when(top.getStorageContents()).thenReturn(new ItemStack[] {selected});
        addSession(fixture.module(), state.player(), top,
                ((SellInventoryHolder) top.getHolder(false)).sessionId());
        state.cursor().set(held);
        statefulAddItem(state);
        when(fixture.persistence().prepareNative(any(), any(), any(), any()))
                .thenReturn(new CompletableFuture<>());

        fixture.module().onInventoryClose(playerClose(top, state.player()));

        assertNull(state.cursor().get());
        assertTrue(state.slots().containsValue(held));
        ArgumentCaptor<SellPreparedSale> prepared =
                ArgumentCaptor.forClass(SellPreparedSale.class);
        verify(fixture.persistence()).prepareNative(prepared.capture(), any(), any(), any());
        assertEquals(64, prepared.getValue().totalQuantity());
    }

    @Test
    void deathInTheClosingTickDropsTheSellChestAndParkedCursor() throws Exception {
        ModuleFixture fixture = moduleFixture();
        PlayerState state = statefulPlayer(fixture, UUID.randomUUID());
        ItemStack kept = nativeStoneStack("in-inventory");
        state.slots().put(0, kept);
        ItemStack selected = nativeStoneStack("selected");
        ItemStack held = nativeStoneStack("held-on-cursor");
        Inventory top = inventory(UUID.randomUUID());
        when(top.getStorageContents()).thenReturn(new ItemStack[] {selected});
        Object session = addSession(fixture.module(), state.player(), top,
                ((SellInventoryHolder) top.getHolder(false)).sessionId());
        setSessionPhase(session, "CLOSING");
        invoke(session, "parkCursor", new Class<?>[] {ItemStack.class}, held);
        when(fixture.persistence().transitionNativeSession(any(), any(), any(), any()))
                .thenReturn(CompletableFuture.completedFuture(new NativeSellSessionResult(
                        SellStorageStatus.APPLIED, Optional.empty(), "")));
        List<ItemStack> drops = new ArrayList<>(List.of(kept));
        org.bukkit.event.entity.PlayerDeathEvent death =
                mock(org.bukkit.event.entity.PlayerDeathEvent.class);
        when(death.getEntity()).thenReturn(state.player());
        when(death.getDrops()).thenReturn(drops);
        when(death.getKeepInventory()).thenReturn(false);

        fixture.module().onDeath(death);

        // Drops were captured before the event; the chest and the cursor were
        // not in the inventory then and must be added, not put back into an
        // inventory Paper is about to clear.
        assertEquals(List.of(kept, selected, held), drops);
        assertSame(kept, state.slots().get(0));
        assertEquals(1, state.slots().size());
        verify(top).clear();
        assertEquals("CLOSED", phase(session));
        assertTrue(sessions(fixture.module()).isEmpty());
        verify(fixture.persistence()).transitionNativeSession(any(),
                eq(NativeSellSessionState.OPEN), eq(NativeSellSessionState.RESTORED),
                eq("PLAYER_DIED"));
    }

    @Test
    void deathWithKeepInventoryStillRestoresIntoTheInventory() throws Exception {
        ModuleFixture fixture = moduleFixture();
        PlayerState state = statefulPlayer(fixture, UUID.randomUUID());
        ItemStack selected = nativeStoneStack("selected");
        Inventory top = inventory(UUID.randomUUID());
        when(top.getStorageContents()).thenReturn(new ItemStack[] {selected});
        Object session = addSession(fixture.module(), state.player(), top,
                ((SellInventoryHolder) top.getHolder(false)).sessionId());
        setSessionPhase(session, "CLOSING");
        statefulAddItem(state);
        when(fixture.persistence().transitionNativeSession(any(), any(), any(), any()))
                .thenReturn(CompletableFuture.completedFuture(new NativeSellSessionResult(
                        SellStorageStatus.APPLIED, Optional.empty(), "")));
        List<ItemStack> drops = new ArrayList<>();
        org.bukkit.event.entity.PlayerDeathEvent death =
                mock(org.bukkit.event.entity.PlayerDeathEvent.class);
        when(death.getEntity()).thenReturn(state.player());
        when(death.getDrops()).thenReturn(drops);
        when(death.getKeepInventory()).thenReturn(true);

        fixture.module().onDeath(death);

        assertTrue(drops.isEmpty());
        assertTrue(state.slots().containsValue(selected));
        assertEquals("CLOSED", phase(session));
    }

    @Test
    void theHistoryScanPageStaysInsideTheReceiptStoreLimit() throws Exception {
        // The receipt store rejects any page outside 1..100. Requesting more
        // threw straight out of /sell history, so pin the constant here rather
        // than discovering it again from a stack trace.
        java.lang.reflect.Field field = ShotzokSellModule.class
                .getDeclaredField("HISTORY_SCAN_PAGE_SIZE");
        field.setAccessible(true);
        int pageSize = field.getInt(null);
        assertTrue(pageSize >= 1 && pageSize <= 100,
                "history scan page size must stay within 1..100, was " + pageSize);
    }

    @Test
    void surplusThatCannotFitIsDroppedRatherThanDestroyed() throws Exception {
        // The abort path restores the baseline, which writes null into every
        // slot the baseline had empty. Anything picked up while the menu was
        // open must be handed back or dropped, never overwritten.
        ModuleFixture fixture = moduleFixture();
        Player player = mock(Player.class);
        PlayerInventory inventory = mock(PlayerInventory.class);
        org.bukkit.World world = mock(org.bukkit.World.class);
        org.bukkit.Location where = mock(org.bukkit.Location.class);
        when(player.getInventory()).thenReturn(inventory);
        when(player.getWorld()).thenReturn(world);
        when(player.getLocation()).thenReturn(where);

        ItemStack fits = surplusStack(3);
        ItemStack overflows = surplusStack(5);
        when(inventory.addItem(any(ItemStack.class))).thenAnswer(call -> {
            ItemStack offered = call.getArgument(0);
            java.util.HashMap<Integer, ItemStack> leftover = new java.util.HashMap<>();
            if (offered.getAmount() == 5) {
                leftover.put(0, offered);
            }
            return leftover;
        });

        invoke(fixture.module(), "returnOrDropNativeItems",
                new Class<?>[] {Player.class, List.class},
                player, List.of(fits, overflows));

        ArgumentCaptor<ItemStack> dropped = ArgumentCaptor.forClass(ItemStack.class);
        verify(world, times(1)).dropItemNaturally(eq(where), dropped.capture());
        assertEquals(5, dropped.getValue().getAmount());
        verify(inventory, times(2)).addItem(any(ItemStack.class));
    }

    @Test
    void fullFiveRowSelectionRestoresAllItemsWhenPersistenceRejectsAfterClearing()
            throws Exception {
        ModuleFixture fixture = moduleFixture();
        PlayerState state = statefulPlayer(fixture, UUID.randomUUID());
        PlayerInventory playerInventory = state.player().getInventory();
        org.bukkit.World world = mock(org.bukkit.World.class);
        org.bukkit.Location location = mock(org.bukkit.Location.class);
        when(state.player().getWorld()).thenReturn(world);
        when(state.player().getLocation()).thenReturn(location);

        for (int slot = 0; slot < SellInventorySnapshot.SLOT_COUNT; slot++) {
            state.slots().put(slot, nativeStoneStack("picked-up-" + slot));
        }
        ItemStack[] selected = new ItemStack[ShotzokSellModule.INVENTORY_SIZE];
        for (int slot = 0; slot < selected.length; slot++) {
            selected[slot] = nativeStoneStack("selected-" + slot);
        }
        Inventory top = inventory(UUID.randomUUID());
        when(top.getStorageContents()).thenReturn(selected);
        Object session = addSession(
                fixture.module(),
                state.player(),
                top,
                ((SellInventoryHolder) top.getHolder(false)).sessionId());
        setSessionPhase(session, "CLOSING");

        AtomicInteger returned = new AtomicInteger();
        when(playerInventory.addItem(any(ItemStack.class))).thenAnswer(invocation -> {
            ItemStack item = invocation.getArgument(0, ItemStack.class);
            int index = returned.getAndIncrement();
            java.util.HashMap<Integer, ItemStack> leftover = new java.util.HashMap<>();
            if (index < SellInventorySnapshot.SLOT_COUNT) {
                state.slots().put(index, item);
            } else {
                leftover.put(0, item);
            }
            return leftover;
        });
        when(fixture.persistence().transitionNativeSession(
                any(), any(), any(), any())).thenReturn(
                CompletableFuture.completedFuture(new NativeSellSessionResult(
                        SellStorageStatus.APPLIED,
                        Optional.empty(),
                        "")));
        when(fixture.persistence().prepareNative(any(), any(), any(), any()))
                .thenReturn(CompletableFuture.completedFuture(new SellStorageResult(
                        UUID.randomUUID(), SellStorageStatus.MONEY_REJECTED,
                        Optional.empty(), "TEST_PREPARE_REJECTED")));

        invoke(
                fixture.module(),
                "submitNativeAfterPlayerClose",
                new Class<?>[] {nestedClass("Session")},
                session);

        verify(fixture.persistence()).prepareNative(any(), any(), any(), any());
        verify(top, org.mockito.Mockito.atLeastOnce()).clear();
        assertEquals("CLOSED", phase(session));
        assertEquals(SellInventorySnapshot.SLOT_COUNT, state.slots().size());
        ArgumentCaptor<ItemStack> dropped = ArgumentCaptor.forClass(ItemStack.class);
        verify(world, times(ShotzokSellModule.INVENTORY_SIZE))
                .dropItemNaturally(eq(location), dropped.capture());
        assertEquals(
                (SellInventorySnapshot.SLOT_COUNT + ShotzokSellModule.INVENTORY_SIZE)
                        * 64,
                state.slots().values().stream().mapToInt(ItemStack::getAmount).sum()
                        + dropped.getAllValues().stream()
                        .mapToInt(ItemStack::getAmount).sum());
    }

    @ParameterizedTest
    @CsvSource({
            "36,1,false", "36,36,false", "36,1,true", "36,36,true",
            "45,0,false", "45,1,false", "45,36,false", "45,1,true", "45,36,true"
    })
    void fullPlayerSelectionStillPreparesWhenPickedUpItemsFillOnlyThePlayerInventory(
            int selectedStacks,
            int pickupStacks,
            boolean sameItem
    ) throws Exception {
        ModuleFixture fixture = moduleFixture();
        PlayerState state = statefulPlayer(fixture, UUID.randomUUID());
        ItemStack[] selected = new ItemStack[selectedStacks];
        String pickupIdentity = sameItem ? "selection" : "pickup";
        for (int slot = 0; slot < selected.length; slot++) {
            selected[slot] = mutableNativeStoneStack("selection", 64);
            if (slot < pickupStacks) {
                state.slots().put(slot, mutableNativeStoneStack(pickupIdentity, 64));
            }
        }
        Inventory top = inventory(UUID.randomUUID());
        when(top.getStorageContents()).thenReturn(selected);
        Object session = addSession(fixture.module(), state.player(), top,
                ((SellInventoryHolder) top.getHolder(false)).sessionId());
        SellInventorySnapshot baseline = mock(SellInventorySnapshot.class);
        when(baseline.items()).thenReturn(java.util.Arrays.asList(selected)
                .subList(0, SellInventorySnapshot.SLOT_COUNT));
        setField(session, "baseline", baseline);
        setSessionPhase(session, "CLOSING");
        when(fixture.persistence().prepareNative(any(), any(), any(), any()))
                .thenReturn(new CompletableFuture<>());

        invoke(fixture.module(), "submitNativeAfterPlayerClose",
                new Class<?>[] {nestedClass("Session")}, session);

        ArgumentCaptor<SellPreparedSale> prepared =
                ArgumentCaptor.forClass(SellPreparedSale.class);
        verify(fixture.persistence()).prepareNative(prepared.capture(), any(), any(), any());
        assertEquals(selectedStacks * 64, prepared.getValue().totalQuantity());
        assertTrue(prepared.getValue().items().stream()
                .noneMatch(SellPreparedItem::hasPlayerSourceSlot));
        assertEquals(pickupStacks, state.slots().size());
        for (int slot = 0; slot < pickupStacks; slot++) {
            assertEquals(pickupIdentity + ":64", new String(
                    state.slots().get(slot).serializeAsBytes(), StandardCharsets.UTF_8));
        }
    }

    private static ItemStack mutableNativeStoneStack(String identity, int initialAmount) {
        ItemStack stack = mock(ItemStack.class);
        AtomicInteger amount = new AtomicInteger(initialAmount);
        when(stack.getType()).thenReturn(Material.STONE);
        when(stack.getAmount()).thenAnswer(ignored -> amount.get());
        doAnswer(invocation -> {
            amount.set(invocation.getArgument(0));
            return null;
        }).when(stack).setAmount(anyInt());
        when(stack.getMaxStackSize()).thenReturn(64);
        when(stack.clone()).thenAnswer(ignored -> mutableNativeStoneStack(identity, amount.get()));
        ItemMeta meta = mock(ItemMeta.class);
        when(meta.getAsString()).thenReturn(identity);
        when(stack.getItemMeta()).thenReturn(meta);
        when(stack.isSimilar(any(ItemStack.class))).thenAnswer(invocation -> {
            ItemStack other = invocation.getArgument(0);
            return other != null && other.getItemMeta() != null
                    && identity.equals(other.getItemMeta().getAsString());
        });
        when(stack.serializeAsBytes()).thenAnswer(ignored ->
                (identity + ":" + amount.get()).getBytes(StandardCharsets.UTF_8));
        return stack;
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"recover", "returnLegacyEscrow"})
    void unlinkedNativeEscrowNeverUsesLegacyPlayerSlots(String method) throws Exception {
        ModuleFixture fixture = moduleFixture();
        PlayerState state = statefulPlayer(fixture, UUID.randomUUID());
        SellSagaSnapshot nativeSaga = saga(state.player().getUniqueId(),
                SellSagaState.RETURN_PENDING, SellPreparedItem.NO_PLAYER_SOURCE_SLOT);

        invoke(fixture.module(), method, new Class<?>[] {Player.class, SellSagaSnapshot.class},
                state.player(), nativeSaga);

        verify(fixture.persistence()).transition(eq(nativeSaga.saleId()),
                eq(SellSagaState.RETURN_PENDING), eq(SellSagaState.MANUAL_HOLD),
                any(), eq("NATIVE_SESSION_LINK_MISSING"));
        verify(state.player().getInventory(), never()).getItem(anyInt());
        verify(state.player().getInventory(), never()).setItem(anyInt(),
                org.mockito.ArgumentMatchers.nullable(ItemStack.class));
    }

    @Test
    void completedNativeSaleWithAnOlderPlayerMarkerUsesItsFinishedJournal() throws Exception {
        ModuleFixture fixture = moduleFixture();
        PlayerState state = statefulPlayer(fixture, UUID.randomUUID());
        SellSagaSnapshot completed = saga(state.player().getUniqueId(),
                SellSagaState.COMPLETED, SellPreparedItem.NO_PLAYER_SOURCE_SLOT);
        SellInventorySnapshot empty = SellInventorySnapshot.empty();
        NativeSellSessionSnapshot finished = new NativeSellSessionSnapshot(
                UUID.randomUUID(), state.player().getUniqueId(), NativeSellSessionState.FINISHED, 2,
                empty.encoded(), empty.sha256(), empty.encoded(), empty.sha256(), completed.saleId(),
                Instant.EPOCH, "");
        when(fixture.persistence().nativeSessionForSale(completed.saleId()))
                .thenReturn(CompletableFuture.completedFuture(Optional.of(finished)));
        state.persistentValues().put(new NamespacedKey(fixture.plugin(), "sell_recovery_sale"),
                completed.saleId().toString());

        invoke(fixture.module(), "recover", new Class<?>[] {Player.class, SellSagaSnapshot.class},
                state.player(), completed);

        verify(state.player()).saveData();
        verify(fixture.persistence(), never()).settleEscrowed(any());
        verify(fixture.persistence(), never()).transition(any(), any(), eq(SellSagaState.MANUAL_HOLD),
                any(), any());
        assertTrue(state.persistentValues().isEmpty());
    }

    @Test
    void forcedRollbackReturnsCursorItemBeforeClearingCursor() throws Exception {
        ModuleFixture fixture = moduleFixture();
        PlayerState state = statefulPlayer(fixture, UUID.randomUUID());
        Inventory top = inventory(UUID.randomUUID());
        when(top.getStorageContents()).thenReturn(new ItemStack[0]);
        Object session = addSession(
                fixture.module(),
                state.player(),
                top,
                ((SellInventoryHolder) top.getHolder(false)).sessionId());
        ItemStack cursor = nativeStoneStack("cursor-item");
        state.cursor().set(cursor);
        when(state.player().getInventory().addItem(any(ItemStack.class)))
                .thenAnswer(invocation -> {
                    ItemStack item = invocation.getArgument(0, ItemStack.class);
                    state.slots().put(0, item);
                    return new java.util.HashMap<Integer, ItemStack>();
                });
        when(fixture.persistence().transitionNativeSession(
                any(), any(), any(), any())).thenReturn(
                CompletableFuture.completedFuture(new NativeSellSessionResult(
                        SellStorageStatus.APPLIED,
                        Optional.empty(),
                        "")));

        invoke(
                fixture.module(),
                "restoreOpenNativeSession",
                new Class<?>[] {
                        nestedClass("Session"),
                        String.class,
                        boolean.class,
                        boolean.class
                },
                session,
                "TEST_FORCED_ABORT",
                false,
                false);

        assertNull(state.cursor().get());
        assertSame(cursor, state.slots().get(0));
    }

    @Test
    void surplusThatFitsIsNeverDropped() throws Exception {
        ModuleFixture fixture = moduleFixture();
        Player player = mock(Player.class);
        PlayerInventory inventory = mock(PlayerInventory.class);
        org.bukkit.World world = mock(org.bukkit.World.class);
        when(player.getInventory()).thenReturn(inventory);
        when(player.getWorld()).thenReturn(world);
        when(player.getLocation()).thenReturn(mock(org.bukkit.Location.class));
        when(inventory.addItem(any(ItemStack.class)))
                .thenReturn(new java.util.HashMap<>());

        invoke(fixture.module(), "returnOrDropNativeItems",
                new Class<?>[] {Player.class, List.class},
                player, List.of(surplusStack(1)));

        verify(world, never()).dropItemNaturally(any(), any(ItemStack.class));
    }

    @Test
    void reservationRefusesEveryClickThatMovesAnItemOutOfTheTrackedArea() throws Exception {
        ModuleFixture fixture = moduleFixture();
        Player owner = player(UUID.randomUUID());
        Inventory top = inventory(UUID.randomUUID());
        addSession(fixture.module(), owner, top,
                ((SellInventoryHolder) top.getHolder(false)).sessionId());
        PlayerInventory own = mock(PlayerInventory.class);

        // F over a slot: an InventoryClickEvent, never a PlayerSwapHandItemsEvent.
        InventoryClickEvent offhand = click(owner, top, 50, own, 14, ClickType.SWAP_OFFHAND);
        when(offhand.getHotbarButton()).thenReturn(40);
        fixture.module().onInventoryClick(offhand);
        verify(offhand).setCancelled(true);

        InventoryClickEvent numberForty = click(owner, top, 50, own, 14, ClickType.NUMBER_KEY);
        when(numberForty.getHotbarButton()).thenReturn(40);
        fixture.module().onInventoryClick(numberForty);
        verify(numberForty).setCancelled(true);

        for (org.bukkit.event.inventory.InventoryAction action : List.of(
                org.bukkit.event.inventory.InventoryAction.PICKUP_FROM_BUNDLE,
                org.bukkit.event.inventory.InventoryAction.PICKUP_ALL_INTO_BUNDLE,
                org.bukkit.event.inventory.InventoryAction.PICKUP_SOME_INTO_BUNDLE,
                org.bukkit.event.inventory.InventoryAction.PLACE_FROM_BUNDLE,
                org.bukkit.event.inventory.InventoryAction.PLACE_ALL_INTO_BUNDLE,
                org.bukkit.event.inventory.InventoryAction.PLACE_SOME_INTO_BUNDLE)) {
            InventoryClickEvent bundle = click(owner, top, 3, top, 3, ClickType.LEFT);
            when(bundle.getAction()).thenReturn(action);
            fixture.module().onInventoryClick(bundle);
            verify(bundle).setCancelled(true);
        }

        InventoryClickEvent rightWithBundle = click(owner, top, 3, top, 3, ClickType.RIGHT);
        ItemStack bundleItem = ChestSaleSelectionTest.item(Material.BUNDLE, 1);
        when(rightWithBundle.getCursor()).thenReturn(bundleItem);
        fixture.module().onInventoryClick(rightWithBundle);
        verify(rightWithBundle).setCancelled(true);

        // Ordinary vanilla routes stay untouched (Mouse Tweaks depends on them).
        for (ClickType allowed : List.of(ClickType.LEFT, ClickType.SHIFT_LEFT, ClickType.RIGHT)) {
            InventoryClickEvent ordinary = click(owner, top, 50, own, 14, allowed);
            when(ordinary.getAction()).thenReturn(
                    org.bukkit.event.inventory.InventoryAction.PICKUP_ALL);
            fixture.module().onInventoryClick(ordinary);
            verify(ordinary, never()).setCancelled(true);
        }
        InventoryClickEvent hotbar = click(owner, top, 3, top, 3, ClickType.NUMBER_KEY);
        when(hotbar.getHotbarButton()).thenReturn(4);
        fixture.module().onInventoryClick(hotbar);
        verify(hotbar, never()).setCancelled(true);
    }

    @Test
    void abortNeverRecreatesABaselineItemThatLeftTheObservableArea() throws Exception {
        // Baseline slot 0 held 64 "diamond"; it was swapped to the offhand
        // (or into a bundle) during the session, so the rollback cannot see
        // it. Rewriting the baseline would hand it back a second time.
        ModuleFixture fixture = moduleFixture();
        PlayerState state = statefulPlayer(fixture, UUID.randomUUID());
        ItemStack journaled = mutableNativeStoneStack("diamond", 64);
        ItemStack pickedUp = mutableNativeStoneStack("dirt", 5);
        state.slots().put(7, pickedUp);
        Inventory top = inventory(UUID.randomUUID());
        when(top.getStorageContents()).thenReturn(new ItemStack[0]);
        Object session = addSession(fixture.module(), state.player(), top,
                ((SellInventoryHolder) top.getHolder(false)).sessionId());
        SellInventorySnapshot baseline = mock(SellInventorySnapshot.class);
        java.util.ArrayList<ItemStack> layout = new java.util.ArrayList<>(
                java.util.Collections.nCopies(SellInventorySnapshot.SLOT_COUNT, null));
        layout.set(0, journaled);
        when(baseline.slotItems()).thenReturn(layout);
        when(baseline.items()).thenReturn(List.of(journaled));
        setField(session, "baseline", baseline);
        when(state.player().getInventory().addItem(any(ItemStack.class))).thenAnswer(call -> {
            ItemStack item = call.getArgument(0, ItemStack.class);
            state.slots().put(20, item);
            return new java.util.HashMap<Integer, ItemStack>();
        });
        when(fixture.persistence().transitionNativeSession(any(), any(), any(), any()))
                .thenReturn(CompletableFuture.completedFuture(new NativeSellSessionResult(
                        SellStorageStatus.APPLIED, Optional.empty(), "")));

        invoke(fixture.module(), "restoreOpenNativeSession",
                new Class<?>[] {nestedClass("Session"), String.class, boolean.class, boolean.class},
                session, "SESSION_ABORTED", false, false);

        verify(baseline, never()).restore(any());
        assertEquals(1, state.slots().size());
        ItemStack only = state.slots().values().iterator().next();
        assertEquals("dirt:5", new String(only.serializeAsBytes(), StandardCharsets.UTF_8));
    }

    @Test
    void observedRollbackLayoutRestoresSlotsFromObservedItemsOnly() {
        ItemStack diamonds = mutableNativeStoneStack("diamond", 64);
        ItemStack gold = mutableNativeStoneStack("gold", 10);
        java.util.ArrayList<ItemStack> baseline = new java.util.ArrayList<>(
                java.util.Collections.nCopies(SellInventorySnapshot.SLOT_COUNT, null));
        baseline.set(0, diamonds);
        baseline.set(3, gold);
        List<ItemStack> observed = List.of(
                mutableNativeStoneStack("diamond", 32),
                mutableNativeStoneStack("gold", 10),
                mutableNativeStoneStack("dirt", 5));

        ShotzokSellModule.RollbackLayout result =
                ShotzokSellModule.observedRollbackLayout(baseline, observed);

        assertEquals(32, result.slots()[0].getAmount());
        assertEquals(10, result.slots()[3].getAmount());
        assertEquals(1, result.leftovers().size());
        assertEquals("dirt:5", new String(
                result.leftovers().getFirst().serializeAsBytes(), StandardCharsets.UTF_8));
        assertEquals(32L, result.missingBaselineItems());
        assertEquals(32, observed.getFirst().getAmount(), "observed items are never consumed");
    }

    @Test
    void terminallyFailedMoneyReleasesUnmarkedPlayersAndHoldsMarkedOnes() throws Exception {
        ModuleFixture fixture = moduleFixture();
        PlayerState state = statefulPlayer(fixture, UUID.randomUUID());
        com.shotzok.economy.money.MoneyService service =
                mock(com.shotzok.economy.money.MoneyService.class);
        when(service.state()).thenReturn(com.shotzok.economy.money.MoneyServiceState.FAILED);
        Field moneyField = ShotzokSellModule.class.getDeclaredField("moneyModule");
        moneyField.setAccessible(true);
        ShotzokMoneyModule money = (ShotzokMoneyModule) moneyField.get(fixture.module());
        when(money.service()).thenReturn(Optional.of(service));
        UUID id = state.player().getUniqueId();

        playerDataBarriers(fixture.module()).add(id);
        invoke(fixture.module(), "recoverPlayer",
                new Class<?>[] {Player.class, int.class}, state.player(), 0);
        assertFalse(playerDataBarriers(fixture.module()).contains(id));

        state.persistentValues().put(new NamespacedKey(fixture.plugin(), "sell_recovery_sale"),
                UUID.randomUUID().toString());
        playerDataBarriers(fixture.module()).add(id);
        invoke(fixture.module(), "recoverPlayer",
                new Class<?>[] {Player.class, int.class}, state.player(), 0);
        assertTrue(playerDataBarriers(fixture.module()).contains(id));

        verify(fixture.persistence(), never()).activeNativeSession(any());
        verify(fixture.scheduler(), never()).runTaskLater(eq(fixture.plugin()),
                any(Runnable.class), org.mockito.ArgumentMatchers.anyLong());
    }

    @Test
    void quitAndHeldSalesNoLongerPinSellReload() throws Exception {
        ModuleFixture fixture = moduleFixture();
        Player owner = player(UUID.randomUUID());
        UUID heldSale = UUID.randomUUID();
        UUID heldSession = UUID.randomUUID();
        nativeLinks(fixture.module()).put(heldSale, nativeLink(heldSession, owner.getUniqueId()));
        when(fixture.persistence().sale(heldSale)).thenReturn(
                CompletableFuture.completedFuture(Optional.empty()));

        invoke(fixture.module(), "holdNativeSale",
                new Class<?>[] {UUID.class, String.class}, heldSale, "TEST_HOLD");
        assertTrue(nativeLinks(fixture.module()).isEmpty());
        verify(fixture.persistence()).transitionNativeSession(heldSession,
                NativeSellSessionState.PREPARED, NativeSellSessionState.MANUAL_HOLD, "TEST_HOLD");

        nativeLinks(fixture.module()).put(UUID.randomUUID(),
                nativeLink(UUID.randomUUID(), owner.getUniqueId()));
        playerDataBarriers(fixture.module()).add(owner.getUniqueId());
        assertTrue((boolean) invoke(fixture.module(), "reloadBusy", new Class<?>[0]));
        org.bukkit.event.player.PlayerQuitEvent quit =
                mock(org.bukkit.event.player.PlayerQuitEvent.class);
        when(quit.getPlayer()).thenReturn(owner);
        fixture.module().onQuit(quit);

        assertFalse((boolean) invoke(fixture.module(), "reloadBusy", new Class<?>[0]));
    }

    @Test
    void indistinguishableBaselineAndPostUsesTheEscrowedMarkerOrHolds() throws Exception {
        for (boolean escrowedMarker : new boolean[] {false, true}) {
            ModuleFixture fixture = moduleFixture();
            PlayerState state = statefulPlayer(fixture, UUID.randomUUID());
            SellSagaSnapshot prepared = saga(state.player().getUniqueId(),
                    SellSagaState.PREPARED, SellPreparedItem.NO_PLAYER_SOURCE_SLOT);
            SellInventorySnapshot empty = SellInventorySnapshot.empty();
            NativeSellSessionSnapshot nativeSession = new NativeSellSessionSnapshot(
                    UUID.randomUUID(), state.player().getUniqueId(),
                    NativeSellSessionState.PREPARED, 2, empty.encoded(), empty.sha256(),
                    empty.encoded(), empty.sha256(), prepared.saleId(), Instant.EPOCH, "");
            when(fixture.persistence().sale(prepared.saleId())).thenReturn(
                    CompletableFuture.completedFuture(Optional.of(prepared)));
            when(fixture.persistence().transition(any(), any(), any(), any(), any()))
                    .thenReturn(new CompletableFuture<>());
            when(fixture.verifier().verify(any(), any())).thenReturn(new CompletableFuture<>());
            if (escrowedMarker) {
                state.persistentValues().put(new NamespacedKey(fixture.plugin(),
                        "sell_recovery_sale"), prepared.saleId().toString());
                state.persistentValues().put(new NamespacedKey(fixture.plugin(),
                        "sell_recovery_phase"), "ESCROWED");
                state.persistentValues().put(new NamespacedKey(fixture.plugin(),
                        "sell_recovery_manifest"), prepared.itemManifestSha256());
            }

            invoke(fixture.module(), "recoverNativePrepared",
                    new Class<?>[] {Player.class, NativeSellSessionSnapshot.class,
                            SellSagaSnapshot.class},
                    state.player(), nativeSession, prepared);

            // Never the old CANCELLED: that left escrow neither returned nor paid.
            verify(fixture.persistence(), never()).transition(any(), any(),
                    eq(SellSagaState.CANCELLED), any(), any());
            if (escrowedMarker) {
                verify(fixture.verifier()).verify(eq(state.player().getUniqueId()), any());
                verify(fixture.persistence(), never()).transition(any(), any(),
                        eq(SellSagaState.MANUAL_HOLD), any(), any());
            } else {
                verify(fixture.persistence()).transition(eq(prepared.saleId()),
                        eq(SellSagaState.PREPARED), eq(SellSagaState.MANUAL_HOLD), isNull(),
                        eq("NATIVE_BASELINE_POST_INDISTINGUISHABLE"));
                verify(fixture.verifier(), never()).verify(any(), any());
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<UUID, Object> nativeLinks(ShotzokSellModule module) throws Exception {
        Field field = ShotzokSellModule.class.getDeclaredField("nativeSessionBySale");
        field.setAccessible(true);
        return (Map<UUID, Object>) field.get(module);
    }

    private static Object nativeLink(UUID sessionId, UUID playerId) throws Exception {
        Constructor<?> constructor = nestedClass("NativeSaleLink")
                .getDeclaredConstructor(UUID.class, UUID.class);
        constructor.setAccessible(true);
        return constructor.newInstance(sessionId, playerId);
    }

    private static Object invoke(
            Object target,
            String name,
            Class<?>[] parameterTypes,
            Object... arguments
    ) throws Exception {
        Method method = target.getClass().getDeclaredMethod(name, parameterTypes);
        method.setAccessible(true);
        return method.invoke(target, arguments);
    }

    private static void setField(Object target, String name, Object value)
            throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private record ModuleFixture(
            ShotzokSellModule module,
            ShotzokCorePlugin plugin,
            SellPersistenceService persistence,
            BukkitScheduler scheduler,
            PlayerDataDurabilityVerifier verifier
    ) {
    }

    private record PlayerState(
            Player player,
            Map<Integer, ItemStack> slots,
            Map<NamespacedKey, Object> persistentValues,
            AtomicReference<ItemStack> cursor
    ) {
    }
}
