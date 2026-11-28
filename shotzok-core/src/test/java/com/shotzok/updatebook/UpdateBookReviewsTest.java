package com.shotzok.updatebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import io.papermc.paper.chat.ChatRenderer;
import io.papermc.paper.event.player.AsyncChatEvent;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;
import net.kyori.adventure.chat.SignedMessage;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The chat fallback used by Bedrock players and clients without dialogs. */
class UpdateBookReviewsTest {
    @TempDir
    Path dataFolder;

    private ShotzokCorePlugin plugin;
    private final List<Runnable> delayed = new ArrayList<>();
    private ShotzokUpdateBookPlugin module;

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
                    delayed.add(invocation.getArgument(1));
                    return mock(BukkitTask.class);
                });
        when(scheduler.runTask(any(Plugin.class), any(Runnable.class)))
                .thenAnswer(invocation -> {
                    ((Runnable) invocation.getArgument(1)).run();
                    return mock(BukkitTask.class);
                });
        when(scheduler.runTaskAsynchronously(any(Plugin.class), any(Runnable.class)))
                .thenAnswer(invocation -> {
                    ((Runnable) invocation.getArgument(1)).run();
                    return mock(BukkitTask.class);
                });
        when(plugin.isEventWorld(anyString())).thenReturn(false);
        when(plugin.shouldUseDialog(any(Player.class))).thenReturn(false);

        Files.writeString(dataFolder.resolve("update-book.yml"),
                UpdateBookSettingsTest.shippedRaw().replace("enabled: false", "enabled: true"));
        module = new ShotzokUpdateBookPlugin(plugin);
        module.onEnable();
    }

    @Test
    void aChatReviewIsSavedWithItsRatingAndNeverReachesPublicChat() throws Exception {
        Player player = player();
        module.onCommand(player, new String[] {"review"});
        assertEquals(1, delayed.size(), "the prompt has a timeout");

        AsyncChatEvent chat = chat(player, "4: Loved the new &acash bills!");
        reviews().onChat(chat);

        assertTrue(chat.isCancelled(), "the review is not broadcast");
        List<UpdateReview> saved = module.undeliveredReviews(10);
        assertEquals(1, saved.size());
        UpdateReview review = saved.getFirst();
        assertEquals(4, review.rating());
        assertEquals("Loved the new cash bills!", review.text());
        assertEquals("2026-09-27", review.edition());
        assertEquals(player.getUniqueId(), review.playerId());
        assertFalse(review.delivered());
        assertTrue(Files.exists(dataFolder.resolve("data/update-reviews/" + review.id() + ".yml")));

        // One review per edition by default, and no prompt is armed for the refusal.
        module.onCommand(player, new String[] {"review"});
        AsyncChatEvent next = chat(player, "5: again and again");
        reviews().onChat(next);
        assertFalse(next.isCancelled());
        assertEquals(1, module.undeliveredReviews(10).size());
    }

    @Test
    void aLineAnotherPromptAlreadyConsumedIsNeverTakenAsAReview() throws Exception {
        Player player = player();
        module.onCommand(player, new String[] {"review"});

        AsyncChatEvent adminKey = chat(player, "super secret admin key");
        adminKey.setCancelled(true);
        reviews().onChat(adminKey);
        assertTrue(module.undeliveredReviews(10).isEmpty());

        AsyncChatEvent ordinary = chat(player, "just chatting with friends");
        reviews().onChat(ordinary);
        assertFalse(ordinary.isCancelled(), "the dropped prompt does not capture the next line");
        assertTrue(module.undeliveredReviews(10).isEmpty());
    }

    @Test
    void cancelTooShortTimeoutAndQuitSaveNothing() throws Exception {
        Player player = player();
        module.onCommand(player, new String[] {"review"});
        reviews().onChat(chat(player, "cancel"));
        assertTrue(module.undeliveredReviews(10).isEmpty());

        module.onCommand(player, new String[] {"review"});
        AsyncChatEvent tooShort = chat(player, "meh");
        reviews().onChat(tooShort);
        assertTrue(tooShort.isCancelled());
        assertTrue(module.undeliveredReviews(10).isEmpty());
        // Too short re-arms the prompt so the player can try again.
        reviews().onChat(chat(player, "Actually this update is really good"));
        assertEquals(1, module.undeliveredReviews(10).size());
        assertEquals(0, module.undeliveredReviews(10).getFirst().rating());

        Player other = player();
        delayed.clear();
        module.onCommand(other, new String[] {"review"});
        delayed.forEach(Runnable::run);
        AsyncChatEvent afterTimeout = chat(other, "a line after the prompt expired");
        reviews().onChat(afterTimeout);
        assertFalse(afterTimeout.isCancelled());

        module.onCommand(other, new String[] {"review"});
        reviews().onQuit(new PlayerQuitEvent(other, Component.empty(),
                PlayerQuitEvent.QuitReason.DISCONNECTED));
        AsyncChatEvent afterQuit = chat(other, "a line after rejoining the server");
        reviews().onChat(afterQuit);
        assertFalse(afterQuit.isCancelled());
        assertEquals(1, module.undeliveredReviews(10).size());
    }

    @Test
    void reviewsNeedPermissionAndAnEnabledBook() throws Exception {
        Player player = player();
        when(player.hasPermission(UpdateBookReviews.REVIEW_PERMISSION)).thenReturn(false);
        module.onCommand(player, new String[] {"review"});
        assertTrue(delayed.isEmpty());

        Files.writeString(dataFolder.resolve("update-book.yml"),
                UpdateBookSettingsTest.shippedRaw());
        Player admin = player();
        when(admin.hasPermission(anyString())).thenReturn(true);
        module.onCommand(admin, new String[] {"reload"});
        module.onCommand(admin, new String[] {"review"});
        assertTrue(delayed.isEmpty(), "no prompt while the book is disabled");
    }

    @Test
    void staffListReviewsInChatAndPlayersCannot() throws Exception {
        Player player = player();
        module.onCommand(player, new String[] {"review"});
        reviews().onChat(chat(player, "5: The best update so far, thank you!"));

        Player viewer = player();
        module.onCommand(viewer, new String[] {"reviews"});
        verify(viewer, atLeastOnce()).sendMessage(any(Component.class));

        Player admin = player();
        when(admin.hasPermission(ShotzokUpdateBookPlugin.ADMIN_PERMISSION)).thenReturn(true);
        List<Component> lines = new ArrayList<>();
        org.mockito.Mockito.doAnswer(invocation -> lines.add(invocation.getArgument(0)))
                .when(admin).sendMessage(any(Component.class));
        module.onCommand(admin, new String[] {"reviews", "1"});
        assertEquals(2, lines.size(), "header and one entry");
        String entry = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
                .plainText().serialize(lines.get(1));
        assertTrue(entry.contains("Steve"), entry);
        assertTrue(entry.contains("★★★★★"), entry);
        assertTrue(entry.contains("The best update so far"), entry);
        verify(admin, never()).openBook(any(net.kyori.adventure.inventory.Book.class));
    }

    @Test
    void linksAndInvitesAreRefusedAndThePromptIsArmedAgain() throws Exception {
        Player player = player();
        List<String> said = capture(player);
        module.onCommand(player, new String[] {"review"});
        AsyncChatEvent invite = chat(player, "5: great update, join discord.gg/freestuff now");
        reviews().onChat(invite);
        assertTrue(invite.isCancelled(), "never broadcast either");
        assertTrue(module.undeliveredReviews(10).isEmpty());
        assertTrue(said.stream().anyMatch(line -> line.contains("links or Discord invites")), said.toString());

        reviews().onChat(chat(player, "4: see https://example.org for my base"));
        assertTrue(module.undeliveredReviews(10).isEmpty());
        reviews().onChat(chat(player, "4: a genuinely lovely update, thanks"));
        assertEquals(1, module.undeliveredReviews(10).size(), "the prompt stayed armed");
    }

    @Test
    void mutedPlayersCannotReview() throws Exception {
        com.shotzok.modpanel.ShotzokModPanelPlugin modPanel =
                mock(com.shotzok.modpanel.ShotzokModPanelPlugin.class);
        when(plugin.modPanel()).thenReturn(modPanel);
        java.util.concurrent.atomic.AtomicReference<com.shotzok.modpanel.MuteStatus.State> mute =
                new java.util.concurrent.atomic.AtomicReference<>(com.shotzok.modpanel.MuteStatus.State.ACTIVE);
        org.mockito.Mockito.doAnswer(invocation -> {
            java.util.function.Consumer<com.shotzok.modpanel.MuteStatus> callback = invocation.getArgument(1);
            callback.accept(com.shotzok.modpanel.MuteStatus.of(mute.get()));
            return null;
        }).when(modPanel).loadOwnMuteStatus(any(UUID.class), any());

        Player player = player();
        List<String> said = capture(player);
        module.onCommand(player, new String[] {"review"});
        assertTrue(delayed.isEmpty(), "no prompt for a muted player");
        assertTrue(said.stream().anyMatch(line -> line.contains("muted")), said.toString());

        // Muted while typing: the prompt was opened, the submission is refused.
        mute.set(com.shotzok.modpanel.MuteStatus.State.CLEAR);
        module.onCommand(player, new String[] {"review"});
        mute.set(com.shotzok.modpanel.MuteStatus.State.ACTIVE);
        reviews().onChat(chat(player, "3: typed this before the mute landed"));
        assertTrue(module.undeliveredReviews(10).isEmpty());

        // Without LiteBans the lookup is unavailable and the review goes through.
        mute.set(com.shotzok.modpanel.MuteStatus.State.UNAVAILABLE);
        module.onCommand(player, new String[] {"review"});
        reviews().onChat(chat(player, "3: a fine update after all"));
        assertEquals(1, module.undeliveredReviews(10).size());
    }

    @Test
    void theChatPromptNeverAdvertisesMoreThanAChatLineHolds() throws Exception {
        Files.writeString(dataFolder.resolve("update-book.yml"), UpdateBookSettingsTest.shippedRaw()
                .replace("enabled: false", "enabled: true").replace("max-length: 500", "max-length: 1000"));
        Player admin = player();
        when(admin.hasPermission(anyString())).thenReturn(true);
        module.onCommand(admin, new String[] {"reload"});

        Player player = player();
        List<String> said = capture(player);
        module.onCommand(player, new String[] {"review"});
        String prompt = said.getLast();
        assertTrue(prompt.contains("10-256"), prompt);
        assertFalse(prompt.contains("1000"), prompt);
    }

    private static List<String> capture(Player player) {
        List<String> lines = new ArrayList<>();
        org.mockito.Mockito.doAnswer(invocation -> lines.add(net.kyori.adventure.text.serializer.plain
                        .PlainTextComponentSerializer.plainText().serialize(invocation.getArgument(0))))
                .when(player).sendMessage(any(Component.class));
        return lines;
    }

    private UpdateBookReviews reviews() throws Exception {
        var field = ShotzokUpdateBookPlugin.class.getDeclaredField("reviews");
        field.setAccessible(true);
        return (UpdateBookReviews) field.get(module);
    }

    private static AsyncChatEvent chat(Player player, String line) {
        return new AsyncChatEvent(false, player, new HashSet<>(), mock(ChatRenderer.class),
                Component.text(line), Component.text(line), mock(SignedMessage.class));
    }

    private static Player player() {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getName()).thenReturn("Steve");
        when(player.isOnline()).thenReturn(true);
        when(player.hasPlayedBefore()).thenReturn(true);
        when(player.hasPermission(UpdateBookReviews.REVIEW_PERMISSION)).thenReturn(true);
        World world = mock(World.class);
        when(world.getName()).thenReturn("world");
        when(player.getWorld()).thenReturn(world);
        when(player.getLocation()).thenReturn(new Location(world, 0, 64, 0));
        return player;
    }
}
