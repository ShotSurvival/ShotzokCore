package com.shotzok.economy.shop;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.MoneyService;
import com.shotzok.economy.money.MoneyServiceState;
import com.shotzok.economy.money.ShotzokMoneyModule;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class MoneyShopMenuTest {
    @BeforeAll static void setup() { PaperRegistryTestBootstrap.install(); }

    @Test void hubCatalogueAdjustmentsAndRepeatBuyKeepExactSimpleLayout() throws Exception {
        MoneyShopConfig config = MoneyShopConfig.read(MoneyShopConfigTest.defaults());
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        when(plugin.getName()).thenReturn("ShotzokCore");
        when(plugin.namespace()).thenReturn("shotzokcore");
        when(plugin.isEnabled()).thenReturn(true);
        ShotzokMoneyModule money = mock(ShotzokMoneyModule.class);
        MoneyService service = mock(MoneyService.class);
        when(service.state()).thenReturn(MoneyServiceState.READY);
        when(money.service()).thenReturn(Optional.of(service));
        ShotzokMoneyShopModule module = new ShotzokMoneyShopModule(plugin, money);
        MoneyShopPurchases purchases = mock(MoneyShopPurchases.class);
        field(module, "config", config);
        field(module, "purchases", purchases);
        field(module, "active", true);
        Player player = mock(Player.class);
        UUID id = UUID.randomUUID();
        when(player.getUniqueId()).thenReturn(id);
        when(player.isOnline()).thenReturn(true);
        when(player.hasPermission(anyString())).thenReturn(true);
        AtomicReference<Inventory> current = new AtomicReference<>();
        InventoryView view = mock(InventoryView.class);
        when(player.getOpenInventory()).thenReturn(view);
        when(view.getTopInventory()).thenAnswer(ignored -> current.get());
        when(player.openInventory(any(Inventory.class))).thenAnswer(call -> {
            if (current.get() != null) module.close(closeEvent(player, current.get(), InventoryCloseEvent.Reason.OPEN_NEW));
            current.set(call.getArgument(0));
            return view;
        });
        var tasks = new ArrayDeque<Runnable>();
        BukkitScheduler scheduler = mock(BukkitScheduler.class);
        when(scheduler.runTask(eq(plugin), any(Runnable.class))).thenAnswer(call -> { tasks.add(call.getArgument(1)); return null; });
        when(scheduler.runTaskLater(eq(plugin), any(Runnable.class), eq(1L))).thenAnswer(call -> { tasks.add(call.getArgument(1)); return null; });

        try (var bukkit = mockStatic(Bukkit.class);
             var items = mockConstruction(ItemStack.class, (item, context) -> {
                 when(item.getType()).thenReturn((Material) context.arguments().getFirst());
                 when(item.getAmount()).thenReturn(context.arguments().size() > 1 ? (Integer) context.arguments().get(1) : 1);
                 ItemMeta meta = mock(ItemMeta.class);
                 AtomicReference<Component> name = new AtomicReference<>();
                 AtomicReference<List<Component>> lore = new AtomicReference<>();
                 when(item.getItemMeta()).thenReturn(meta);
                 when(item.setItemMeta(meta)).thenReturn(true);
                 when(meta.getPersistentDataContainer()).thenReturn(mock(PersistentDataContainer.class));
                 doAnswer(call -> { name.set(call.getArgument(0)); return null; }).when(meta).customName(any(Component.class));
                 doAnswer(call -> { lore.set(call.getArgument(0)); return null; }).when(meta).lore(anyList());
                 when(meta.customName()).thenAnswer(ignored -> name.get());
                 when(meta.lore()).thenAnswer(ignored -> lore.get());
             })) {
            bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
            bukkit.when(() -> Bukkit.getPlayer(id)).thenReturn(player);
            bukkit.when(() -> Bukkit.createInventory(any(InventoryHolder.class), eq(27), any(Component.class)))
                    .thenAnswer(call -> inventory(call.getArgument(0)));

            module.onCommand(player, "shop", new String[0]);
            assertFalse(module.isPurchaseView(id));
            assertEquals("Key Shop", name(current.get().getItem(11)));
            assertEquals("Money Shop", name(current.get().getItem(15)));
            assertTrue(current.get().getItem(11).getItemMeta().lore().isEmpty());
            click(module, player, 15);
            assertFalse(module.isPurchaseView(id));
            assertNotNull(current.get().getItem(config.back().slot()));
            assertEquals(Material.OBSIDIAN, current.get().getItem(9).getType());
            assertEquals(Material.ENDER_CHEST, current.get().getItem(17).getType());
            assertEquals(List.of("$250"), current.get().getItem(9).getItemMeta().lore().stream().map(MoneyShopMenuTest::plain).toList());
            verify(current.get().getItem(9).getItemMeta().getPersistentDataContainer()).set(
                    eq(new NamespacedKey(plugin, "sell_ui_control")), eq(PersistentDataType.BYTE), eq((byte) 1));

            click(module, player, 9);
            Inventory purchaseView = current.get();
            assertTrue(module.isPurchaseView(id));
            Inventory unrelated = mock(Inventory.class);
            current.set(unrelated);
            assertFalse(module.isPurchaseView(id), "A stale tracked menu never authorizes another container");
            current.set(purchaseView);
            assertEquals(1, purchaseView.getItem(13).getAmount());
            assertNull(purchaseView.getItem(12));
            assertEquals("Cancel", name(purchaseView.getItem(4)));
            assertEquals("Buy $250", name(purchaseView.getItem(22)));
            click(module, player, 15); // +8
            assertEquals(9, purchaseView.getItem(13).getAmount());
            assertEquals("-8", name(purchaseView.getItem(11)));
            assertTrue(purchaseView.getItem(15).getItemMeta().lore().isEmpty());
            click(module, player, 11); // -8
            assertEquals(1, purchaseView.getItem(13).getAmount());
            click(module, player, 11); // forged click on hidden -8
            assertEquals(1, purchaseView.getItem(13).getAmount());
            click(module, player, 17); // +32 ->33
            for (int slot = 14; slot <= 17; slot++) assertNotNull(purchaseView.getItem(slot));
            click(module, player, 17); // +32 at 33 caps at 64, rather than hiding the button
            assertEquals(64, purchaseView.getItem(13).getAmount());
            click(module, player, 10); // -16 ->48
            for (int i = 0; i < 4; i++) click(module, player, 12); // -1 ->44
            assertEquals(44, purchaseView.getItem(13).getAmount());
            assertNotNull(purchaseView.getItem(17));
            click(module, player, 17); // 44 +32 ->64
            assertEquals(64, purchaseView.getItem(13).getAmount());
            for (int slot = 14; slot <= 17; slot++) assertNull(purchaseView.getItem(slot));
            click(module, player, 14); // forged +1 at max
            assertEquals(64, purchaseView.getItem(13).getAmount());
            assertEquals("Buy $16000", name(purchaseView.getItem(22)));
            when(plugin.hasBankInventoryTransfer(id)).thenReturn(true);
            click(module, player, 22); // Cash-removal barrier blocks repeated settlement.
            click(module, player, 12); // And quantity changes.
            click(module, player, 4); // And navigation.
            module.onCommand(player, "shop", new String[0]);
            verify(purchases, never()).buy(any(), anyString(), anyInt(), any());
            assertSame(purchaseView, current.get());
            assertEquals(64, purchaseView.getItem(13).getAmount());
            when(plugin.hasBankInventoryTransfer(id)).thenReturn(false);
            click(module, player, 22);
            click(module, player, 22);
            verify(purchases, times(2)).buy(id, "OBSIDIAN", 64, MoneyAmount.parse("250"));
            assertSame(purchaseView, current.get());
            assertEquals(64, purchaseView.getItem(13).getAmount());
            verify(player, never()).closeInventory();
            click(module, player, 4);
            assertEquals(Material.OBSIDIAN, current.get().getItem(9).getType());
            assertNotNull(current.get().getItem(config.back().slot()));
            click(module, player, config.back().slot());
            assertEquals("Key Shop", name(current.get().getItem(11)));
            click(module, player, 11);
            verify(plugin).openKeyShopFromShop(player);
            verify(player, never()).performCommand(anyString());
            assertTrue(tasks.isEmpty(), "Menu transitions do not act like Escape");

            click(module, player, 15);
            escape(module, player, current);
            assertEquals(1, tasks.size());
            tasks.remove().run();
            assertEquals("Key Shop", name(current.get().getItem(11)));

            click(module, player, 15);
            click(module, player, 9);
            escape(module, player, current);
            when(purchases.inventoryBlocked(id)).thenReturn(true);
            tasks.remove().run();
            assertEquals(InventoryType.CRAFTING, current.get().getType());
            assertEquals(1, tasks.size(), "Escape waits for an in-flight delivery without bypassing its guard");
            when(purchases.inventoryBlocked(id)).thenReturn(false);
            when(plugin.hasBankInventoryTransfer(id)).thenReturn(true);
            tasks.remove().run();
            assertEquals(InventoryType.CRAFTING, current.get().getType());
            assertEquals(1, tasks.size(), "Escape also waits for cash removal before reopening the hub");
            when(plugin.hasBankInventoryTransfer(id)).thenReturn(false);
            tasks.remove().run();
            assertEquals("Key Shop", name(current.get().getItem(11)));
            escape(module, player, current);
            assertTrue(tasks.isEmpty(), "Escape from the hub closes normally");

            module.onCommand(player, "moneyshop", new String[0]);
            Inventory direct = current.get();
            assertNull(direct.getItem(config.back().slot()));
            click(module, player, config.back().slot());
            assertSame(direct, current.get(), "Forged hidden Back must do nothing");
            click(module, player, 9);
            click(module, player, 4);
            assertNull(current.get().getItem(config.back().slot()));
            escape(module, player, current);
            assertTrue(tasks.isEmpty(), "Direct catalogue Escape does not return to hub");
            module.onCommand(player, "moneyshop", new String[0]);
            click(module, player, 9);
            escape(module, player, current);
            assertTrue(tasks.isEmpty(), "Direct purchase Escape does not return to hub");

            module.onCommand(player, "moneyshop", new String[0]);
            click(module, player, 13); // Ender pearls
            Inventory pearlView = current.get();
            assertEquals(Material.ENDER_PEARL, pearlView.getItem(13).getType());
            assertEquals(1, pearlView.getItem(13).getAmount());
            click(module, player, 17); // +32 must cap at 16, not 33 or 64
            assertEquals(16, pearlView.getItem(13).getAmount());
            assertEquals("Buy $800", name(pearlView.getItem(22)));
            for (int slot = 14; slot <= 17; slot++) {
                assertNull(pearlView.getItem(slot));
                click(module, player, slot); // Forged hidden plus clicks
                assertEquals(16, pearlView.getItem(13).getAmount());
            }
            click(module, player, 12); // -1 ->15
            for (int slot = 14; slot <= 17; slot++) assertNotNull(pearlView.getItem(slot));
            click(module, player, 15); // +8 ->16
            assertEquals(16, pearlView.getItem(13).getAmount());
            click(module, player, 22);
            click(module, player, 22);
            verify(purchases, times(2)).buy(id, "ENDER_PEARL", 16, MoneyAmount.parse("50"));
            assertSame(pearlView, current.get());
            assertEquals(16, pearlView.getItem(13).getAmount());
        }
    }

    private static InventoryCloseEvent closeEvent(Player player, Inventory inventory, InventoryCloseEvent.Reason reason) {
        InventoryCloseEvent event = mock(InventoryCloseEvent.class);
        when(event.getInventory()).thenReturn(inventory);
        when(event.getPlayer()).thenReturn(player);
        when(event.getReason()).thenReturn(reason);
        return event;
    }

    private static void escape(ShotzokMoneyShopModule module, Player player, AtomicReference<Inventory> current) {
        module.close(closeEvent(player, current.get(), InventoryCloseEvent.Reason.PLAYER));
        Inventory ordinary = mock(Inventory.class);
        when(ordinary.getType()).thenReturn(InventoryType.CRAFTING);
        current.set(ordinary);
    }

    private static Inventory inventory(InventoryHolder holder) {
        Inventory inventory = mock(Inventory.class);
        ItemStack[] slots = new ItemStack[27];
        when(inventory.getHolder(false)).thenReturn(holder);
        when(inventory.getItem(anyInt())).thenAnswer(call -> slots[(Integer) call.getArgument(0)]);
        doAnswer(call -> { slots[(Integer) call.getArgument(0)] = call.getArgument(1); return null; })
                .when(inventory).setItem(anyInt(), any(ItemStack.class));
        doAnswer(call -> { Arrays.fill(slots, null); return null; }).when(inventory).clear();
        return inventory;
    }

    private static void click(ShotzokMoneyShopModule module, Player player, int slot) {
        InventoryClickEvent event = mock(InventoryClickEvent.class);
        InventoryView view = player.getOpenInventory();
        when(event.getView()).thenReturn(view);
        when(event.getWhoClicked()).thenReturn(player);
        when(event.getRawSlot()).thenReturn(slot);
        when(event.isLeftClick()).thenReturn(true);
        module.click(event);
        verify(event).setCancelled(true);
    }

    private static String name(ItemStack item) { return plain(item.getItemMeta().customName()); }
    private static String plain(Component component) { return PlainTextComponentSerializer.plainText().serialize(component); }
    private static void field(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
