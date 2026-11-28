package com.shotzok.modpanel;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import com.shotzok.modpanel.ModPanelHolder.PunishmentType;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import net.kyori.adventure.text.Component;
import org.bukkit.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.*;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

class ModPanelMenuTest {
    @BeforeAll static void bootstrap() { PaperRegistryTestBootstrap.install(); }
    @TempDir Path temp;

    @Test void renderedPlayerRemainsBoundWhenRosterChangesAndBackKeepsPage() throws Exception {
        try (Harness h = new Harness()) {
            for (int i = 0; i < 26; i++) h.player(String.format("Player%02d", i));
            h.menu.openPlayers(h.viewer, 1, "");
            UUID expected = h.players.get(21).getUniqueId();
            h.players.removeFirst();
            h.click(10);
            assertEquals(expected, h.holder().targetUuid());
            h.click(26);
            assertEquals(ModPanelHolder.Screen.PLAYERS, h.holder().screen());
            assertEquals(1, h.holder().page());
        }
    }

    @Test void disabledKickAndPermissionHiddenFreezeHaveNoClickableAction() throws Exception {
        try (Harness h = new Harness()) {
            Player target = h.player("Target");
            h.config.set("menus.actions.kick.enabled", false);
            when(h.viewer.hasPermission("shotzokcore.modpanel.freeze")).thenReturn(false);
            h.menu.openPlayerActions(h.viewer, target.getUniqueId());
            Inventory original = h.current.get();
            h.click(10); h.click(11);
            assertSame(original, h.current.get());
            assertNull(original.getItem(10)); assertNull(original.getItem(11));
            verify(h.module, never()).kick(any(), any());
            verify(h.module, never()).toggleFreeze(any(), any());
        }
    }

    @Test void kickRequiresConfirmationAndAConfirmationCanOnlyRunOnce() throws Exception {
        try (Harness h = new Harness()) {
            Player target = h.player("Target");
            h.menu.openPlayerActions(h.viewer, target.getUniqueId());
            h.click(10);
            verify(h.module, never()).kick(any(), any());
            ModPanelHolder confirmation = h.holder();
            h.click(15);
            confirmation.click(15);
            verify(h.module, times(1)).kick(h.viewer, target);
        }
    }

    @Test void dragAndShiftClicksNeverMoveItemsOrTriggerActions() throws Exception {
        try (Harness h = new Harness()) {
            Player target = h.player("Target");
            h.menu.openPlayerActions(h.viewer, target.getUniqueId());
            Inventory original = h.current.get();
            InventoryClickEvent shift = h.event(10, ClickType.SHIFT_LEFT);
            h.menu.onClick(shift);
            verify(shift).setCancelled(true);
            assertSame(original, h.current.get());
            InventoryDragEvent drag = mock(InventoryDragEvent.class);
            when(drag.getView()).thenReturn(h.view);
            h.menu.onDrag(drag);
            verify(drag).setCancelled(true);
        }
    }

    @Test void presetsPaginateAndConfirmationUsesTheDisplayedSelection() throws Exception {
        Path source = temp.resolve("templates.yml");
        StringBuilder yaml = new StringBuilder("ban-templates:\n");
        for (int i = 0; i < 20; i++) yaml.append("  Preset").append(i).append(": {reason: Reason ").append(i).append(", duration: 2 days}\n");
        Files.writeString(source, yaml + "mute-templates: {}\n");
        var templates = LiteBansTemplates.load(source);
        try (Harness h = new Harness()) {
            Player target = h.player("Target");
            when(h.module.templatesReady()).thenReturn(true);
            when(h.module.templates()).thenReturn(templates);
            when(h.module.canUsePreset(eq(h.viewer), any())).thenReturn(true);
            h.menu.openReasons(h.viewer, target.getUniqueId(), PunishmentType.BAN);
            h.click(50); h.click(10);
            assertEquals("Reason 14", h.holder().reason());
            h.click(15);
            UUID targetId = target.getUniqueId();
            verify(h.module).punish(eq(h.viewer), eq(targetId), argThat(c -> c.template().equals("Preset14") && c.revision().equals(templates.fingerprint())));
        }
    }

