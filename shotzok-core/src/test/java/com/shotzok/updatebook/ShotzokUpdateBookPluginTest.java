package com.shotzok.updatebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;
import net.kyori.adventure.inventory.Book;
import net.kyori.adventure.text.Component;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.InventoryView;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ShotzokUpdateBookPluginTest {
    @TempDir
    Path dataFolder;

    private ShotzokCorePlugin plugin;
    private final List<Scheduled> scheduled = new ArrayList<>();

    private record Scheduled(Runnable task, long delay, BukkitTask handle) {
    }

    @BeforeAll
    static void bootstrap() {
        PaperRegistryTestBootstrap.install();
    }

    @BeforeEach
    void setUp() throws Exception {
        plugin = mock(ShotzokCorePlugin.class);
        when(plugin.getDataFolder()).thenReturn(dataFolder.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(plugin.getResource("update-book.yml")).thenAnswer(invocation ->
                new ByteArrayInputStream(UpdateBookSettingsTest.shippedRaw()
                        .getBytes(StandardCharsets.UTF_8)));
        Server server = mock(Server.class);
        BukkitScheduler scheduler = mock(BukkitScheduler.class);
        when(server.getScheduler()).thenReturn(scheduler);
        when(server.getPluginManager()).thenReturn(mock(PluginManager.class));
        when(plugin.getServer()).thenReturn(server);
        when(scheduler.runTaskLater(any(Plugin.class), any(Runnable.class), anyLong()))
                .thenAnswer(invocation -> {
                    BukkitTask handle = mock(BukkitTask.class);
                    scheduled.add(new Scheduled(
                            invocation.getArgument(1), invocation.getArgument(2), handle));
                    return handle;
                });
        when(scheduler.runTaskAsynchronously(any(Plugin.class), any(Runnable.class)))
                .thenAnswer(invocation -> {
                    ((Runnable) invocation.getArgument(1)).run();
                    return mock(BukkitTask.class);
                });
        when(plugin.isEventWorld(anyString())).thenReturn(false);
    }

    @Test
    void aReturningPlayerGetsTheBookOnceAfterTheDelay() throws Exception {
        ShotzokUpdateBookPlugin module = enabledModule();
        Player player = player(true);

        module.onJoin(join(player));
        assertEquals(1, scheduled.size());
        assertEquals(40L, scheduled.getFirst().delay());
        verify(player, never()).openBook(any(Book.class));

        runScheduled();
        verify(player).openBook(any(Book.class));

        module.onJoin(join(player));
        assertTrue(scheduled.isEmpty(), "the same edition is not shown twice");
        assertTrue(Files.readString(dataFolder.resolve("data/update-book-seen.yml"))
                .contains(player.getUniqueId().toString()));
    }

    @Test
    void leavingDuringTheDelayShowsNothingAndRecordsNothing() throws Exception {
        ShotzokUpdateBookPlugin module = enabledModule();
        Player player = player(true);
        module.onJoin(join(player));
        when(player.isOnline()).thenReturn(false);

        runScheduled();
        verify(player, never()).openBook(any(Book.class));

        when(player.isOnline()).thenReturn(true);
        module.onJoin(join(player));
        assertEquals(1, scheduled.size(), "the next join tries again");
    }

    @Test
    void quittingCancelsThePendingOpen() throws Exception {
        ShotzokUpdateBookPlugin module = enabledModule();
        Player player = player(true);
        module.onJoin(join(player));
        BukkitTask handle = scheduled.getFirst().handle();

        module.onQuit(new PlayerQuitEvent(player, Component.empty(),
                PlayerQuitEvent.QuitReason.DISCONNECTED));

        verify(handle).cancel();
    }

    @Test
    void playersInAnEventWorldAreSkippedUntilTheyJoinNormally() throws Exception {
        ShotzokUpdateBookPlugin module = enabledModule();
        Player player = player(true);
        when(plugin.isEventWorld("world")).thenReturn(true);

        module.onJoin(join(player));
        assertTrue(scheduled.isEmpty());

        when(plugin.isEventWorld("world")).thenReturn(false);
        module.onJoin(join(player));
        assertEquals(1, scheduled.size());
    }

    @Test
    void enteringAnEventDuringTheDelaySkipsWithoutRecording() throws Exception {
        ShotzokUpdateBookPlugin module = enabledModule();
        Player player = player(true);
        module.onJoin(join(player));
        when(plugin.hasEventInventory(player.getUniqueId())).thenReturn(true);

        runScheduled();
        verify(player, never()).openBook(any(Book.class));

        when(plugin.hasEventInventory(player.getUniqueId())).thenReturn(false);
        module.onJoin(join(player));
        assertEquals(1, scheduled.size());
    }

    @Test
    void bedrockPlayersReceiveTheChatFallbackInsteadOfTheBook() throws Exception {
        ShotzokUpdateBookPlugin module = enabledModule();
        Player player = player(true);
        when(plugin.isBedrockClient(player)).thenReturn(true);

        module.onJoin(join(player));
        runScheduled();

        verify(player, never()).openBook(any(Book.class));
        // Header, both pages (6 + 8 lines) with a separator between them, and the footer.
        verify(player, times(17)).sendMessage(any(Component.class));
        module.onJoin(join(player));
        assertTrue(scheduled.isEmpty(), "the chat fallback counts as read");
    }

    @Test
    void brandNewPlayersSkipTheEditionAndItCountsAsRead() throws Exception {
        ShotzokUpdateBookPlugin module = enabledModule();
        Player player = player(false);

        module.onJoin(join(player));
        assertTrue(scheduled.isEmpty());

        when(player.hasPlayedBefore()).thenReturn(true);
        module.onJoin(join(player));
        assertTrue(scheduled.isEmpty());
    }

    @Test
    void anOpenMenuDefersTheBookInsteadOfClosingIt() throws Exception {
        ShotzokUpdateBookPlugin module = enabledModule();
        Player player = player(true);
        InventoryView chest = mock(InventoryView.class);
        when(chest.getType()).thenReturn(InventoryType.CHEST);
        module.onJoin(join(player));
        when(player.getOpenInventory()).thenReturn(chest);

        runScheduled();
        verify(player, never()).openBook(any(Book.class));
        assertEquals(1, scheduled.size());
        assertEquals(60L, scheduled.getFirst().delay());

        InventoryView own = mock(InventoryView.class);
        when(own.getType()).thenReturn(InventoryType.CRAFTING);
        when(player.getOpenInventory()).thenReturn(own);
        runScheduled();
        verify(player).openBook(any(Book.class));
    }

    @Test
    void disabledBookStillPreviewsForAdminsButNotForPlayers() throws Exception {
        ShotzokUpdateBookPlugin module = new ShotzokUpdateBookPlugin(plugin);
        module.onEnable();
        Player player = player(true);
        when(player.hasPermission(ShotzokUpdateBookPlugin.USE_PERMISSION)).thenReturn(true);

        module.onJoin(join(player));
        assertTrue(scheduled.isEmpty());

        module.onCommand(player, new String[0]);
        verify(player, never()).openBook(any(Book.class));
        verify(player).sendMessage(any(Component.class));

        when(player.hasPermission(ShotzokUpdateBookPlugin.ADMIN_PERMISSION)).thenReturn(true);
        module.onCommand(player, new String[] {"preview"});
        verify(player).openBook(any(Book.class));
    }

    @Test
    void whatsNewReopensTheBookAndPreviewNeedsAdmin() throws Exception {
        ShotzokUpdateBookPlugin module = enabledModule();
        Player player = player(true);
        when(player.hasPermission(ShotzokUpdateBookPlugin.USE_PERMISSION)).thenReturn(true);

        module.onCommand(player, new String[] {"preview"});
        verify(player, never()).openBook(any(Book.class));

        module.onCommand(player, new String[0]);
        verify(player).openBook(any(Book.class));
        module.onJoin(join(player));
        assertTrue(scheduled.isEmpty(), "reading it through /whatsnew counts as read");
    }

    @Test
    void reloadKeepsTheLastGoodBookWhenTheFileBreaks() throws Exception {
        ShotzokUpdateBookPlugin module = enabledModule();
        Player admin = player(true);
        when(admin.hasPermission(anyString())).thenReturn(true);
        Files.writeString(dataFolder.resolve("update-book.yml"),
                UpdateBookSettingsTest.shippedRaw()
                        .replace("enabled: false", "enabled: true")
                        .replace("show-mode: ONCE_PER_EDITION", "show-mode: SOMETIMES"));

        module.onCommand(admin, new String[] {"reload"});

        verify(admin, atLeast(1)).sendMessage(any(Component.class));
        module.onCommand(admin, new String[0]);
        verify(admin).openBook(any(Book.class));
    }

    @Test
    void adminTabCompletionOffersOnlyAdminSubcommands() throws Exception {
        ShotzokUpdateBookPlugin module = enabledModule();
        Player player = player(true);

        assertEquals(List.of(), module.onTabComplete(player, new String[] {""}));
        when(player.hasPermission(UpdateBookReviews.REVIEW_PERMISSION)).thenReturn(true);
        assertEquals(List.of("review"), module.onTabComplete(player, new String[] {""}));
        when(player.hasPermission(ShotzokUpdateBookPlugin.ADMIN_PERMISSION)).thenReturn(true);
        assertEquals(List.of("review", "preview", "reload", "reviews"),
                module.onTabComplete(player, new String[] {""}));
        assertEquals(List.of("review", "reload", "reviews"),
                module.onTabComplete(player, new String[] {"re"}));
    }

    private ShotzokUpdateBookPlugin enabledModule() throws Exception {
        Files.writeString(dataFolder.resolve("update-book.yml"),
                UpdateBookSettingsTest.shippedRaw().replace("enabled: false", "enabled: true"));
        ShotzokUpdateBookPlugin module = new ShotzokUpdateBookPlugin(plugin);
        module.onEnable();
        return module;
    }

    private void runScheduled() {
        List<Scheduled> due = List.copyOf(scheduled);
        scheduled.clear();
        due.forEach(entry -> entry.task().run());
    }

    private static PlayerJoinEvent join(Player player) {
        return new PlayerJoinEvent(player, Component.empty());
    }

    private static Player player(boolean playedBefore) {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getName()).thenReturn("Steve");
        when(player.isOnline()).thenReturn(true);
        when(player.hasPlayedBefore()).thenReturn(playedBefore);
        World world = mock(World.class);
        when(world.getName()).thenReturn("world");
        when(player.getWorld()).thenReturn(world);
        InventoryView own = mock(InventoryView.class);
        when(own.getType()).thenReturn(InventoryType.CRAFTING);
        when(player.getOpenInventory()).thenReturn(own);
        return player;
    }
}
