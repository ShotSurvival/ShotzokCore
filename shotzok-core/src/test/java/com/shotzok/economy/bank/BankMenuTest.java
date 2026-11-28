package com.shotzok.economy.bank;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.money.ShotzokMoneyModule;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.*;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.*;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BankMenuTest {
    @BeforeAll static void registry() { com.shotzok.economy.sell.PaperRegistryTestBootstrap.install(); }
    @Test void bankUsesSharedLayoutPreservesBackContextAndKeepsPaymentChoicesSeparate() throws Exception {
        var config = BankConfig.read(BankConfigTest.defaults()); var plugin = mock(ShotzokCorePlugin.class);
        when(plugin.isEnabled()).thenReturn(true);
        var module = spy(new ShotzokBankModule(plugin, mock(ShotzokMoneyModule.class))); var store = mock(BankPersistenceService.class);
        doReturn(true).when(module).transfer(any(Player.class), eq(CashPlan.Kind.WITHDRAW), anyInt());
        var player = mock(Player.class); UUID id = UUID.randomUUID(); when(player.getUniqueId()).thenReturn(id);
        when(player.isOnline()).thenReturn(true); when(player.hasPermission(anyString())).thenReturn(true);
        var data = mock(PersistentDataContainer.class); when(player.getPersistentDataContainer()).thenReturn(data);
        Map<NamespacedKey, String> preferences = new HashMap<>();
        when(data.get(any(NamespacedKey.class), eq(PersistentDataType.STRING))).thenAnswer(call -> preferences.get(call.getArgument(0)));
        doAnswer(call -> { preferences.put(call.getArgument(0), call.getArgument(2)); return null; })
                .when(data).set(any(NamespacedKey.class), eq(PersistentDataType.STRING), anyString());
        when(store.bankSnapshot(id)).thenReturn(CompletableFuture.completedFuture(new BankSnapshot(id, 1_000_000, 25_000, 975_000, 500, 0)));
        field(module, "config", config); field(module, "store", store); field(module, "active", true);
        AtomicReference<Inventory> current = new AtomicReference<>();
        var view = mock(InventoryView.class); when(player.getOpenInventory()).thenReturn(view); when(view.getTopInventory()).thenAnswer(call -> current.get());
        when(player.openInventory(any(Inventory.class))).thenAnswer(call -> { current.set(call.getArgument(0)); return view; });
        var scheduler = mock(BukkitScheduler.class);
        when(scheduler.runTask(eq(plugin), any(Runnable.class))).thenAnswer(call -> { ((Runnable) call.getArgument(1)).run(); return null; });
        try (var bukkit = mockStatic(Bukkit.class); var items = mockConstruction(ItemStack.class, (item, context) -> {
            var meta = mock(ItemMeta.class); var name = new AtomicReference<Component>();
            when(item.getItemMeta()).thenReturn(meta); when(meta.getPersistentDataContainer()).thenReturn(mock(PersistentDataContainer.class));
            doAnswer(call -> { name.set(call.getArgument(0)); return null; }).when(meta).displayName(any(Component.class));
            when(meta.displayName()).thenAnswer(call -> name.get());
            var count = new java.util.concurrent.atomic.AtomicInteger(1);
            doAnswer(call -> { count.set(call.getArgument(0)); return null; }).when(item).setAmount(anyInt());
            when(item.getAmount()).thenAnswer(call -> count.get());
        })) {
            bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
            bukkit.when(() -> Bukkit.createInventory(any(InventoryHolder.class), eq(27), any(Component.class))).thenAnswer(call -> {
                var inventory = mock(Inventory.class); InventoryHolder holder = call.getArgument(0); ItemStack[] contents = new ItemStack[27];
                when(inventory.getSize()).thenReturn(27);
                when(inventory.getHolder(false)).thenReturn(holder); when(inventory.getItem(anyInt())).thenAnswer(c -> contents[(int) c.getArgument(0)]);
                doAnswer(c -> { Arrays.fill(contents, null); return null; }).when(inventory).clear();
                doAnswer(c -> { contents[(int) c.getArgument(0)] = c.getArgument(1); return null; }).when(inventory).setItem(anyInt(), any());
                return inventory;
            });
            module.onCommand(player, "bank", new String[]{"__menu"});
            assertEquals("Back", name(current.get().getItem(18))); assertNotNull(current.get().getItem(13));
            assertNull(current.get().getItem(22));
            bukkit.when(() -> Bukkit.getPlayer(id)).thenReturn(player);
            var portConstructor = Class.forName(ShotzokBankModule.class.getName() + "$TransferPort")
                    .getDeclaredConstructor(ShotzokBankModule.class);
            portConstructor.setAccessible(true);
            var port = (CashTransfers.Port) portConstructor.newInstance(module);
            assertTrue(port.ready(id), "the player's own Bank window lets a transfer run without closing it");
            click(module, player, view, 22); verify(module, never()).transfer(any(), any(), anyInt());
            assertEquals("Shop payments: Bank only", name(current.get().getItem(20)));
            click(module, player, view, 20);
            assertEquals("Shop payments: Cash only", name(current.get().getItem(20)));
            assertEquals("Auction payments: Bank only", name(current.get().getItem(24)));
            var settingsPlugin = mock(com.shotzok.settings.ShotzokSettingsPlugin.class);
            when(settingsPlugin.getConfig()).thenReturn(new org.bukkit.configuration.file.YamlConfiguration());
            var settingsService = mock(com.shotzok.settings.SettingsService.class);
            when(settingsService.get(player)).thenReturn(mock(com.shotzok.settings.PlayerSettings.class));
            var settings = new com.shotzok.settings.SettingsController(settingsPlugin, settingsService);
            assertEquals("Cash only", settings.state(player, "shop-funding", false));
            settings.toggle(player, "shop-funding");
            module.onCommand(player, "bank", new String[]{"__menu"});
            assertEquals("Shop payments: Cash, then bank", name(current.get().getItem(20)));
            assertEquals("Auction payments: Bank only", name(current.get().getItem(24)));
            click(module, player, view, 15); assertEquals("Cancel", name(current.get().getItem(4)));
            verify(player, times(1)).openInventory(any(Inventory.class)); // Bank -> Withdraw reuses the open window.
            assertEquals("$1000 Bill(s)", name(current.get().getItem(13)));
            assertEquals("Withdraw $1k", name(current.get().getItem(22)));
            assertEquals("+1", name(current.get().getItem(14))); assertEquals("+8", name(current.get().getItem(15)));
            assertEquals("+16", name(current.get().getItem(16))); assertEquals("+32", name(current.get().getItem(17)));
            assertNull(current.get().getItem(12)); assertNull(current.get().getItem(11));
            click(module, player, view, 15); // 1 + 8 = 9 bills, matching Money Shop's exact subtraction.
            assertEquals("Withdraw $9k", name(current.get().getItem(22))); assertEquals("-8", name(current.get().getItem(11)));
            click(module, player, view, 11);
            assertEquals("Withdraw $1k", name(current.get().getItem(22))); assertNull(current.get().getItem(11));
            click(module, player, view, 17); click(module, player, view, 17); // 33 + 32 caps at one stack.
            assertEquals("Withdraw $64k", name(current.get().getItem(22)));
            assertEquals(64, current.get().getItem(13).getAmount());
            for (int slot : List.of(14, 15, 16, 17)) assertNull(current.get().getItem(slot));
            click(module, player, view, 17); assertEquals("Withdraw $64k", name(current.get().getItem(22)));
            click(module, player, view, 9); assertEquals("Withdraw $32k", name(current.get().getItem(22)));
            click(module, player, view, 13); // Custom amount via the chest/private-chat fallback.
            assertEquals("Enter amount", name(current.get().getItem(13)));
            click(module, player, view, 13);
            var chat = mock(io.papermc.paper.event.player.AsyncChatEvent.class);
            when(chat.getPlayer()).thenReturn(player); when(chat.message()).thenReturn(Component.text("90k"));
            module.withdrawalChat(chat); verify(chat).setCancelled(true);
            assertEquals("Withdraw $32k", name(current.get().getItem(22))); // Too large: retain the earlier selection.
            verify(module, never()).transfer(any(), any(), anyInt()); // Selecting a value never moves money.
            click(module, player, view, 13); click(module, player, view, 13);
            when(chat.message()).thenReturn(Component.text("64k")); module.withdrawalChat(chat);
            assertEquals("Withdraw $64k", name(current.get().getItem(22)));
            click(module, player, view, 22); verify(module).transfer(player, CashPlan.Kind.WITHDRAW, 64);
            module.withdrawalChat(chat); verify(module, times(1)).transfer(any(), any(), anyInt()); // No callback replay.
            click(module, player, view, 4); assertEquals("Back", name(current.get().getItem(18)));
            click(module, player, view, 18); verify(player).performCommand("menu");
        }
    }
    private static void click(ShotzokBankModule module, Player player, InventoryView view, int slot) {
        var event = mock(InventoryClickEvent.class); when(event.getView()).thenReturn(view); when(event.getWhoClicked()).thenReturn(player);
        when(event.getRawSlot()).thenReturn(slot); when(event.isLeftClick()).thenReturn(true); module.click(event); verify(event).setCancelled(true);
    }
    private static String name(ItemStack item) { return PlainTextComponentSerializer.plainText().serialize(item.getItemMeta().displayName()); }
    private static void field(Object target, String name, Object value) throws Exception { var field = target.getClass().getDeclaredField(name); field.setAccessible(true); field.set(target, value); }
}