    @Test void changedPresetsRefuseAnAlreadyRenderedSelection() throws Exception {
        Path source = temp.resolve("templates.yml");
        Files.writeString(source, "ban-templates:\n  Test: {duration: 2 days}\nmute-templates: {}\n");
        try (Harness h = new Harness()) {
            var templates = LiteBansTemplates.load(source);
            Player target = h.player("Target");
            when(h.module.templates()).thenReturn(templates);
            when(h.module.templatesReady()).thenAnswer(call -> templates.unchanged());
            when(h.module.canUsePreset(any(), any())).thenReturn(true);
            h.menu.openReasons(h.viewer, target.getUniqueId(), PunishmentType.BAN);
            Files.writeString(source, "ban-templates: {}\nmute-templates: {}\n");
            h.click(10);
            assertEquals(ModPanelHolder.Screen.REASONS, h.holder().screen());
            verify(h.module).message(eq(h.viewer), eq("presets-unavailable"), anyMap());
            verify(h.module, never()).punish(any(), any(), any());
        }
    }

    @Test void emptyOwnerSlotsDoNotReappearAndExactOfflineSearchUsesKnownPlayer() throws Exception {
        try (Harness h = new Harness()) {
            Player target = h.player("Target");
            h.config.set("menus.players.player-slots", List.of());
            h.menu.openPlayers(h.viewer, 0, "");
            assertNull(h.current.get().getItem(10));
            assertTrue(h.menu.openExact(h.viewer, "target"));
            assertEquals(target.getUniqueId(), h.holder().targetUuid());
        }
    }

    @Test void helperPanelExcludesModActionsEvenForOperatorsAndSharesSafeNavigation() throws Exception {
        try (Harness h = new Harness(true)) {
            Player target = h.player(".Bedrock");
            h.menu.openPlayerActions(h.viewer, target.getUniqueId());
            assertTrue(h.holder().helper());
            assertNotNull(h.current.get().getItem(11));
            assertNotNull(h.current.get().getItem(15));
            assertNull(h.current.get().getItem(10));
            assertNull(h.current.get().getItem(12));
            assertNull(h.current.get().getItem(14));
            assertNull(h.current.get().getItem(16));
            h.click(15);
            ModPanelHolder confirm = h.holder();
            verify(h.module, never()).unmuteHelper(any(), any());
            h.click(15); confirm.click(15);
            verify(h.module, times(1)).unmuteHelper(h.viewer, target.getUniqueId());
            verify(h.module, never()).kick(any(), any());
            verify(h.module, never()).toggleFreeze(any(), any());
            verify(h.module, never()).openInventory(any(), any());
        }
    }

    @Test void helperClickIsNotConsumedByModListenerAndAccessRevocationClosesMenu() throws Exception {
        try (Harness h = new Harness(true)) {
            Player target = h.player("Target");
            h.menu.openPlayerActions(h.viewer, target.getUniqueId());
            new ModPanelMenu(h.module).onClick(h.event(15, ClickType.LEFT));
            assertEquals(ModPanelHolder.Screen.PLAYER_ACTIONS, h.holder().screen());
            when(h.module.canOpenHelper(h.viewer)).thenReturn(false);
            h.click(15);
            verify(h.viewer).closeInventory();
            verify(h.module, never()).unmuteHelper(any(), any());
        }
    }

    @Test void lateMuteStatusCannotOverwriteAnotherPlayerOrReopenClosedGui() throws Exception {
        try (Harness h = new Harness(true)) {
            Player first = h.player("First"), second = h.player("Second");
            var callbacks = new ArrayList<java.util.function.Consumer<MuteStatus>>();
            doAnswer(call -> { callbacks.add(call.getArgument(2)); return null; }).when(h.module).loadMuteStatus(any(), any(), any());
            h.menu.openPlayerActions(h.viewer, first.getUniqueId());
            Inventory old = h.current.get();
            h.menu.openPlayerActions(h.viewer, second.getUniqueId());
            Inventory current = h.current.get();
            clearInvocations(old, current, h.viewer);
            callbacks.getFirst().accept(MuteStatus.of(MuteStatus.State.CLEAR));
            verify(old, never()).setItem(anyInt(), any());
            verify(current, never()).setItem(anyInt(), any());
            callbacks.getLast().accept(MuteStatus.of(MuteStatus.State.CLEAR));
            verify(current).setItem(eq(13), any());
            h.current.set(mock(Inventory.class));
            callbacks.getLast().accept(MuteStatus.of(MuteStatus.State.CLEAR));
            verify(h.viewer, never()).openInventory(any(Inventory.class));
        }
    }

