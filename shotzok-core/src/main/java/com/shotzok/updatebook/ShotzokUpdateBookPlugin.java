package com.shotzok.updatebook;

import com.shotzok.core.OwnerConfigLoader;
import com.shotzok.core.OwnerConfigProfile;
import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.message.ConfiguredMessageDispatcher;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.scheduler.BukkitTask;

/**
 * The "What's new" update book: shown once per edition on join, and on demand
 * through {@code /whatsnew}.
 *
 * <p>Decisions live in {@link UpdateBookPolicy}; this class only gathers the
 * facts, schedules the delayed open and keeps the read state. An edition is
 * recorded as read only after the book (or its Bedrock chat fallback) was
 * actually delivered, so a player who leaves during the delay, or who joins
 * inside an event, gets it on a later join instead.
 */
public final class ShotzokUpdateBookPlugin implements Listener {
    public static final String USE_PERMISSION = "shotzokcore.whatsnew.use";
    public static final String ADMIN_PERMISSION = "shotzokcore.whatsnew.admin";
    /** A menu or the death screen is open: try again shortly rather than closing it. */
    private static final long BUSY_RETRY_TICKS = 60L;
    private static final int MAX_BUSY_RETRIES = 10;
    /** Infrastructure text for when update-book.yml never loaded, so no configured copy exists. */
    private static final Component UNAVAILABLE = Component.text(
            "The update book is unavailable: update-book.yml failed to load.",
            NamedTextColor.RED);

    private final ShotzokCorePlugin plugin;
    private final OwnerConfigLoader configLoader;
    private final UpdateBookSeenStore seenStore;
    private final UpdateReviewStore reviewStore;
    private final UpdateBookReviews reviews;
    private final Map<UUID, BukkitTask> pending = new HashMap<>();
    private volatile UpdateBookSettings settings;

    public ShotzokUpdateBookPlugin(ShotzokCorePlugin plugin) {
        this.plugin = plugin;
        this.configLoader = new OwnerConfigLoader(plugin, OwnerConfigProfile.UPDATE_BOOK);
        this.seenStore = new UpdateBookSeenStore(
                plugin.getDataFolder().toPath().resolve("data").resolve("update-book-seen.yml"),
                plugin.getLogger(),
                task -> plugin.getServer().getScheduler().runTaskAsynchronously(plugin, task));
        this.reviewStore = new UpdateReviewStore(
                plugin.getDataFolder().toPath().resolve("data").resolve("update-reviews"),
                plugin.getLogger(),
                task -> plugin.getServer().getScheduler().runTaskAsynchronously(plugin, task));
        this.reviews = new UpdateBookReviews(plugin, () -> settings, reviewStore);
    }

    public void onEnable() {
        initializeConfig();
        seenStore.load();
        // Loaded even when update-book.yml is invalid: saved reviews stay deliverable.
        reviewStore.load();
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getPluginManager().registerEvents(reviews, plugin);
    }

