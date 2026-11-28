package com.shotzok.keyshop;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.ui.EconomyUiOrigin;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.util.ArrayDeque;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class KeyShopNavigationTest {
    @BeforeAll static void bootstrap() { PaperRegistryTestBootstrap.install(); }

    @ParameterizedTest
    @EnumSource(value = EconomyUiOrigin.class, names = {"DIRECT", "MAIN_MENU", "SHOP_HUB"})
    void rootBackAndInternalNavigationRetainEntryOrigin(EconomyUiOrigin origin) {
        try (Fixture f = new Fixture()) {
            f.menu.openMain(f.player, origin);
            assertEquals(origin != EconomyUiOrigin.DIRECT, f.current.getItem(22) != null);
            f.click(10); // Colors
            assertEquals(KeyShopHolder.Screen.COLORS, f.holder().screen());
            assertEquals(origin, f.holder().origin());
            assertNotNull(f.current.getItem(49));
            f.click(10); // Product -> confirmation
            assertEquals(KeyShopHolder.Screen.CONFIRM, f.holder().screen());
            assertEquals(origin, f.holder().origin());
            f.click(15); // Cancel
            assertEquals(KeyShopHolder.Screen.COLORS, f.holder().screen());
            assertEquals(origin, f.holder().origin());
            f.click(49);
            assertEquals(KeyShopHolder.Screen.MAIN, f.holder().screen());
            assertEquals(origin != EconomyUiOrigin.DIRECT, f.current.getItem(22) != null);
            f.click(13); // Featured
            assertEquals(KeyShopHolder.Screen.FEATURED, f.holder().screen());
            assertEquals(origin, f.holder().origin());
            f.click(49);
            f.click(22); // Root Back (or forged hidden click)
            verify(f.core, times(origin == EconomyUiOrigin.SHOP_HUB ? 1 : 0)).openShopHub(f.player);
            verify(f.plugin, times(origin == EconomyUiOrigin.MAIN_MENU ? 1 : 0)).openMainMenu(f.player);
            assertTrue(f.tasks.isEmpty(), "Programmatic transitions must not schedule Escape returns");
        }
    }

    @ParameterizedTest
    @EnumSource(KeyShopHolder.Screen.class)
    void escapeFromEveryShopScreenReturnsToHub(KeyShopHolder.Screen screen) {
        try (Fixture f = new Fixture()) {
            f.current = f.inventory(new KeyShopHolder(screen, EconomyUiOrigin.SHOP_HUB), 27);
            f.escape();
            assertEquals(1, f.tasks.size());
            f.tasks.remove().run();
            verify(f.core).openShopHub(f.player);
            verify(f.plugin, never()).openMainMenu(any());
        }
    }

    @ParameterizedTest
    @EnumSource(value = EconomyUiOrigin.class, names = {"DIRECT", "MAIN_MENU"})
    void directEscapeClosesAndLegacyMenuOriginStillReturnsToMenu(EconomyUiOrigin origin) {
        try (Fixture f = new Fixture()) {
            f.menu.openMain(f.player, origin);
            f.escape();
            if (origin == EconomyUiOrigin.MAIN_MENU) f.tasks.remove().run();
            assertTrue(f.tasks.isEmpty());
            verify(f.plugin, times(origin == EconomyUiOrigin.MAIN_MENU ? 1 : 0)).openMainMenu(f.player);
            verify(f.core, never()).openShopHub(any());
        }
    }

    @Test void purchaseRefreshCannotUndoEscape() {
        try (Fixture f = new Fixture()) {
            f.menu.openMain(f.player, EconomyUiOrigin.SHOP_HUB);
            f.click(10);
            f.click(10);
            assertEquals(KeyShopHolder.Screen.CONFIRM, f.holder().screen());
            when(f.service.buyOrEquip(eq(f.player), any())).thenReturn(KeyShopService.PurchaseResult.PURCHASED);
            f.click(11); // Schedules purchase refresh
            f.escape(); // Schedules hub return after refresh
            assertEquals(2, f.tasks.size());
            f.tasks.remove().run();
            assertEquals(InventoryType.CRAFTING, f.current.getType());
            f.tasks.remove().run();
            verify(f.core).openShopHub(f.player);
        }
    }

    @Test void doubleClickingConfirmBuysExactlyOnce() {
        try (Fixture f = new Fixture()) {
            f.menu.openMain(f.player, EconomyUiOrigin.DIRECT);
            f.click(10);
            f.click(10);
            assertEquals(KeyShopHolder.Screen.CONFIRM, f.holder().screen());
            when(f.service.buyOrEquip(eq(f.player), any())).thenReturn(KeyShopService.PurchaseResult.PURCHASED);
            // A double-click arrives as LEFT then DOUBLE_CLICK, both before
            // the next-tick refresh replaces the confirm screen.
            f.click(11, ClickType.LEFT);
            f.click(11, ClickType.DOUBLE_CLICK);
            f.click(11, ClickType.RIGHT);
            assertEquals(KeyShopHolder.Screen.CONFIRM, f.holder().screen());
            verify(f.service, times(1)).buyOrEquip(eq(f.player), any());
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClickType.class, names = {"SHIFT_LEFT", "SHIFT_RIGHT", "DOUBLE_CLICK",
            "NUMBER_KEY", "DROP", "CONTROL_DROP", "MIDDLE", "SWAP_OFFHAND"})
    void onlyAPlainClickConfirmsAPurchase(ClickType type) {
        try (Fixture f = new Fixture()) {
            f.menu.openMain(f.player, EconomyUiOrigin.DIRECT);
            f.click(10);
            f.click(10);
            f.click(11, type);
            verify(f.service, never()).buyOrEquip(any(), any());
        }
    }

    @Test void doubleClickWithoutConfirmBuysExactlyOnce() {
        try (Fixture f = new Fixture(false)) {
            f.menu.openMain(f.player, EconomyUiOrigin.DIRECT);
            f.click(10);
            assertEquals(KeyShopHolder.Screen.COLORS, f.holder().screen());
            when(f.service.buyOrEquip(eq(f.player), any())).thenReturn(KeyShopService.PurchaseResult.PURCHASED);
            // LEFT, DOUBLE_CLICK and a fast repeat LEFT all land before the
            // next-tick refresh; only the first may buy.
            f.click(10, ClickType.LEFT);
            f.click(10, ClickType.DOUBLE_CLICK);
            f.click(10, ClickType.LEFT);
            verify(f.service, times(1)).buyOrEquip(eq(f.player), any());
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClickType.class, names = {"DOUBLE_CLICK", "NUMBER_KEY", "DROP",
            "CONTROL_DROP", "MIDDLE", "SWAP_OFFHAND", "CREATIVE", "WINDOW_BORDER_LEFT"})
    void nonActionClicksNeitherBuyNorNavigate(ClickType type) {
        try (Fixture f = new Fixture(false)) {
            f.menu.openMain(f.player, EconomyUiOrigin.DIRECT);
            f.click(10, type);
            assertEquals(KeyShopHolder.Screen.MAIN, f.holder().screen());
            f.click(10);
            f.click(10, type);
            verify(f.service, never()).buyOrEquip(any(), any());
        }
    }

    @ParameterizedTest
    @EnumSource(value = ClickType.class, names = {"LEFT", "RIGHT", "SHIFT_LEFT", "SHIFT_RIGHT"})
    void plainAndShiftClicksAreActions(ClickType type) {
        assertTrue(KeyShopMenu.actionable(type));
    }

    @Test void shutdownCancelsPendingEscapeReturn() {
        try (Fixture f = new Fixture()) {
            f.menu.openMain(f.player, EconomyUiOrigin.SHOP_HUB);
            f.escape();
            f.menu.disable();
            f.tasks.remove().run();
            verify(f.core, never()).openShopHub(any());
        }
    }

    private static final class Fixture implements AutoCloseable {
        final ShotzokCorePlugin core = mock(ShotzokCorePlugin.class);
        final ShotzokKeyShopPlugin plugin = mock(ShotzokKeyShopPlugin.class);
        final KeyShopService service = mock(KeyShopService.class);
        final Player player = mock(Player.class);
        final InventoryView view = mock(InventoryView.class);
        final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        final org.mockito.MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
        final org.mockito.MockedConstruction<ItemStack> items;
        final KeyShopMenu menu;
        Inventory current;

        Fixture() {
            this(true);
        }

        Fixture(boolean confirm) {
            items = mockConstruction(ItemStack.class, (item, context) -> {
                when(item.getType()).thenReturn((Material) context.arguments().getFirst());
                when(item.getItemMeta()).thenReturn(mock(ItemMeta.class));
            });
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.set("main-menu.filler.enabled", false);
            yaml.set("category-menu.filler.enabled", false);
            yaml.set("confirm.filler.enabled", false);
            yaml.set("confirm.enabled", confirm);
            yaml.set("colors.test.name", "Test");
            yaml.set("colors.test.material", "PINK_DYE");
            yaml.set("colors.test.price", 1);
            yaml.set("colors.test.slot", 10);
            yaml.set("colors.test.featured", true);
            when(plugin.bukkitPlugin()).thenReturn(core);
            when(plugin.rawConfig()).thenReturn(yaml);
            when(core.isEnabled()).thenReturn(true);
            when(player.isOnline()).thenReturn(true);
            when(player.getUniqueId()).thenReturn(UUID.randomUUID());
            when(player.getOpenInventory()).thenReturn(view);
            when(view.getTopInventory()).thenAnswer(call -> current);
            when(service.balance(player)).thenReturn(100D);
            menu = new KeyShopMenu(plugin, new KeyShopConfig(yaml), service);
            when(player.openInventory(any(Inventory.class))).thenAnswer(call -> {
                if (current != null) menu.onClose(closeEvent(InventoryCloseEvent.Reason.OPEN_NEW));
                current = call.getArgument(0);
                return view;
            });
            bukkit.when(() -> Bukkit.createInventory(any(InventoryHolder.class), anyInt(), any(Component.class)))
                    .thenAnswer(call -> inventory(call.getArgument(0), call.getArgument(1)));
            BukkitScheduler scheduler = mock(BukkitScheduler.class);
            bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
            when(scheduler.runTask(eq(core), any(Runnable.class)))
                    .thenAnswer(call -> { tasks.add(call.getArgument(1)); return null; });
        }

        Inventory inventory(InventoryHolder holder, int size) {
            Inventory inventory = mock(Inventory.class);
            ItemStack[] slots = new ItemStack[size];
            when(inventory.getSize()).thenReturn(size);
            when(inventory.getHolder()).thenReturn(holder);
            when(inventory.getHolder(false)).thenReturn(holder);
            when(inventory.getType()).thenReturn(InventoryType.CHEST);
            when(inventory.getItem(anyInt())).thenAnswer(call -> slots[(int) call.getArgument(0)]);
            doAnswer(call -> { slots[(int) call.getArgument(0)] = call.getArgument(1); return null; })
                    .when(inventory).setItem(anyInt(), any(ItemStack.class));
            return inventory;
        }

        KeyShopHolder holder() { return (KeyShopHolder) current.getHolder(); }

        void click(int slot) {
            click(slot, ClickType.LEFT);
        }

        void click(int slot, ClickType type) {
            InventoryClickEvent event = mock(InventoryClickEvent.class);
            when(event.getWhoClicked()).thenReturn(player);
            when(event.getView()).thenReturn(view);
            when(event.getRawSlot()).thenReturn(slot);
            when(event.getClick()).thenReturn(type);
            when(event.isRightClick()).thenReturn(type.isRightClick());
            menu.onClick(event);
            verify(event).setCancelled(true);
        }

        InventoryCloseEvent closeEvent(InventoryCloseEvent.Reason reason) {
            InventoryCloseEvent event = mock(InventoryCloseEvent.class);
            when(event.getPlayer()).thenReturn(player);
            when(event.getView()).thenReturn(view);
            when(event.getInventory()).thenReturn(current);
            when(event.getReason()).thenReturn(reason);
            return event;
        }

        void escape() {
            menu.onClose(closeEvent(InventoryCloseEvent.Reason.PLAYER));
            current = mock(Inventory.class);
            when(current.getType()).thenReturn(InventoryType.CRAFTING);
        }

        @Override public void close() { items.close(); bukkit.close(); }
    }
}
