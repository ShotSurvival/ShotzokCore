package com.shotzok.updatebook;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.message.ConfiguredMessageDispatcher;
import com.shotzok.reports.SubmissionCooldown;
import io.papermc.paper.event.player.AsyncChatEvent;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.logging.Level;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.scheduler.BukkitTask;

/**
 * Player reviews of the current update-book edition.
 *
 * <p>Input is a Paper dialog for clients the shared client-support rule
 * allows, and a one-line chat prompt for everyone else (Bedrock, older
 * clients, dialogs switched off). Each review is written to
 * {@link UpdateReviewStore} before anything else happens with it; the Discord
 * bot later posts reviews that are on disk and marks them delivered.
 *
 * <p>The chat prompt follows the shared prompt convention: it listens at
 * {@code LOW}, after the Admin Panel key prompt at {@code LOWEST}. A chat line
 * another prompt already consumed is never taken as a review; the pending
 * review prompt is dropped instead. The line it does take is cancelled, so a
 * review is never broadcast in public chat.
 */
public final class UpdateBookReviews implements Listener {
    public static final String REVIEW_PERMISSION = "shotzokcore.whatsnew.review";
    private static final PlainTextComponentSerializer PLAIN =
            PlainTextComponentSerializer.plainText();
    private static final DateTimeFormatter DAY =
            DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC);
    private static final int EXCERPT_LENGTH = 60;

    private final ShotzokCorePlugin plugin;
    private final Supplier<UpdateBookSettings> settings;
    private final UpdateReviewStore store;
    private final UpdateReviewDialog dialog = new UpdateReviewDialog(this);
    private final SubmissionCooldown cooldown = new SubmissionCooldown();
    private final Map<UUID, Prompt> prompts = new ConcurrentHashMap<>();
    private final Set<UUID> saving = ConcurrentHashMap.newKeySet();

    /** One pending chat prompt per player; a new prompt replaces the old one. */
    private static final class Prompt {
        final String edition;
        volatile BukkitTask timeout;

        Prompt(String edition) {
            this.edition = edition;
        }

        void cancelTimeout() {
            BukkitTask task = timeout;
            if (task != null) {
                task.cancel();
            }
        }
    }

    UpdateBookReviews(
            ShotzokCorePlugin plugin,
            Supplier<UpdateBookSettings> settings,
            UpdateReviewStore store
    ) {
        this.plugin = plugin;
        this.settings = settings;
        this.store = store;
    }

    void clear() {
        prompts.values().forEach(Prompt::cancelTimeout);
        prompts.clear();
        cooldown.clear();
    }

    /** {@code /whatsnew review}: checks the rules, then opens the dialog or the chat prompt. */
    void start(Player player, UpdateBookSettings current) {
        UpdateReviewPolicy.Admission admission = admission(player, current, current.edition());
        if (admission != UpdateReviewPolicy.Admission.ALLOWED) {
            refuse(player, current, admission);
            return;
        }
        // Checked here so a muted player does not write a review only to have it refused;
        // submit checks again because a mute can start while they type.
        checkMuted(player, current.reviews(), muted -> {
            UpdateBookSettings latest = settings.get();
            if (latest == null || !player.isOnline()) {
                return;
            }
            if (muted) {
                message(player, latest, "review-muted", Map.of());
                return;
            }
            open(player, latest, "");
        });
    }

    /**
     * Asks LiteBans (through the Mod Panel's bridge) whether the player is muted, when
     * {@code reviews.block-muted} is on. Without LiteBans, or when the lookup is
     * unavailable, the player is treated as not muted: the mute check cannot be made, and
     * links, invites and blocked words are still refused.
     */
    private void checkMuted(Player player, UpdateReviewSettings rules, Consumer<Boolean> then) {
        com.shotzok.modpanel.ShotzokModPanelPlugin modPanel =
                rules.moderation().blockMuted() ? plugin.modPanel() : null;
        if (modPanel == null) {
            then.accept(false);
            return;
        }
        modPanel.loadOwnMuteStatus(player.getUniqueId(), status -> onMain(() -> then.accept(
                status != null && status.state() == com.shotzok.modpanel.MuteStatus.State.ACTIVE)));
    }

    private void open(Player player, UpdateBookSettings current, String initialText) {
        if (plugin.shouldUseDialog(player)) {
            try {
                dropPrompt(player.getUniqueId());
                dialog.open(player, current, initialText);
                return;
            } catch (RuntimeException failure) {
                plugin.getLogger().log(Level.WARNING, "Could not open the review dialog for "
                        + player.getName() + "; using the chat prompt instead.", failure);
            }
        }
        startChat(player, current);
    }

    private void startChat(Player player, UpdateBookSettings current) {
        UUID playerId = player.getUniqueId();
        dropPrompt(playerId);
        Prompt prompt = new Prompt(current.edition());
        prompts.put(playerId, prompt);
        prompt.timeout = plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            if (prompts.remove(playerId, prompt) && player.isOnline()) {
                UpdateBookSettings latest = settings.get();
                if (latest != null) {
                    message(player, latest, "review-timed-out", Map.of());
                }
            }
        }, 20L * current.reviews().chatTimeoutSeconds());
        // A chat line is capped at 256 characters, so do not advertise more than that.
        message(player, current, "review-prompt", Map.of(
                "max", String.valueOf(current.reviews().chatMaxLength())));
    }

    private void dropPrompt(UUID playerId) {
        Prompt previous = prompts.remove(playerId);
        if (previous != null) {
            previous.cancelTimeout();
        }
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onChat(AsyncChatEvent event) {
        Player player = event.getPlayer();
        Prompt prompt = prompts.remove(player.getUniqueId());
        if (prompt == null) {
            return;
        }
        if (event.isCancelled()) {
            onMain(() -> {
                prompt.cancelTimeout();
                cancelled(player);
            });
            return;
        }
        event.setCancelled(true);
        String line = PLAIN.serialize(event.message()).trim();
        onMain(() -> {
            prompt.cancelTimeout();
            UpdateBookSettings current = settings.get();
            if (current == null || !player.isOnline()) {
                return;
            }
            if (line.equalsIgnoreCase("cancel")) {
                cancelled(player);
                return;
            }
            UpdateReviewPolicy.ChatInput input =
                    UpdateReviewPolicy.parseChat(line, current.reviews().askRating());
            submit(player, prompt.edition, input.text(), input.rating(), false);
        });
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        dropPrompt(event.getPlayer().getUniqueId());
    }

    void cancelled(Player player) {
        UpdateBookSettings current = settings.get();
        if (current != null && player.isOnline()) {
            message(player, current, "review-cancelled", Map.of());
        }
    }

    /**
     * Validates and saves a review. Runs on the server thread. The review
     * belongs to the edition the input was opened for; if the owner changed
     * the edition meanwhile, the input is refused rather than filed under a
     * book the player never read.
     */
    void submit(Player player, String edition, String rawText, int rating, boolean fromDialog) {
        UpdateBookSettings current = settings.get();
        if (current == null || !player.isOnline()) {
            return;
        }
        if (!current.edition().equals(edition)) {
            message(player, current, "review-disabled", Map.of());
            return;
        }
        UpdateReviewPolicy.Admission admission = admission(player, current, edition);
        if (admission != UpdateReviewPolicy.Admission.ALLOWED) {
            refuse(player, current, admission);
            return;
        }
        UpdateReviewSettings rules = current.reviews();
        String text = UpdateReviewPolicy.clean(rawText);
        UpdateReviewPolicy.Validation validation = UpdateReviewPolicy.validate(text, rules);
        if (validation != UpdateReviewPolicy.Validation.OK) {
            message(player, current, validation == UpdateReviewPolicy.Validation.TOO_SHORT
                    ? "review-too-short" : "review-too-long",
                    Map.of("length", String.valueOf(UpdateReviewPolicy.length(text))));
            // Let them fix it: the dialog keeps their text, the chat asks again.
            if (fromDialog) {
                open(player, current, validation == UpdateReviewPolicy.Validation.TOO_LONG
                        ? text.substring(0, text.offsetByCodePoints(0, rules.maxLength()))
                        : text);
            } else {
                startChat(player, current);
            }
            return;
        }
        UpdateReviewPolicy.Moderation moderation = UpdateReviewPolicy.moderate(text, rules.moderation());
        if (moderation != UpdateReviewPolicy.Moderation.OK) {
            message(player, current, moderation == UpdateReviewPolicy.Moderation.LINK
                    ? "review-blocked-link" : "review-blocked-word", Map.of());
            if (fromDialog) {
                open(player, current, text);
            } else {
                startChat(player, current);
            }
            return;
        }
        UUID playerId = player.getUniqueId();
        // Marked before the mute lookup, so a second submit meanwhile is refused as busy.
        saving.add(playerId);
        checkMuted(player, rules, muted -> {
            if (muted) {
                saving.remove(playerId);
                UpdateBookSettings latest = settings.get();
                if (latest != null && player.isOnline()) {
                    message(player, latest, "review-muted", Map.of());
                }
                return;
            }
            save(player, edition, text, rules.askRating() ? rating : UpdateReview.NO_RATING);
        });
    }

    private void save(Player player, String edition, String text, int rating) {
        UUID playerId = player.getUniqueId();
        Instant now = Instant.now();
        UpdateReview review = new UpdateReview(
                UpdateReviewStore.newId(now, UUID.randomUUID()),
                playerId,
                player.getName(),
                edition,
                rating,
                text,
                now,
                false,
                "");
        store.append(review).whenComplete((saved, failure) -> onMain(() -> {
            saving.remove(playerId);
            UpdateBookSettings latest = settings.get();
            if (latest == null) {
                return;
            }
            if (failure != null) {
                if (player.isOnline()) {
                    message(player, latest, "review-save-failed", Map.of());
                }
                return;
            }
            cooldown.start(playerId, System.currentTimeMillis(),
                    latest.reviews().cooldownSeconds());
            if (player.isOnline()) {
                message(player, latest, "review-submitted", Map.of("id", review.id()));
                if (latest.reviews().submittedSound() != null) {
                    latest.reviews().submittedSound().play(player);
                }
            }
        }));
    }

    /** {@code /whatsnew reviews [page]}: newest first, one line per review. */
    void list(CommandSender sender, UpdateBookSettings current, int requestedPage) {
        List<UpdateReview> all = store.newestFirst();
        if (all.isEmpty()) {
            message(sender, current, "reviews-empty", Map.of());
            return;
        }
        int size = current.reviews().listPageSize();
        int pages = (all.size() + size - 1) / size;
        int page = Math.max(1, Math.min(pages, requestedPage));
        message(sender, current, "reviews-header", Map.of(
                "page", String.valueOf(page),
                "pages", String.valueOf(pages),
                "total", String.valueOf(all.size())));
        UpdateReviewSettings.ListMarks marks = current.reviews().listMarks();
        for (UpdateReview review : all.subList((page - 1) * size,
                Math.min(all.size(), page * size))) {
            message(sender, current, "reviews-entry", Map.of(
                    "id", review.id(),
                    "name", review.playerName(),
                    "stars", UpdateReviewPolicy.stars(review.rating(), marks.noRating()),
                    "rating", String.valueOf(review.rating()),
                    "review_edition", review.edition(),
                    "date", DAY.format(review.createdAt()),
                    "excerpt", UpdateReviewPolicy.excerpt(review.text(), EXCERPT_LENGTH),
                    "discord", review.delivered() ? marks.delivered() : marks.pending()));
        }
    }

    private UpdateReviewPolicy.Admission admission(
            Player player,
            UpdateBookSettings current,
            String edition
    ) {
        UUID playerId = player.getUniqueId();
        return UpdateReviewPolicy.admission(current, new UpdateReviewPolicy.Facts(
                player.hasPermission(REVIEW_PERMISSION),
                store.count(playerId, edition),
                saving.contains(playerId),
                cooldown.remainingSeconds(playerId, System.currentTimeMillis())));
    }

    private void refuse(
            Player player,
            UpdateBookSettings current,
            UpdateReviewPolicy.Admission admission
    ) {
        switch (admission) {
            case DISABLED -> message(player, current, "review-disabled", Map.of());
            case NO_PERMISSION -> message(player, current, "no-permission", Map.of());
            case BUSY -> message(player, current, "review-busy", Map.of());
            case ALREADY_REVIEWED -> message(player, current, "review-already", Map.of());
            case COOLDOWN -> message(player, current, "review-cooldown", Map.of("seconds",
                    String.valueOf(cooldown.remainingSeconds(
                            player.getUniqueId(), System.currentTimeMillis()))));
            case ALLOWED -> {
            }
        }
    }

    void onMain(Runnable task) {
        if (plugin.getServer().isPrimaryThread()) {
            task.run();
            return;
        }
        try {
            plugin.getServer().getScheduler().runTask(plugin, task);
        } catch (RuntimeException shuttingDown) {
            // The plugin is disabling; a saved review stays saved.
        }
    }

    private static void message(
            CommandSender sender,
            UpdateBookSettings current,
            String key,
            Map<String, String> extra
    ) {
        UpdateReviewSettings rules = current.reviews();
        Map<String, String> values = new HashMap<>();
        values.put("player", sender.getName());
        values.put("edition", current.edition());
        values.put("min", String.valueOf(rules.minLength()));
        values.put("max", String.valueOf(rules.maxLength()));
        values.put("limit", String.valueOf(rules.maxPerEdition()));
        values.put("timeout", String.valueOf(rules.chatTimeoutSeconds()));
        values.putAll(extra);
        ConfiguredMessageDispatcher.send(sender, current.message(key), values);
    }
}