    public void onDisable() {
        pending.values().forEach(BukkitTask::cancel);
        pending.clear();
        reviews.clear();
        seenStore.flush();
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        UpdateBookSettings current = settings;
        if (current == null) {
            return;
        }
        Player player = event.getPlayer();
        boolean firstJoin = !player.hasPlayedBefore();
        if (evaluate(player, current, firstJoin) == UpdateBookPolicy.Decision.SHOW) {
            schedule(player, firstJoin, current.delayTicks(), 0);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        BukkitTask task = pending.remove(event.getPlayer().getUniqueId());
        if (task != null) {
            task.cancel();
        }
    }

    public boolean onCommand(CommandSender sender, String[] args) {
        String sub = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("reload")) {
            return reload(sender);
        }
        UpdateBookSettings current = settings;
        if (current == null) {
            sender.sendMessage(UNAVAILABLE);
            return true;
        }
        if (sub.equals("review")) {
            if (!(sender instanceof Player player)) {
                message(sender, current, "player-only");
                return true;
            }
            reviews.start(player, current);
            return true;
        }
        if (sub.equals("reviews")) {
            if (!sender.hasPermission(ADMIN_PERMISSION)) {
                message(sender, current, "no-permission");
                return true;
            }
            reviews.list(sender, current, page(args));
            return true;
        }
        if (sub.equals("preview")) {
            if (!sender.hasPermission(ADMIN_PERMISSION)) {
                message(sender, current, "no-permission");
                return true;
            }
            if (!(sender instanceof Player player)) {
                message(sender, current, "player-only");
                return true;
            }
            if (!current.hasPages()) {
                message(sender, current, "no-book");
                return true;
            }
            // A preview never records the edition as read.
            show(player, current);
            return true;
        }
        if (!sub.isEmpty()) {
            message(sender, current, "usage");
            return true;
        }
        if (!sender.hasPermission(USE_PERMISSION)) {
            message(sender, current, "no-permission");
            return true;
        }
        if (!(sender instanceof Player player)) {
            message(sender, current, "player-only");
            return true;
        }
        if (!current.enabled()) {
            message(sender, current, "disabled");
            return true;
        }
        if (!current.hasPages()) {
            message(sender, current, "no-book");
            return true;
        }
        show(player, current);
        seenStore.markSeen(player.getUniqueId(), current.edition());
        message(player, current, "reopened");
        return true;
    }

    public List<String> onTabComplete(CommandSender sender, String[] args) {
        if (args.length != 1) {
            return List.of();
        }
        List<String> options = new ArrayList<>();
        if (sender.hasPermission(UpdateBookReviews.REVIEW_PERMISSION)) {
            options.add("review");
        }
        if (sender.hasPermission(ADMIN_PERMISSION)) {
            options.addAll(List.of("preview", "reload", "reviews"));
        }
        String prefix = args[0].toLowerCase(Locale.ROOT);
        return options.stream()
                .filter(option -> option.startsWith(prefix))
                .toList();
    }

    /** Oldest reviews the Discord bot has not posted yet. Safe off the main thread. */
    public List<UpdateReview> undeliveredReviews(int limit) {
        return reviewStore.undelivered(limit);
    }

    /** Called on the Discord worker after Discord confirmed the post. */
    public boolean markReviewDelivered(String id, String messageId) {
        return reviewStore.markDelivered(id, messageId);
    }

    /** Every saved review, newest first, from the cache. Safe off the main thread. */
    public List<UpdateReview> reviews() {
        return reviewStore.newestFirst();
    }

    /** The configured edition, or null while update-book.yml failed to load. */
    public String currentEdition() {
        UpdateBookSettings current = settings;
        return current == null ? null : current.edition();
    }

    /** The embed texts from update-book.yml, or the defaults while it failed to load. */
    public UpdateReviewSettings.DiscordTexts reviewDiscordTexts() {
        UpdateBookSettings current = settings;
        return current == null
                ? UpdateReviewSettings.DiscordTexts.DEFAULTS
                : current.reviews().discord();
    }

    private static int page(String[] args) {
        if (args.length < 2) {
            return 1;
        }
        try {
            return Integer.parseInt(args[1]);
        } catch (NumberFormatException invalid) {
            return 1;
        }
    }

    private boolean reload(CommandSender sender) {
        UpdateBookSettings previous = settings;
        if (!sender.hasPermission(ADMIN_PERMISSION)) {
            if (previous == null) {
                sender.sendMessage(UNAVAILABLE);
            } else {
                message(sender, previous, "no-permission");
            }
            return true;
        }
        OwnerConfigLoader.ReloadResult<UpdateBookSettings> result =
                configLoader.reloadValidated(UpdateBookSettings::decode);
        if (!result.accepted()) {
            if (previous == null) {
                sender.sendMessage(UNAVAILABLE);
            } else {
                message(sender, previous, "reload-failed");
            }
            return true;
        }
        settings = result.value();
        logConfigMutation();
        message(sender, settings, "reloaded");
        return true;
    }