    @Test void helperPresetsNeedNoModPermissionAndNeverOfferCustomReasons() throws Exception {
        Path source = temp.resolve("helper.yml");
        Files.writeString(source, "ban-templates: {}\nmute-templates:\n  Spamming: {reason: Spamming, duration: 6h}\n  Hidden: {reason: Hidden, duration: 2d}\n");
        var templates = LiteBansTemplates.load(source);
        try (Harness h = new Harness(true)) {
            Player target = h.player("Target");
            when(h.viewer.hasPermission("shotzokcore.modpanel.use")).thenReturn(false);
            when(h.module.templatesReady()).thenReturn(true);
            when(h.module.templates()).thenReturn(templates);
            when(h.module.canUseHelperPreset(eq(h.viewer), any())).thenAnswer(c -> ((LiteBansTemplates.Preset)c.getArgument(1)).id().equals("Spamming"));
            h.menu.openReasons(h.viewer, target.getUniqueId(), PunishmentType.MUTE);
            assertNotNull(h.current.get().getItem(10));
            assertNull(h.current.get().getItem(11));
            assertNull(h.current.get().getItem(53));
            h.click(10); h.click(15);
            UUID id = target.getUniqueId();
            verify(h.module).punishHelper(eq(h.viewer), eq(id), argThat(c -> c.template().equals("Spamming")));
            verify(h.module, never()).punish(any(), any(), any());
        }
    }

    @Test void helperReportsReturnKeepsBrowserPageAndSearch() throws Exception {
        try (Harness h = new Harness(true)) {
            for (int i = 0; i < 26; i++) h.player("Player" + i);
            h.menu.openPlayers(h.viewer, 1, "Player");
            h.click(51);
            var back = org.mockito.ArgumentCaptor.forClass(Runnable.class);
            verify(h.module).openHelperReports(eq(h.viewer), back.capture(), any());
            back.getValue().run();
            assertEquals(1, h.holder().page());
            assertEquals("Player", h.holder().search());
        }
    }

    @Test void helperPanelNeitherListsNorOpensPlayersTheHelperCannotSee() throws Exception {
        try (Harness h = new Harness(true)) {
            Player visible = h.player("Visible");
            Player vanished = h.player("VanishedStaff");
            when(h.viewer.canSee(vanished)).thenReturn(false);
            h.menu.openPlayers(h.viewer, 0, "");
            ModPanelHolder list = h.holder();
            assertNotNull(h.current.get().getItem(10));
            assertNull(h.current.get().getItem(11));
            h.click(10);
            assertEquals(visible.getUniqueId(), h.holder().targetUuid());
            assertFalse(list == h.holder());
            assertFalse(h.menu.openExact(h.viewer, "VanishedStaff"));
            h.menu.openPlayerActions(h.viewer, vanished.getUniqueId());
            assertNotEquals(vanished.getUniqueId(), h.holder().targetUuid());
            verify(h.module).message(eq(h.viewer), eq("player-not-found"), anyMap());
        }
    }

    @Test void moderatorPanelKeepsListingVanishedStaff() throws Exception {
        try (Harness h = new Harness()) {
            Player vanished = h.player("VanishedStaff");
            when(h.viewer.canSee(vanished)).thenReturn(false);
            assertTrue(h.menu.openExact(h.viewer, "VanishedStaff"));
            assertEquals(vanished.getUniqueId(), h.holder().targetUuid());
        }
    }