    private void schedule(Player player, boolean firstJoin, long delayTicks, int attempt) {
        UUID playerId = player.getUniqueId();
        BukkitTask previous = pending.remove(playerId);
        if (previous != null) {
            previous.cancel();
        }
        BukkitTask[] self = new BukkitTask[1];
        self[0] = plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            pending.remove(playerId, self[0]);
            fire(player, firstJoin, attempt);
        }, Math.max(0L, delayTicks));
        pending.put(playerId, self[0]);
    }

    private void fire(Player player, boolean firstJoin, int attempt) {
        UpdateBookSettings current = settings;
        if (current == null || !player.isOnline()) {
            return;
        }
        // Re-evaluated: a reload, an event join or /whatsnew may have happened during the delay.
        if (evaluate(player, current, firstJoin) != UpdateBookPolicy.Decision.SHOW) {
            return;
        }
        if (busy(player)) {
            if (attempt < MAX_BUSY_RETRIES) {
                schedule(player, firstJoin, BUSY_RETRY_TICKS, attempt + 1);
            }
            return;
        }
        if (show(player, current)) {
            seenStore.markSeen(player.getUniqueId(), current.edition());
        }
    }

    private UpdateBookPolicy.Decision evaluate(
            Player player,
            UpdateBookSettings current,
            boolean firstJoin
    ) {
        UUID playerId = player.getUniqueId();
        UpdateBookPolicy.Decision decision = UpdateBookPolicy.onJoin(
                current,
                Instant.now(),
                new UpdateBookPolicy.JoinFacts(
                        firstJoin,
                        seenStore.seenEdition(playerId).orElse(null),
                        inEvent(player)));
        if (UpdateBookPolicy.recordsSeenWithoutShowing(current, decision)) {
            seenStore.markSeen(playerId, current.edition());
        }
        return decision;
    }

    private boolean inEvent(Player player) {
        return plugin.isEventWorld(player.getWorld().getName())
                || plugin.hasEventInventory(player.getUniqueId());
    }

    private static boolean busy(Player player) {
        if (player.isDead()) {
            return true;
        }
        InventoryType open = player.getOpenInventory().getType();
        return open != InventoryType.CRAFTING && open != InventoryType.CREATIVE;
    }

    /** Delivers the book or its chat fallback. Returns whether the player received it. */
    private boolean show(Player player, UpdateBookSettings current) {
        Map<String, String> placeholders = placeholders(player, current);
        UpdateBookPolicy.Presentation presentation = UpdateBookPolicy.presentation(
                current, plugin.isBedrockClient(player));
        if (presentation == UpdateBookPolicy.Presentation.BOOK) {
            try {
                player.openBook(UpdateBookRenderer.book(current, placeholders));
            } catch (RuntimeException failure) {
                plugin.getLogger().log(Level.WARNING,
                        "Could not open the update book for " + player.getName()
                                + "; sending it as chat instead.",
                        failure);
                sendChat(player, current, placeholders);
            }
        } else {
            sendChat(player, current, placeholders);
        }
        if (current.openSound() != null) {
            current.openSound().play(player);
        }
        return true;
    }

    private static void sendChat(
            Player player,
            UpdateBookSettings current,
            Map<String, String> placeholders
    ) {
        for (Component line : UpdateBookRenderer.chatLines(current, placeholders)) {
            player.sendMessage(line);
        }
    }

    private static Map<String, String> placeholders(CommandSender sender, UpdateBookSettings current) {
        return Map.of("player", sender.getName(), "edition", current.edition());
    }

    private static void message(CommandSender sender, UpdateBookSettings current, String key) {
        ConfiguredMessageDispatcher.send(sender, current.message(key), placeholders(sender, current));
    }

    private void initializeConfig() {
        try {
            settings = configLoader.loadInitialValidated(UpdateBookSettings::decode);
            logConfigMutation();
        } catch (IOException exception) {
            // Optional presentation feature: a bad book must not stop the server's
            // economy from starting. /whatsnew reload recovers once the file is fixed.
            settings = null;
            plugin.getLogger().severe("update-book.yml is invalid; the update book is "
                    + "disabled until it is fixed and /whatsnew reload succeeds: "
                    + exception.getMessage());
        }
    }

    private void logConfigMutation() {
        if (configLoader.lastLoadMutated()) {
            plugin.getLogger().info("Updated update-book.yml with missing default options.");
        }
    }
}