    private static class Harness implements AutoCloseable {
        final ShotzokModPanelPlugin module = mock(ShotzokModPanelPlugin.class);
        final ModPanelMenu menu;
        final YamlConfiguration config;
        final Player viewer = mock(Player.class);
        final InventoryView view = mock(InventoryView.class);
        final AtomicReference<Inventory> current = new AtomicReference<>();
        final List<Player> players = new ArrayList<>();
        final Map<UUID, Player> known = new HashMap<>();
        final MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
        final MockedConstruction<ItemStack> items;
        Harness() throws Exception { this(false); }
        Harness(boolean helper) throws Exception {
            menu = new ModPanelMenu(module, helper);
            try (var reader = new InputStreamReader(getClass().getResourceAsStream("/mod-panel.yml"), StandardCharsets.UTF_8)) {
                config = YamlConfiguration.loadConfiguration(reader);
            }
            when(module.getConfig()).thenReturn(config);
            when(module.helperConfig()).thenReturn(config.getConfigurationSection("helper-panel"));
            when(module.canOpenHelper(viewer)).thenReturn(true);
            when(module.canUnmute(viewer)).thenReturn(true);
            when(viewer.isOnline()).thenReturn(true);
            when(viewer.getUniqueId()).thenReturn(UUID.randomUUID());
            when(viewer.hasPermission(anyString())).thenReturn(true);
            when(viewer.canSee(any(Player.class))).thenReturn(true);
            when(viewer.getOpenInventory()).thenReturn(view);
            when(view.getTopInventory()).thenAnswer(c -> current.get());
            when(viewer.openInventory(any(Inventory.class))).thenAnswer(c -> { current.set(c.getArgument(0)); return view; });
            items = mockConstruction(ItemStack.class, (stack, context) -> {
                ItemMeta meta = mock(ItemMeta.class);
                when(stack.getItemMeta()).thenReturn(meta);
                when(stack.getType()).thenReturn((Material)context.arguments().getFirst());
            });
            bukkit.when(Bukkit::getOnlinePlayers).thenAnswer(c -> List.copyOf(players));
            bukkit.when(Bukkit::getOfflinePlayers).thenAnswer(c -> known.values().toArray(OfflinePlayer[]::new));
            bukkit.when(() -> Bukkit.getOfflinePlayer(any(UUID.class))).thenAnswer(c -> known.get(c.getArgument(0)));
            bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenAnswer(c -> known.get(c.getArgument(0)));
            bukkit.when(() -> Bukkit.createInventory(any(InventoryHolder.class), anyInt(), any(Component.class))).thenAnswer(c -> {
                Inventory inv = mock(Inventory.class); Map<Integer,ItemStack> content = new HashMap<>();
                when(inv.getHolder()).thenReturn(c.getArgument(0)); when(inv.getSize()).thenReturn(c.getArgument(1));
                doAnswer(set -> { content.put(set.getArgument(0),set.getArgument(1)); return null; }).when(inv).setItem(anyInt(),any());
                when(inv.getItem(anyInt())).thenAnswer(get -> content.get(get.getArgument(0))); return inv;
            });
        }
        Player player(String name) {
            Player p = mock(Player.class); UUID id=UUID.randomUUID();
            when(p.getUniqueId()).thenReturn(id); when(p.getName()).thenReturn(name);
            when(p.getPlayer()).thenReturn(p); when(p.isOnline()).thenReturn(true);
            World world = mock(World.class); when(world.getName()).thenReturn("world");
            when(p.getWorld()).thenReturn(world); when(p.getLocation()).thenReturn(new Location(world,0,64,0));
            players.add(p); known.put(id,p); return p;
        }
        ModPanelHolder holder() { return (ModPanelHolder)current.get().getHolder(); }
        InventoryClickEvent event(int slot, ClickType click) {
            InventoryClickEvent event=mock(InventoryClickEvent.class);
            when(event.getView()).thenReturn(view); when(event.getWhoClicked()).thenReturn(viewer);
            when(event.getRawSlot()).thenReturn(slot); when(event.getClick()).thenReturn(click); return event;
        }
        void click(int slot) { menu.onClick(event(slot,ClickType.LEFT)); }
        public void close() { items.close(); bukkit.close(); }
    }
}
