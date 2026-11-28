package com.shotzok.challenges;

import com.shotzok.advancementxp.challenge.ChallengeXpAwardRequest;
import com.shotzok.advancementxp.challenge.ChallengeXpAwardExpectation;
import com.shotzok.advancementxp.challenge.ChallengeXpAwardResult;
import com.shotzok.advancementxp.challenge.ChallengeXpAwardService;
import com.shotzok.advancementxp.challenge.ChallengeXpAwardStatus;
import com.shotzok.challenges.ChallengeMenuHolder.BackTarget;
import com.shotzok.challenges.persistence.SQLiteChallengePhase3Service;
import com.shotzok.challenges.phase3.ChallengeClaimAcknowledgement;
import com.shotzok.challenges.phase3.ChallengeClaimRequest;
import com.shotzok.challenges.phase3.ChallengeClaimResult;
import com.shotzok.challenges.phase3.ChallengeClaimSnapshot;
import com.shotzok.challenges.phase3.ChallengeCycleSnapshot;
import com.shotzok.challenges.phase3.ChallengeMutationResult;
import com.shotzok.challenges.phase3.ChallengePhase3Config;
import com.shotzok.challenges.phase3.ChallengePhase3Service;
import com.shotzok.challenges.phase3.ChallengePhase3State;
import com.shotzok.challenges.phase3.ChallengePhase3Status;
import com.shotzok.challenges.phase3.ChallengePlayerResetSnapshot;
import com.shotzok.challenges.phase3.ChallengeProgressSnapshot;
import com.shotzok.challenges.phase3.ChallengeReceiptDecision;
import com.shotzok.challenges.phase3.ChallengeReceiptDisposition;
import com.shotzok.challenges.phase3.ChallengeSelectionEvent;
import com.shotzok.challenges.phase3.ChallengeSellDefinition;
import com.shotzok.challenges.phase3.ChallengeShutdownReport;
import com.shotzok.challenges.phase3.ChallengeStreamStateSnapshot;
import com.shotzok.challenges.sell.SellChallengeConfig;
import com.shotzok.challenges.sell.SellChallengeConfigLoader;
import com.shotzok.challenges.sell.SellChallengeDefinition;
import com.shotzok.challenges.sell.SellChallengeSchedule;
import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.message.ConfiguredMessage;
import com.shotzok.core.message.MessageDelivery;
import com.shotzok.core.sound.ConfiguredSound;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.sell.CompletedSellOutboxEvent;
import com.shotzok.economy.sell.CompletedSellReceiptService;
import com.shotzok.economy.sell.CompletedSellStreamHead;
import com.shotzok.economy.sell.SellValueFormatter;
import java.io.IOException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.scheduler.BukkitTask;

/**
 * Phase 3 Challenge runtime. Only trusted completed-sell outbox envelopes can
 * reach the isolated Challenge SQLite store.
 */
public final class ShotzokChallengesPlugin implements Listener {
    private static final LegacyComponentSerializer LEGACY =
            LegacyComponentSerializer.legacyAmpersand();
    private static final int PENDING_RECOVERY_BATCH = 1_000;
    private static final int HISTORIC_CLAIMABLE_BATCH = 100;

    private final ShotzokCorePlugin plugin;
    private final ChallengeXpAwardService xpAwards;
    private final SellChallengeConfigLoader configLoader;
    private final AtomicBoolean pollInFlight = new AtomicBoolean();
    private final AtomicBoolean adminMutationInFlight = new AtomicBoolean();
    private final AtomicBoolean resetRecoveryScheduled =
            new AtomicBoolean();
    private final AtomicLong lastFailureLogNanos = new AtomicLong();
    private final Map<UUID, ChallengeRuntimeView> viewCache =
            new ConcurrentHashMap<>();
    private final Map<PendingKey, ChallengeClaimSnapshot> pendingClaims =
            new ConcurrentHashMap<>();
    private final Set<UUID> claimApplications =
            ConcurrentHashMap.newKeySet();
    private final Set<UUID> playerResets =
            ConcurrentHashMap.newKeySet();
    private final Set<UUID> awardProofVerified =
            ConcurrentHashMap.newKeySet();
    private final Set<UUID> awardProofBlocked =
            ConcurrentHashMap.newKeySet();
    private final Set<UUID> awardProofChecks =
            ConcurrentHashMap.newKeySet();
    private final Set<CompletableFuture<?>> mainThreadCalls =
            ConcurrentHashMap.newKeySet();

    private volatile RuntimeState runtimeState = RuntimeState.STARTING;
    private volatile SellChallengeConfig config;
    private volatile SellChallengeSchedule schedule;
    private volatile ChallengePhase3Service store;
    private volatile CompletedSellReceiptService receipts;
    private volatile CycleRuntime currentCycle;
    private volatile long activationCutoff;
    private volatile long nextPollAtNanos;
    private volatile boolean closing;
    /** True once secure startup completed; only then may reload toggle READY/DISABLED. */
    private volatile boolean reachedReady;
    private ChallengeMenu menu;
    private ChallengeAdminMenu adminMenu;
    private BukkitTask pollTask;

    public ShotzokChallengesPlugin(
            ShotzokCorePlugin plugin,
            ChallengeXpAwardService xpAwards
    ) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.xpAwards = Objects.requireNonNull(xpAwards, "xpAwards");
        this.configLoader = new SellChallengeConfigLoader(plugin);
    }

    /**
     * Installs only owner-facing unavailable copy when the authoritative Money
     * dependency cannot become READY. No Challenge listener, database, worker
     * or mutation path is opened.
     */
    public void onDependencyUnavailable(String failureCode) {
        if (closing) {
            return;
        }
        try {
            SellChallengeConfig loaded = configLoader.load();
            this.config = loaded;
            this.schedule = new SellChallengeSchedule(
                    loaded.zone(),
                    loaded.resetTime());
            if (!loaded.enabled()) {
                runtimeState = RuntimeState.DISABLED;
                plugin.getLogger().info(
                        "Sell Challenges are disabled by challenges.yml.");
                return;
            }
        } catch (IOException | RuntimeException exception) {
            failModule(
                    "Challenge configuration is unsafe while Money is "
                            + "unavailable.",
                    exception);
            return;
        }
        String safeCode = failureCode == null
                ? "UNKNOWN"
                : failureCode.toUpperCase(Locale.ROOT)
                .replaceAll("[^A-Z0-9_]", "_");
        if (safeCode.length() > 64) {
            safeCode = safeCode.substring(0, 64);
        }
        failModule(
                "Sell Challenges remain unavailable because authoritative "
                        + "Money startup did not reach READY [" + safeCode
                        + "].",
                null);
    }

    public void onEnable() {
        this.menu = new ChallengeMenu(this);
        this.adminMenu = new ChallengeAdminMenu(this);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getPluginManager().registerEvents(menu, plugin);
        plugin.getServer().getPluginManager().registerEvents(adminMenu, plugin);

        final SellChallengeConfig loaded;
        try {
            loaded = configLoader.load();
        } catch (IOException | RuntimeException exception) {
            failModule(
                    "Challenge configuration is unsafe: "
                            + exception.getMessage(),
                    exception);
            return;
        }
        this.config = loaded;
        this.schedule = new SellChallengeSchedule(
                loaded.zone(),
                loaded.resetTime());
        if (!loaded.enabled()) {
            runtimeState = RuntimeState.DISABLED;
            plugin.getLogger().info(
                    "Sell Challenges are disabled by challenges.yml.");
            return;
        }

        Optional<CompletedSellReceiptService> receiptBoundary =
                plugin.completedSellReceipts();
        if (receiptBoundary.isEmpty()) {
            failModule(
                    "The trusted completed-sell receipt service is unavailable.",
                    null);
            return;
        }
        this.receipts = receiptBoundary.orElseThrow();
        try {
            this.store = new SQLiteChallengePhase3Service(
                    plugin.getDataFolder().toPath(),
                    new ChallengePhase3Config(
                            loaded.busyTimeoutMillis(),
                            loaded.queueCapacity(),
                            loaded.shutdownTimeoutMillis(),
                            loaded.backupRetentionCount()),
                    plugin.getLogger());
        } catch (RuntimeException exception) {
            failModule(
                    "Could not construct isolated Challenge storage.",
                    exception);
            return;
        }

        store.start()
                .thenCompose(startup -> {
                    if (startup.state() != ChallengePhase3State.READY) {
                        return CompletableFuture.failedFuture(
                                new IllegalStateException(
                                        "Challenge SQLite startup failed: "
                                                + startup.failureCode()));
                    }
                    return bindSource();
                })
                .thenCompose(ignored -> ensureCurrentCycle())
                .thenCompose(ignored -> recoverPendingPlayerResets())
                .thenCompose(ignored -> recoverPendingClaims())
                .whenComplete((ignored, failure) -> runMain(() -> {
                    if (failure != null) {
                        failModule(
                                "Sell Challenges failed secure startup.",
                                unwrap(failure));
                        if (store != null) {
                            store.shutdown();
                        }
                        return;
                    }
                    runtimeState = RuntimeState.READY;
                    reachedReady = true;
                    startPolling();
                    plugin.getLogger().info(
                            "Sell Challenges READY: isolated SQLite, "
                                    + "trusted sell-receipt consumption, "
                                    + "and recoverable XP claims enabled.");
                    plugin.getServer().getOnlinePlayers().forEach(player -> {
                        refreshPlayer(player.getUniqueId(), true);
                        recoverClaimsFor(player);
                    });
                }));
    }

    public void onDisable() {
        closing = true;
        runtimeState = RuntimeState.CLOSING;
        IllegalStateException closingFailure =
                new IllegalStateException("Challenge module is closing.");
        mainThreadCalls.forEach(call ->
                call.completeExceptionally(closingFailure));
        mainThreadCalls.clear();
        if (pollTask != null) {
            pollTask.cancel();
            pollTask = null;
        }
        ChallengePhase3Service currentStore = store;
        if (currentStore == null) {
            runtimeState = RuntimeState.CLOSED;
            return;
        }
        try {
            ChallengeShutdownReport report =
                    currentStore.shutdownAndAwait();
            plugin.getLogger().info(
                    "Challenge storage closed: accepted="
                            + report.acceptedOperations()
                            + ", completed="
                            + report.completedOperations()
                            + ", rejected="
                            + report.rejectedOperations()
                            + ", forced=" + report.forced() + ".");
        } catch (RuntimeException failure) {
            plugin.getLogger().log(
                    Level.SEVERE,
                    "Challenge storage did not close within its bounded "
                            + "disable barrier.",
                    failure);
        } finally {
            runtimeState = RuntimeState.CLOSED;
        }
    }

    public boolean onCommand(
            CommandSender sender,
            Command command,
            String label,
            String[] args
    ) {
        if (args.length == 1 && args[0].equalsIgnoreCase("admin")) {
            if (!sender.hasPermission("shotzokcore.challenges.admin")) {
                message(sender, "no-permission", Map.of());
                return true;
            }
            if (!(sender instanceof Player player)) {
                message(sender, "player-only", Map.of());
                return true;
            }
            if (!ready(sender)) {
                return true;
            }
            adminMenu.open(player);
            return true;
        }
        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            if (!sender.hasPermission("shotzokcore.challenges.reload")) {
                message(sender, "no-permission", Map.of());
                return true;
            }
            reload(sender);
            return true;
        }
        if (!sender.hasPermission("shotzokcore.challenges.use")) {
            message(sender, "no-permission", Map.of());
            return true;
        }
        if (!(sender instanceof Player player)) {
            message(sender, "player-only", Map.of());
            return true;
        }
        if (!ready(sender)) {
            return true;
        }
        open(
                player,
                openedFromMenu(args) ? BackTarget.MENU : BackTarget.NONE);
        return true;
    }

    public List<String> onTabComplete(
            CommandSender sender,
            String[] args
    ) {
        if (args.length != 1) {
            return List.of();
        }
        List<String> options = new ArrayList<>();
        if (sender.hasPermission("shotzokcore.challenges.admin")) {
            options.add("admin");
        }
        if (sender.hasPermission("shotzokcore.challenges.reload")) {
            options.add("reload");
        }
        String prefix = args[0].toLowerCase(Locale.ROOT);
        return options.stream()
                .filter(value -> value.startsWith(prefix))
                .toList();
    }

    public String pinnedScoreboardLine(Player player) {
        if (player == null || runtimeState != RuntimeState.READY) {
            return "";
        }
        ChallengeRuntimeView view = viewCache.get(player.getUniqueId());
        if (view == null) {
            refreshPlayer(player.getUniqueId(), false);
            return "";
        }
        // The full view, never the menu's truncated display; a pin belongs to
        // the current cycle, so a retained run pinned in its own cycle is not it.
        Optional<ChallengeRuntimeView.Entry> pinned = view.entries().stream()
                .filter(entry -> entry.progress().pinned()
                        && entry.progress().cycleId().equals(view.cycleId()))
                .findFirst();
        if (pinned.isEmpty()) {
            return "";
        }
        ChallengeRuntimeView.Entry entry = pinned.orElseThrow();
        String raw = config.view().getString(
                entry.progress().ready()
                        ? "pinning.ready-line"
                        : "pinning.line",
                entry.progress().ready()
                        ? "&d\u2691 %challenge%&7: &aCLAIM!"
                        : "&d\u2691 %challenge%&7: &f%progress%&7/%target%");
        return replace(raw, replacements(entry));
    }

    public CompletableFuture<ChallengeMutationResult>
            resetPlayerAndProgression(
            UUID playerId
    ) {
        Objects.requireNonNull(playerId, "playerId");
        ChallengePhase3Service currentStore = store;
        /*
         * These three used to share one message, and the rejection was returned
         * without logging anything. An operator seeing it had no way to tell a
         * disabled module from a wedged player, which is exactly how a disabled
         * module looked like a broken /adminwipe for every player at once.
         */
        if (runtimeState == RuntimeState.DISABLED) {
            return rejectReset(playerId, "CHALLENGES_DISABLED",
                    "Sell Challenges are disabled in challenges.yml, so their "
                            + "store is not open and player rows cannot be reset.");
        }
        if (currentStore == null || runtimeState != RuntimeState.READY) {
            return rejectReset(playerId, "CHALLENGES_NOT_READY",
                    "The Challenge store is not READY (state " + runtimeState
                            + ").");
        }
        if (!playerResets.add(playerId)) {
            return rejectReset(playerId, "RESET_ALREADY_IN_PROGRESS",
                    "A durable reset for this player is still in progress or "
                            + "awaiting recovery.");
        }
        UUID resetId = UUID.randomUUID();
        AtomicBoolean durablePrepared = new AtomicBoolean();
        return receipts.completedStreamHead()
                .thenCompose(sourceHead -> currentStore.preparePlayerReset(
                        resetId,
                        playerId,
                        sourceHead).thenCompose(result -> {
                    if (!success(result)) {
                        return CompletableFuture.completedFuture(result);
                    }
                    durablePrepared.set(true);
                    return executePreparedPlayerReset(
                            new ChallengePlayerResetSnapshot(
                                    resetId,
                                    playerId,
                                    sourceHead.sourceDatabaseId(),
                                    sourceHead.highWatermark(),
                                    false,
                                    Instant.now(),
                                    Optional.empty()));
                }))
                .whenComplete((result, failure) -> {
                    if (failure != null || !success(result)) {
                        if (!durablePrepared.get()) {
                            playerResets.remove(playerId);
                        } else {
                            schedulePlayerResetRecovery();
                        }
                        plugin.getLogger().warning(
                                "Challenge reset was retained/blocked for "
                                        + playerId + ": " + (failure == null
                                        ? result.failureCode()
                                        : unwrap(failure).getMessage()));
                    }
                });
    }

    /** Refuses a reset with a cause an operator can act on, and records it. */
    private CompletableFuture<ChallengeMutationResult> rejectReset(
            UUID playerId,
            String failureCode,
            String detail
    ) {
        plugin.getLogger().warning(
                "Refused Challenge reset for " + playerId + " ["
                        + failureCode + "]: " + detail);
        return CompletableFuture.failedFuture(
                new IllegalStateException(failureCode + ": " + detail));
    }

    /**
     * Whether a durable Challenge player reset can run right now.
     *
     * <p>False while the module is disabled: its store is never opened in that
     * state, so there is nothing to reset rather than something being broken.
     */
    public boolean playerResetAvailable() {
        return store != null && runtimeState == RuntimeState.READY;
    }

    /** Whether the owner has switched Sell Challenges off in challenges.yml. */
    public boolean disabledByConfig() {
        return runtimeState == RuntimeState.DISABLED;
    }

    private CompletableFuture<ChallengeMutationResult>
            executePreparedPlayerReset(
            ChallengePlayerResetSnapshot reset
    ) {
        playerResets.add(reset.playerId());
        awardProofVerified.remove(reset.playerId());
        return callMainFuture(() ->
                xpAwards.resetProgression(
                        reset.resetId(),
                        reset.playerId()))
                .thenCompose(saved -> saved
                        ? store.completePlayerReset(
                        reset.resetId(),
                        reset.playerId())
                        : CompletableFuture.completedFuture(
                        new ChallengeMutationResult(
                                ChallengePhase3Status.STORAGE_UNAVAILABLE,
                                "ADVANCEMENT_XP_RESET_NOT_DURABLE")))
                .whenComplete((result, failure) -> {
                    if (failure == null && success(result)) {
                        playerResets.remove(reset.playerId());
                        viewCache.remove(reset.playerId());
                        awardProofBlocked.remove(reset.playerId());
                    }
                });
    }

    private CompletableFuture<Void> recoverPendingPlayerResets() {
        return store.pendingPlayerResets(PENDING_RECOVERY_BATCH)
                .thenCompose(resets -> {
                    if (resets.size() >= PENDING_RECOVERY_BATCH) {
                        return CompletableFuture.failedFuture(
                                new IllegalStateException(
                                        "Challenge player reset recovery "
                                                + "exceeded its bounded "
                                                + "startup batch."));
                    }
                    List<CompletableFuture<ChallengeMutationResult>> recoveries =
                            new ArrayList<>(resets.size());
                    for (ChallengePlayerResetSnapshot reset : resets) {
                        recoveries.add(executePreparedPlayerReset(reset));
                    }
                    return CompletableFuture.allOf(
                                    recoveries.toArray(
                                            CompletableFuture[]::new))
                            .thenApply(ignored -> {
                                for (CompletableFuture<
                                        ChallengeMutationResult> recovery
                                        : recoveries) {
                                    ChallengeMutationResult result =
                                            recovery.getNow(null);
                                    if (!success(result)) {
                                        throw new IllegalStateException(
                                                "Challenge player reset "
                                                        + "recovery was "
                                                        + "retained ["
                                                        + (result == null
                                                        ? "NO_RESULT"
                                                        : result.failureCode())
                                                        + "].");
                                    }
                                }
                                return null;
                            });
                });
    }

    private void schedulePlayerResetRecovery() {
        if (closing
                || runtimeState != RuntimeState.READY
                || !resetRecoveryScheduled.compareAndSet(false, true)) {
            return;
        }
        plugin.getServer().getScheduler().runTaskLater(
                plugin,
                () -> {
                    resetRecoveryScheduled.set(false);
                    recoverPendingPlayerResets()
                        .whenComplete((ignored, failure) -> {
                            if (failure != null) {
                                plugin.getLogger().log(
                                        Level.WARNING,
                                        "Challenge player reset recovery "
                                                + "remains pending.",
                                        unwrap(failure));
                                schedulePlayerResetRecovery();
                            }
                        });
                },
                100L);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        if (runtimeState == RuntimeState.READY) {
            refreshPlayer(event.getPlayer().getUniqueId(), true);
            recoverClaimsFor(event.getPlayer());
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID playerId = event.getPlayer().getUniqueId();
        viewCache.remove(playerId);
        awardProofVerified.remove(playerId);
        awardProofBlocked.remove(playerId);
        awardProofChecks.remove(playerId);
    }

    void openMainMenu(Player player) {
        plugin.openMainMenu(player);
    }

    void runNextTick(Runnable action) {
        plugin.getServer().getScheduler().runTask(plugin, action);
    }

    void claim(
            Player player,
            String cycleId,
            String definitionId
    ) {
        if (runtimeState != RuntimeState.READY
                || playerResets.contains(player.getUniqueId())) {
            message(player, "unavailable", Map.of());
            return;
        }
        loadView(player.getUniqueId()).whenComplete((view, failure) ->
                runMain(() -> {
                    if (failure != null
                            || !player.isOnline()
                            || runtimeState != RuntimeState.READY
                            || playerResets.contains(
                            player.getUniqueId())) {
                        message(player, "claim-failed", Map.of());
                        return;
                    }
                    Optional<ChallengeRuntimeView.Entry> selected =
                            view.entries().stream()
                                    .filter(entry -> entry.definition().id()
                                            .equals(definitionId)
                                            && entry.progress().cycleId()
                                            .equals(cycleId))
                                    .findFirst();
                    if (selected.isEmpty()) {
                        message(player, "not-ready", Map.of(
                                "challenge", definitionId,
                                "progress", currencySymbol() + "0",
                                "target", currencySymbol() + "0"));
                        return;
                    }
                    prepareClaim(player, selected.orElseThrow());
                }));
    }

    void togglePin(
            Player player,
            String cycleId,
            String definitionId,
            BackTarget backTarget
    ) {
        BackTarget reopenTarget = backTarget == null
                ? BackTarget.NONE
                : backTarget;
        CycleRuntime runtime = currentCycle;
        if (runtime == null
                || !runtime.cycle().cycleId().equals(cycleId)
                || !runtime.activeIds().contains(definitionId)) {
            message(player, "unavailable", Map.of());
            return;
        }
        ChallengeRuntimeView cached = viewCache.get(player.getUniqueId());
        boolean alreadyPinned = cached != null
                && cached.entries().stream().anyMatch(entry ->
                entry.definition().id().equals(definitionId)
                        && entry.progress().cycleId().equals(cycleId)
                        && entry.progress().pinned());
        store.setPin(
                        player.getUniqueId(),
                        cycleId,
                        alreadyPinned
                                ? Optional.empty()
                                : Optional.of(definitionId))
                .whenComplete((result, failure) -> runMain(() -> {
                    if (failure != null || !success(result)) {
                        message(player, "unavailable", Map.of());
                        return;
                    }
                    message(
                            player,
                            alreadyPinned ? "unpinned" : "pinned",
                            Map.of(
                                    "challenge",
                                    definitionName(definitionId)));
                    play(player, "sounds.pin");
                    refreshPlayer(player.getUniqueId(), false)
                            .thenRun(() -> runMain(() -> {
                                if (player.isOnline()) {
                                    open(
                                            player,
                                            reopenTarget);
                                }
                            }));
                }));
    }

    void toggleActiveNow(
            Player player,
            String definitionId,
            int page
    ) {
        if (!adminMutationInFlight.compareAndSet(false, true)) {
            message(player, "admin-save-failed", Map.of());
            return;
        }
        CycleRuntime runtime = currentCycle;
        if (runtime == null
                || runtime.definitions().get(definitionId) == null) {
            adminMutationInFlight.set(false);
            message(player, "admin-not-found", Map.of());
            return;
        }
        SellChallengeDefinition definition =
                runtime.definitions().get(definitionId);
        Set<String> next = new HashSet<>(runtime.activeIds());
        boolean enabling = !next.remove(definitionId);
        if (enabling) {
            long categoryActive = next.stream()
                    .map(runtime.definitions()::get)
                    .filter(Objects::nonNull)
                    .filter(candidate -> candidate.category()
                            == definition.category())
                    .count();
            int maximum = selectionCount(definition.category());
            if (categoryActive >= maximum) {
                adminMutationInFlight.set(false);
                message(player, "admin-active-maximum", Map.of(
                        "category", definition.category().name()
                                .toLowerCase(Locale.ROOT),
                        "maximum", Integer.toString(maximum)));
                play(player, "sounds.admin-denied");
                return;
            }
            next.add(definitionId);
        }
        ChallengeSelectionEvent selection =
                ChallengeRuntimeCodec.selection(
                        runtime.cycle().cycleId(),
                        Instant.now(),
                        next.stream().sorted().toList());
        store.appendSelection(selection).whenComplete((result, failure) ->
                runMain(() -> {
                    adminMutationInFlight.set(false);
                    if (failure != null || !success(result)) {
                        message(player, "admin-save-failed", Map.of());
                        play(player, "sounds.admin-denied");
                        return;
                    }
                    currentCycle = new CycleRuntime(
                            runtime.cycle(),
                            selection,
                            runtime.definitions());
                    viewCache.clear();
                    message(
                            player,
                            enabling
                                    ? "admin-active-enabled"
                                    : "admin-active-disabled",
                            Map.of("challenge", definition.name()));
                    play(player, "sounds.admin-toggle");
                    if (player.isOnline()) {
                        adminMenu.open(player, page);
                    }
                }));
    }

    void toggleFuturePool(
            Player player,
            String definitionId,
            int page
    ) {
        if (!adminMutationInFlight.compareAndSet(false, true)) {
            message(player, "admin-save-failed", Map.of());
            return;
        }
        runAsync(() -> toggleFuturePoolFile(definitionId))
                .whenComplete((result, failure) -> runMain(() -> {
                    adminMutationInFlight.set(false);
                    if (failure != null || result == null
                            || result.status() == PoolToggleStatus.FAILED) {
                        message(player, "admin-save-failed", Map.of());
                        play(player, "sounds.admin-denied");
                        return;
                    }
                    if (result.status()
                            == PoolToggleStatus.MINIMUM_REQUIRED) {
                        message(player, "admin-minimum-required", Map.of(
                                "category",
                                result.definition().category().name()
                                        .toLowerCase(Locale.ROOT),
                                "required",
                                Integer.toString(selectionCount(
                                        result.definition().category()))));
                        play(player, "sounds.admin-denied");
                        return;
                    }
                    if (result.status()
                            == PoolToggleStatus.SCHEDULE_CONFLICT
                            || !sameSchedule(config, result.config())) {
                        message(
                                player,
                                "schedule-change-rejected",
                                Map.of());
                        play(player, "sounds.admin-denied");
                        plugin.getLogger().warning(
                                "Rejected Challenge future-pool edit because "
                                        + "the on-disk reset schedule differs "
                                        + "from immutable runtime history.");
                        return;
                    }
                    this.config = result.config();
                    this.schedule = new SellChallengeSchedule(
                            result.config().zone(),
                            result.config().resetTime());
                    message(
                            player,
                            result.definition().enabled()
                                    ? "admin-enabled"
                                    : "admin-disabled",
                            Map.of(
                                    "challenge",
                                    result.definition().name()));
                    play(player, "sounds.admin-toggle");
                    if (player.isOnline()) {
                        adminMenu.open(player, page);
                    }
                }));
    }

    YamlConfiguration configView() {
        SellChallengeConfig current = config;
        return current == null
                ? new YamlConfiguration()
                : current.view();
    }

    List<SellChallengeDefinition> configuredDefinitions() {
        SellChallengeConfig current = config;
        return current == null ? List.of() : current.definitions();
    }

    Set<String> activeDefinitionIds() {
        CycleRuntime runtime = currentCycle;
        return runtime == null ? Set.of() : runtime.activeIds();
    }

    int selectionCount(ChallengeCategory category) {
        SellChallengeConfig current = config;
        return current == null
                ? 0
                : current.selectionCounts().getOrDefault(category, 0);
    }

    String remaining() {
        SellChallengeSchedule current = schedule;
        return current == null
                ? ""
                : current.remaining(
                        Instant.now(),
                        configView().getString(
                                "gui.reset-format",
                                SellChallengeSchedule.DEFAULT_REMAINING_FORMAT));
    }

    String currencySymbol() {
        return plugin.sellCurrencySymbol();
    }

    long effectiveChallengeXp(Player player, long baseXp) {
        return xpAwards.effectiveXp(player, baseXp);
    }

    private void startPolling() {
        if (closing || pollTask != null) {
            return;
        }
        nextPollAtNanos = System.nanoTime();
        pollTask = plugin.getServer().getScheduler().runTaskTimer(
                plugin,
                this::pollTick,
                1L,
                20L);
    }

    private void pollTick() {
        if (runtimeState != RuntimeState.READY
                || closing
                || System.nanoTime() < nextPollAtNanos
                || !pollInFlight.compareAndSet(false, true)) {
            return;
        }
        // pollInFlight is already claimed, so a synchronous throw (for example
        // from the cycle computation) must become a failed future: escaping
        // here left the flag set and stalled the consumer until restart.
        CompletableFuture<CycleRuntime> cycle;
        try {
            cycle = ensureCurrentCycle();
        } catch (RuntimeException synchronousFailure) {
            cycle = CompletableFuture.failedFuture(synchronousFailure);
        }
        cycle
                .thenCompose(ignored -> pollBatch())
                .whenComplete((processed, failure) -> {
                    long delay = failure == null
                            ? (processed != null
                            && processed >= config.consumerBatchSize()
                            ? 0L
                            : config.idleDelayMillis())
                            : config.retryDelayMillis();
                    nextPollAtNanos = System.nanoTime()
                            + delay * 1_000_000L;
                    pollInFlight.set(false);
                    if (failure != null) {
                        logConsumerFailure(unwrap(failure));
                    }
                });
    }

    private CompletableFuture<Integer> pollBatch() {
        return receipts.completedStreamHead().thenCompose(head ->
                store.bindSource(head, activationCutoff)
                        .thenCompose(stream -> {
                            if (stream.state()
                                    != ChallengePhase3State.READY) {
                                return CompletableFuture.failedFuture(
                                        new IllegalStateException(
                                                "Challenge sell stream failed: "
                                                        + stream.failureCode()));
                            }
                            return receipts.replayCompleted(
                                            stream.cursor(),
                                            config.consumerBatchSize())
                                    /*
                                     * A Sell may commit after the first head read but
                                     * before replay executes on the Money queue. Refresh
                                     * the head after obtaining the page so every returned
                                     * sequence is covered by the durable source proof.
                                     */
                                    .thenCompose(events ->
                                            receipts.completedStreamHead()
                                                    .thenCompose(refreshedHead ->
                                                            store.bindSource(
                                                                            refreshedHead,
                                                                            activationCutoff)
                                                                    .thenCompose(
                                                                            ignored ->
                                                                                    consumeSequentially(
                                                                                            refreshedHead,
                                                                                            events,
                                                                                            0))));
                        }));
    }

    private CompletableFuture<Integer> consumeSequentially(
            CompletedSellStreamHead head,
            List<CompletedSellOutboxEvent> events,
            int index
    ) {
        if (index >= events.size()) {
            return CompletableFuture.completedFuture(events.size());
        }
        CompletedSellOutboxEvent event = events.get(index);
        return ensureCycleForReceipt(event)
                .thenCompose(ignored -> store.consume(head, event))
                .thenCompose(decision -> {
                    onReceiptDecision(event, decision);
                    return consumeSequentially(head, events, index + 1);
                });
    }

    /**
     * Installs the current cycle before a receipt that belongs to it.
     *
     * <p>The poll checks the cycle once, at its start. A sale completed just
     * after the daily reset can be consumed by a poll that began before it, and
     * the store permanently records a receipt with no persisted cycle as
     * {@code NO_PERSISTED_CYCLE}. That is right for an entirely missed historic
     * cycle, never for the cycle that is current now, so that one is installed
     * first. Receipts from other cycles are left to the store unchanged.
     */
    private CompletableFuture<?> ensureCycleForReceipt(
            CompletedSellOutboxEvent event
    ) {
        Instant completedAt = event.receipt().completedAt();
        CycleRuntime cached = currentCycle;
        if (cached != null
                && !completedAt.isBefore(cached.cycle().startInclusive())
                && completedAt.isBefore(cached.cycle().endExclusive())) {
            return CompletableFuture.completedFuture(null);
        }
        SellChallengeSchedule policySchedule = scheduleFor(config);
        if (!policySchedule.cycle(completedAt).id().equals(
                policySchedule.cycle(Instant.now()).id())) {
            return CompletableFuture.completedFuture(null);
        }
        return ensureCurrentCycle();
    }

    private void onReceiptDecision(
            CompletedSellOutboxEvent event,
            ChallengeReceiptDecision decision
    ) {
        if (decision.disposition()
                == ChallengeReceiptDisposition.QUARANTINED) {
            plugin.getLogger().warning(
                    "SECURITY: Quarantined completed-sell outbox sequence "
                            + event.sequence() + " for reason "
                            + decision.reasonCode() + ".");
            return;
        }
        if (decision.disposition() == ChallengeReceiptDisposition.APPLIED
                && !decision.replay()) {
            refreshPlayer(event.receipt().playerId(), true, true);
        }
    }

    private CompletableFuture<ChallengeStreamStateSnapshot> bindSource() {
        return receipts.completedStreamHead().thenCompose(head ->
                store.streamState().thenCompose(existing -> {
                    long cutoff = existing
                            .map(ChallengeStreamStateSnapshot::activationCutoff)
                            .orElse(head.highWatermark());
                    activationCutoff = cutoff;
                    return store.bindSource(head, cutoff);
                })).thenCompose(stream -> stream.state()
                == ChallengePhase3State.READY
                ? CompletableFuture.completedFuture(stream)
                : CompletableFuture.failedFuture(
                new IllegalStateException(
                        "Challenge sell stream binding failed: "
                                + stream.failureCode())));
    }

    private synchronized CompletableFuture<CycleRuntime>
            ensureCurrentCycle() {
        Instant now = Instant.now();
        SellChallengeConfig policy = config;
        SellChallengeSchedule policySchedule = scheduleFor(policy);
        SellChallengeSchedule.Cycle desired = policySchedule.cycle(now);
        CycleRuntime cached = currentCycle;
        if (cached != null
                && cached.cycle().cycleId().equals(desired.id())
                && cached.cycle().startInclusive().equals(desired.start())
                && cached.cycle().endExclusive().equals(desired.end())
                && !now.isBefore(cached.cycle().startInclusive())
                && now.isBefore(cached.cycle().endExclusive())
                && cached.selection().effectiveAt().compareTo(now) <= 0) {
            return CompletableFuture.completedFuture(cached);
        }
        return ensureCycleAt(now, policy).thenApply(runtime -> {
            if (!runtime.cycle().cycleId().equals(desired.id())
                    || !runtime.cycle().startInclusive().equals(desired.start())
                    || !runtime.cycle().endExclusive().equals(desired.end())) {
                throw new IllegalStateException(
                        "Configured Challenge reset schedule conflicts with "
                                + "the immutable persisted current cycle.");
            }
            currentCycle = runtime;
            viewCache.clear();
            return runtime;
        });
    }

    private CompletableFuture<CycleRuntime> ensureCycleAt(
            Instant timestamp,
            SellChallengeConfig policy
    ) {
        SellChallengeSchedule policySchedule = scheduleFor(policy);
        return store.cycleAt(timestamp).thenCompose(existing -> {
            if (existing.isPresent()) {
                ChallengeCycleSnapshot cycle = existing.orElseThrow();
                return store.effectiveSelection(
                                cycle.cycleId(),
                                timestamp)
                        .thenCompose(selection -> selection.isPresent()
                                ? CompletableFuture.completedFuture(
                                runtime(
                                        cycle,
                                        selection.orElseThrow()))
                                : installInitialSelection(cycle, policy));
            }
            SellChallengeSchedule.Cycle scheduled =
                    policySchedule.cycle(timestamp);
            SellChallengeSchedule.Cycle present =
                    policySchedule.cycle(Instant.now());
            if (!scheduled.id().equals(present.id())) {
                return CompletableFuture.failedFuture(
                        new IllegalStateException(
                                "Missing historic Challenge cycle "
                                        + scheduled.id()
                                        + "; receipt attribution is blocked."));
            }
            ChallengeCycleSnapshot cycle =
                    ChallengeRuntimeCodec.cycle(policy, scheduled);
            if (!policyMatches(cycle, policy.fingerprint())) {
                return CompletableFuture.failedFuture(
                        new IllegalStateException(
                                "Challenge cycle policy capture changed "
                                        + "before atomic installation."));
            }
            ChallengeSelectionEvent selection =
                    initialSelection(cycle, policy, policySchedule);
            return store.installCycleWithSelection(cycle, selection)
                    .thenCompose(result -> success(result)
                            ? store.effectiveSelection(
                            cycle.cycleId(),
                            cycle.startInclusive())
                            : CompletableFuture.failedFuture(
                            new IllegalStateException(
                                    "Could not atomically install Challenge "
                                            + "cycle and selection: "
                                            + result.failureCode())))
                    .thenCompose(storedSelection -> storedSelection
                            .map(value -> CompletableFuture.completedFuture(
                                    runtime(cycle, value)))
                            .orElseGet(() -> CompletableFuture.failedFuture(
                                    new IllegalStateException(
                                            "Atomic Challenge selection did "
                                                    + "not survive its "
                                                    + "transaction."))));
        });
    }

    private CompletableFuture<CycleRuntime> installInitialSelection(
            ChallengeCycleSnapshot cycle,
            SellChallengeConfig policy
    ) {
        if (!policyMatches(cycle, policy.fingerprint())) {
            return CompletableFuture.failedFuture(
                    new IllegalStateException(
                            "A persisted Challenge cycle has no selection and "
                                    + "its immutable policy differs from the "
                                    + "current configuration; retroactive "
                                    + "selection recovery is blocked."));
        }
        ChallengeSelectionEvent selection = initialSelection(
                cycle,
                policy,
                scheduleFor(policy));
        return store.appendSelection(selection)
                .thenCompose(result -> success(result)
                        ? store.effectiveSelection(
                        cycle.cycleId(),
                        cycle.startInclusive())
                        : CompletableFuture.failedFuture(
                        new IllegalStateException(
                                "Could not install Challenge selection: "
                                        + result.failureCode())))
                .thenCompose(storedSelection -> storedSelection
                        .map(value -> CompletableFuture.completedFuture(
                                runtime(cycle, value)))
                        .orElseGet(() -> CompletableFuture.failedFuture(
                                new IllegalStateException(
                                "Challenge selection did not "
                                                + "survive its transaction."))));
    }

    private ChallengeSelectionEvent initialSelection(
            ChallengeCycleSnapshot cycle,
            SellChallengeConfig policy,
            SellChallengeSchedule policySchedule
    ) {
        if (!policyMatches(cycle, policy.fingerprint())) {
            throw new IllegalStateException(
                    "Challenge selection policy does not match its cycle.");
        }
        List<String> selected = policySchedule.select(
                        new SellChallengeSchedule.Cycle(
                                cycle.cycleId(),
                                cycle.startInclusive(),
                                cycle.endExclusive()),
                        policy)
                .stream()
                .map(SellChallengeDefinition::id)
                .sorted()
                .toList();
        return ChallengeRuntimeCodec.selection(
                cycle.cycleId(),
                cycle.startInclusive(),
                selected);
    }

    private static SellChallengeSchedule scheduleFor(
            SellChallengeConfig policy
    ) {
        Objects.requireNonNull(policy, "policy");
        return new SellChallengeSchedule(
                policy.zone(),
                policy.resetTime());
    }

    static boolean policyMatches(
            ChallengeCycleSnapshot cycle,
            String configuredFingerprint
    ) {
        if (cycle == null
                || configuredFingerprint == null
                || !configuredFingerprint.matches("[0-9a-f]{64}")) {
            return false;
        }
        return MessageDigest.isEqual(
                HexFormat.of().parseHex(configuredFingerprint),
                cycle.policySha256());
    }

    private CycleRuntime runtime(
            ChallengeCycleSnapshot cycle,
            ChallengeSelectionEvent selection
    ) {
        Map<String, SellChallengeDefinition> definitions = new HashMap<>();
        for (ChallengeSellDefinition stored : cycle.definitions()) {
            SellChallengeDefinition display = displayDefinition(stored);
            definitions.put(display.id(), display);
        }
        return new CycleRuntime(cycle, selection, Map.copyOf(definitions));
    }

    private SellChallengeDefinition displayDefinition(
            ChallengeSellDefinition stored
    ) {
        Optional<SellChallengeDefinition> configured =
                config.definitions().stream()
                        .filter(definition -> definition.id()
                                .equals(stored.definitionId()))
                        .findFirst();
        Set<Material> materials = stored.materialKeys().stream()
                .map(this::material)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        MoneyAmount target = MoneyAmount.ofCents(stored.targetCents());
        if (configured.isPresent()) {
            SellChallengeDefinition current = configured.orElseThrow();
            boolean economicsMatch = current.target().equals(target)
                    && current.baseXp() == stored.baseXp()
                    && current.sellMaterials().equals(materials);
            return new SellChallengeDefinition(
                    current.id(),
                    current.key(),
                    current.category(),
                    current.enabled(),
                    current.name(),
                    economicsMatch
                            ? current.objective()
                            : "Earn %target% by selling %material%",
                    current.icon(),
                    materials,
                    target,
                    stored.baseXp(),
                    HexFormat.of().formatHex(
                            stored.definitionSha256()));
        }
        ChallengeCategory category =
                category(stored.definitionId());
        String key = stored.definitionId().substring(
                stored.definitionId().indexOf('_') + 1);
        Material icon = materials.stream()
                .sorted(Comparator.comparing(Material::name))
                .findFirst()
                .orElse(Material.PAPER);
        return new SellChallengeDefinition(
                stored.definitionId(),
                key,
                category,
                true,
                title(key),
                "Earn %target% by selling %material%",
                icon,
                materials,
                target,
                stored.baseXp(),
                HexFormat.of().formatHex(stored.definitionSha256()));
    }

    private CompletableFuture<ChallengeRuntimeView> loadView(UUID playerId) {
        return ensureCurrentCycle().thenCompose(runtime ->
                store.progress(playerId, runtime.cycle().cycleId())
                        .thenCombine(
                                store.claimableProgress(
                                        playerId,
                                        HISTORIC_CLAIMABLE_BATCH),
                                (progress, claimable) -> new ViewInputs(
                                        runtime,
                                        progress,
                                        claimable))
                        .thenCompose(inputs -> buildCombinedView(
                                playerId,
                                inputs)))
                .thenApply(view -> {
                    viewCache.put(playerId, view);
                    return view;
                });
    }

    private CompletableFuture<ChallengeRuntimeView> buildCombinedView(
            UUID playerId,
            ViewInputs inputs
    ) {
        /*
         * The view is never truncated here. It used to list historic claimable
         * runs first and cut the list at the menu size, so every retained run
         * hid one of today's Challenges from the menu, the pinned scoreboard
         * line and auto-claim. Today's entries now always come first and the
         * menu alone decides what fits (ChallengeViewLayout).
         */
        CycleRuntime runtime = inputs.runtime();
        ChallengeRuntimeView current = buildView(
                playerId,
                runtime,
                inputs.currentProgress());
        List<ChallengeRuntimeView.Entry> inactive = new ArrayList<>();
        for (ChallengeProgressSnapshot snapshot
                : ChallengeViewLayout.inactiveCurrentClaimables(
                current.cycleId(),
                runtime.activeIds(),
                inputs.claimableProgress())) {
            SellChallengeDefinition definition =
                    runtime.definitions().get(snapshot.definitionId());
            if (definition == null) {
                return CompletableFuture.failedFuture(
                        new IllegalStateException(
                                "Claimable Challenge progress references "
                                        + "missing definition "
                                        + snapshot.definitionId() + "."));
            }
            inactive.add(new ChallengeRuntimeView.Entry(
                    definition,
                    snapshot,
                    pendingClaims.containsKey(new PendingKey(
                            playerId,
                            snapshot.cycleId(),
                            snapshot.definitionId())),
                    false));
        }
        List<ChallengeProgressSnapshot> historic =
                ChallengeViewLayout.historicClaimables(
                        current.cycleId(),
                        inputs.claimableProgress());
        return historicEntries(playerId, historic, 0, new ArrayList<>())
                .thenApply(previous -> new ChallengeRuntimeView(
                        current.cycleId(),
                        current.remaining(),
                        ChallengeViewLayout.combine(
                                current.entries(),
                                inactive,
                                previous)));
    }

    private CompletableFuture<List<ChallengeRuntimeView.Entry>>
            historicEntries(
                    UUID playerId,
                    List<ChallengeProgressSnapshot> progress,
                    int index,
                    List<ChallengeRuntimeView.Entry> result
            ) {
        if (index >= progress.size()) {
            return CompletableFuture.completedFuture(List.copyOf(result));
        }
        ChallengeProgressSnapshot snapshot = progress.get(index);
        return store.cycle(snapshot.cycleId()).thenCompose(cycle -> {
            if (cycle.isEmpty()) {
                return CompletableFuture.failedFuture(
                        new IllegalStateException(
                                "Claimable Challenge progress references "
                                        + "missing cycle "
                                        + snapshot.cycleId() + "."));
            }
            Optional<ChallengeSellDefinition> stored =
                    cycle.orElseThrow().definitions().stream()
                            .filter(definition ->
                                    definition.definitionId().equals(
                                            snapshot.definitionId()))
                            .findFirst();
            if (stored.isEmpty()) {
                return CompletableFuture.failedFuture(
                        new IllegalStateException(
                                "Claimable Challenge progress references "
                                        + "missing definition "
                                        + snapshot.definitionId() + "."));
            }
            result.add(new ChallengeRuntimeView.Entry(
                    displayDefinition(stored.orElseThrow()),
                    snapshot,
                    pendingClaims.containsKey(new PendingKey(
                            playerId,
                            snapshot.cycleId(),
                            snapshot.definitionId())),
                    false));
            return historicEntries(
                    playerId,
                    progress,
                    index + 1,
                    result);
        });
    }

    private ChallengeRuntimeView buildView(
            UUID playerId,
            CycleRuntime runtime,
            List<ChallengeProgressSnapshot> progress
    ) {
        Map<String, ChallengeProgressSnapshot> byDefinition =
                progress.stream().collect(java.util.stream.Collectors.toMap(
                        ChallengeProgressSnapshot::definitionId,
                        value -> value));
        List<ChallengeRuntimeView.Entry> entries = new ArrayList<>();
        for (String definitionId : runtime.selection()
                .activeDefinitionIds()) {
            SellChallengeDefinition definition =
                    runtime.definitions().get(definitionId);
            if (definition == null) {
                throw new IllegalStateException(
                        "Persisted Challenge selection references "
                                + "an unknown definition.");
            }
            ChallengeProgressSnapshot snapshot =
                    byDefinition.getOrDefault(
                            definitionId,
                            new ChallengeProgressSnapshot(
                                    playerId,
                                    runtime.cycle().cycleId(),
                                    definitionId,
                                    0L,
                                    0L,
                                    definition.target().cents(),
                                    0L,
                                    0L,
                                    false,
                                    0L));
            entries.add(new ChallengeRuntimeView.Entry(
                    definition,
                    snapshot,
                    pendingClaims.containsKey(new PendingKey(
                            playerId,
                            snapshot.cycleId(),
                            definitionId)),
                    true));
        }
        return new ChallengeRuntimeView(
                runtime.cycle().cycleId(),
                remaining(),
                entries);
    }

    private CompletableFuture<ChallengeRuntimeView> refreshPlayer(
            UUID playerId,
            boolean autoClaim
    ) {
        return refreshPlayer(playerId, autoClaim, false);
    }

    private CompletableFuture<ChallengeRuntimeView> refreshPlayer(
            UUID playerId,
            boolean autoClaim,
            boolean notifyReady
    ) {
        ChallengeRuntimeView before = viewCache.get(playerId);
        return loadView(playerId).whenComplete((view, failure) -> {
            if (failure != null) {
                logConsumerFailure(unwrap(failure));
                return;
            }
            if (autoClaim || notifyReady) {
                runMain(() -> {
                    Player player = plugin.getServer().getPlayer(playerId);
                    if (player == null || !player.isOnline()) {
                        return;
                    }
                    if (notifyReady) {
                        view.entries().stream()
                                .filter(entry -> entry.progress().ready())
                                .filter(entry -> !wasReady(
                                        before,
                                        entry.progress()))
                                .findFirst()
                                .ifPresent(entry -> {
                                    message(
                                            player,
                                            "ready-to-claim",
                                            replacements(entry));
                                    play(player, "sounds.ready");
                                });
                    }
                    /*
                     * Auto-claim only runs against a verified award proof. An
                     * unverified proof is normal right after an award (it is
                     * dropped while the Key deposit is applied) and is not a
                     * player-facing failure; reconcileAwardProof re-runs
                     * auto-claim from its newlyVerified branch.
                     */
                    if (autoClaim
                            && !playerResets.contains(playerId)
                            && awardProofVerified.contains(playerId)
                            && !awardProofBlocked.contains(playerId)
                            && plugin.challengeAutoClaimAvailable(player)
                            && plugin.challengeAutoClaimEnabled(playerId)) {
                        view.entries().stream()
                                .filter(entry ->
                                        entry.progress().ready()
                                                && !entry.claimPending())
                                .findFirst()
                                .ifPresent(entry ->
                                        prepareClaim(player, entry));
                    }
                });
            }
        });
    }

    private static boolean wasReady(
            ChallengeRuntimeView before,
            ChallengeProgressSnapshot progress
    ) {
        return before != null && before.entries().stream().anyMatch(entry ->
                entry.progress().cycleId().equals(progress.cycleId())
                        && entry.progress().definitionId().equals(
                        progress.definitionId())
                        && entry.progress().ready());
    }

    private void prepareClaim(
            Player player,
            ChallengeRuntimeView.Entry entry
    ) {
        UUID playerId = player.getUniqueId();
        ChallengeProgressSnapshot progress = entry.progress();
        Map<String, String> values = replacements(entry);
        PendingKey key = new PendingKey(
                playerId,
                progress.cycleId(),
                progress.definitionId());
        switch (claimGate(
                playerResets.contains(playerId)
                        || awardProofBlocked.contains(playerId),
                pendingClaims.containsKey(key),
                awardProofVerified.contains(playerId),
                progress.ready())) {
            case FAILED -> {
                message(player, "claim-failed", values);
                recoverClaimsFor(player);
                return;
            }
            case PENDING -> {
                message(player, "claim-pending", values);
                recoverClaimsFor(player);
                return;
            }
            case NOT_READY -> {
                message(player, "not-ready", values);
                return;
            }
            case PREPARE -> {
                // Continue below.
            }
        }
        long claimedRun;
        try {
            claimedRun = Math.addExact(progress.claimedRuns(), 1L);
        } catch (ArithmeticException exception) {
            message(player, "claim-failed", values);
            return;
        }
        long adjustedXp = effectiveChallengeXp(
                player,
                entry.definition().baseXp());
        if (adjustedXp <= 0L) {
            message(player, "claim-failed", values);
            return;
        }
        UUID claimId = ChallengeRuntimeCodec.claimId(
                player.getUniqueId(),
                progress.cycleId(),
                progress.definitionId(),
                claimedRun);
        ChallengeClaimRequest request = new ChallengeClaimRequest(
                claimId,
                player.getUniqueId(),
                progress.cycleId(),
                progress.definitionId(),
                adjustedXp,
                ChallengeRuntimeCodec.adjustment(
                        player.getUniqueId(),
                        progress.cycleId(),
                        progress.definitionId(),
                        claimedRun,
                        entry.definition().baseXp(),
                        adjustedXp));
        store.prepareClaim(request).whenComplete((result, failure) ->
                runMain(() -> handlePreparedClaim(
                        player,
                        entry,
                        result,
                        failure)));
    }

    enum ClaimGate {
        FAILED,
        PENDING,
        NOT_READY,
        PREPARE
    }

    /**
     * Decides what a claim click does before anything is written.
     *
     * <p>A pending claim for the same entry is checked before the award proof:
     * the proof is deliberately dropped while that very claim is applied, so a
     * rapid second click is a pending claim, not a failure. A reset in flight
     * or a blocked proof still fails first.
     */
    static ClaimGate claimGate(
            boolean resetOrBlocked,
            boolean pending,
            boolean proofVerified,
            boolean ready
    ) {
        if (resetOrBlocked) {
            return ClaimGate.FAILED;
        }
        if (pending) {
            return ClaimGate.PENDING;
        }
        if (!proofVerified) {
            return ClaimGate.FAILED;
        }
        return ready ? ClaimGate.PREPARE : ClaimGate.NOT_READY;
    }

    private void handlePreparedClaim(
            Player player,
            ChallengeRuntimeView.Entry entry,
            ChallengeClaimResult result,
            Throwable failure
    ) {
        if (failure != null || result == null) {
            message(player, "claim-failed", replacements(entry));
            return;
        }
        if ((result.status() == ChallengePhase3Status.PREPARED
                || result.status()
                == ChallengePhase3Status.ALREADY_PREPARED
                || result.status() == ChallengePhase3Status.IN_FLIGHT)
                && result.claim().isPresent()) {
            ChallengeClaimSnapshot claim = result.claim().orElseThrow();
            pendingClaims.put(
                    new PendingKey(
                            claim.playerId(),
                            claim.cycleId(),
                            claim.definitionId()),
                    claim);
            applyPreparedClaim(claim);
            message(player, "claim-pending", replacements(entry));
            return;
        }
        if (result.status() == ChallengePhase3Status.NOT_READY) {
            message(player, "not-ready", replacements(entry));
        } else {
            message(player, "claim-failed", replacements(entry));
        }
    }

    private CompletableFuture<Void> recoverPendingClaims() {
        return store.pendingClaims(PENDING_RECOVERY_BATCH)
                .thenAccept(claims -> {
                    for (ChallengeClaimSnapshot claim : claims) {
                        pendingClaims.put(
                                new PendingKey(
                                        claim.playerId(),
                                        claim.cycleId(),
                                        claim.definitionId()),
                                claim);
                    }
                });
    }

    private void recoverClaimsFor(Player player) {
        if (closing
                || runtimeState != RuntimeState.READY
                || player == null
                || !player.isOnline()) {
            return;
        }
        UUID playerId = player.getUniqueId();
        if (playerResets.contains(playerId)) {
            return;
        }
        store.pendingClaims(playerId, 1)
                .whenComplete((claims, failure) -> runMain(() -> {
                    if (failure != null || claims == null) {
                        logConsumerFailure(failure == null
                                ? new IllegalStateException(
                                "Pending Challenge claim query was empty.")
                                : unwrap(failure));
                        scheduleClaimRecovery(playerId);
                        return;
                    }
                    if (claims.isEmpty()) {
                        reconcileAwardProof(player);
                        return;
                    }
                    ChallengeClaimSnapshot claim = claims.getFirst();
                    pendingClaims.put(
                            new PendingKey(
                                    claim.playerId(),
                                    claim.cycleId(),
                                    claim.definitionId()),
                            claim);
                    applyPreparedClaim(claim);
                }));
    }

    private void applyPreparedClaim(ChallengeClaimSnapshot claim) {
        if (playerResets.contains(claim.playerId())
                || !claimApplications.add(claim.playerId())) {
            return;
        }
        awardProofVerified.remove(claim.playerId());
        runMain(() -> {
            if (closing
                    || runtimeState != RuntimeState.READY
                    || playerResets.contains(claim.playerId())) {
                claimApplications.remove(claim.playerId());
                return;
            }
            Player player = plugin.getServer().getPlayer(claim.playerId());
            if (player == null || !player.isOnline()) {
                claimApplications.remove(claim.playerId());
                return;
            }
            ChallengeXpAwardRequest request =
                    new ChallengeXpAwardRequest(
                            claim.claimId(),
                            claim.playerId(),
                            claim.awardSequence(),
                            claim.previousAwardChainSha256(),
                            claim.awardChainSha256(),
                            claim.adjustedXp());
            xpAwards.apply(player, request)
                    .whenComplete((award, failure) -> {
                        if (failure != null || award == null) {
                            claimApplications.remove(claim.playerId());
                            logConsumerFailure(failure == null
                                    ? new IllegalStateException(
                                    "Challenge XP award returned no result.")
                                    : unwrap(failure));
                            scheduleClaimRecovery(claim.playerId());
                            return;
                        }
                        onAwardPersisted(player, claim, award);
                    });
        });
    }

    private void onAwardPersisted(
            Player player,
            ChallengeClaimSnapshot claim,
            ChallengeXpAwardResult award
    ) {
        if (award.status() != ChallengeXpAwardStatus.APPLIED
                && award.status()
                != ChallengeXpAwardStatus.ALREADY_APPLIED) {
            claimApplications.remove(claim.playerId());
            if (award.status() == ChallengeXpAwardStatus.CONFLICT) {
                plugin.getLogger().severe(
                        "SECURITY: Challenge XP award conflict for claim "
                                + claim.claimId() + ": "
                                + award.failureCode() + ".");
            } else if (award.status() == ChallengeXpAwardStatus.REJECTED) {
                /*
                 * The Keys provider kept refusing this deposit. Nothing was
                 * paid and the award leg already logged it once; retrying on a
                 * timer would only repeat two fsynced saves forever. The claim
                 * stays PREPARED and is retried after a restart.
                 */
                runMain(() -> {
                    if (player.isOnline()) {
                        message(player, "claim-failed", Map.of(
                                "challenge",
                                definitionName(claim.definitionId()),
                                "keys", Long.toString(claim.adjustedXp()),
                                "xp", Long.toString(claim.adjustedXp())));
                    }
                });
            } else {
                scheduleClaimRecovery(claim.playerId());
            }
            return;
        }
        byte[] receipt = award.awardReceiptSha256().orElseThrow();
        store.acknowledgeClaim(new ChallengeClaimAcknowledgement(
                        claim.claimId(),
                        award.operationId(),
                        award.awardSequence(),
                        award.awardChainSha256(),
                        receipt))
                .whenComplete((ack, failure) -> runMain(() -> {
                    claimApplications.remove(claim.playerId());
                    if (failure != null || ack == null) {
                        logConsumerFailure(failure == null
                                ? new IllegalStateException(
                                "Challenge claim acknowledgement was empty.")
                                : unwrap(failure));
                        scheduleClaimRecovery(claim.playerId());
                        return;
                    }
                    if (ack.status() == ChallengePhase3Status.ACKED
                            || ack.status()
                            == ChallengePhase3Status.ALREADY_ACKED) {
                        pendingClaims.remove(new PendingKey(
                                claim.playerId(),
                                claim.cycleId(),
                                claim.definitionId()));
                        /*
                         * No auto-claim here: the award proof was dropped for
                         * this application, so prepareClaim would refuse with a
                         * spurious claim-failed. The re-verification below
                         * triggers auto-claim once the proof matches again.
                         */
                        refreshPlayer(claim.playerId(), false);
                        if (player.isOnline()) {
                            reconcileAwardProof(player);
                        }
                    }
                    if (ack.status() == ChallengePhase3Status.ACKED
                            && player.isOnline()) {
                        xpAwards.sendFeedback(player, award);
                        message(player, "claimed", Map.of(
                                "xp", Long.toString(claim.adjustedXp()),
                                "keys", Long.toString(claim.adjustedXp()),
                                "challenge",
                                definitionName(claim.definitionId())));
                        play(player, "sounds.complete");
                    }
                    if (ack.status() == ChallengePhase3Status.ACKED
                            || ack.status()
                            == ChallengePhase3Status.ALREADY_ACKED) {
                        recoverClaimsFor(player);
                    } else {
                        plugin.getLogger().severe(
                                "SECURITY: Challenge XP claim acknowledgement "
                                        + "was rejected for " + claim.claimId()
                                        + " with status " + ack.status()
                                        + " and code " + ack.failureCode() + ".");
                    }
                }));
    }

    private void reconcileAwardProof(Player player) {
        if (closing
                || runtimeState != RuntimeState.READY
                || player == null
                || !player.isOnline()
                || playerResets.contains(player.getUniqueId())) {
            return;
        }
        UUID playerId = player.getUniqueId();
        if (!awardProofChecks.add(playerId)) {
            return;
        }
        store.latestAcknowledgedClaim(playerId)
                .whenComplete((acknowledged, failure) -> runMain(() -> {
                    awardProofChecks.remove(playerId);
                    if (failure != null
                            || acknowledged == null
                            || !player.isOnline()) {
                        awardProofVerified.remove(playerId);
                        if (failure != null) {
                            logConsumerFailure(unwrap(failure));
                            scheduleClaimRecovery(playerId);
                        }
                        return;
                    }
                    Optional<ChallengeXpAwardExpectation> expectation =
                            acknowledged.map(claim ->
                                    new ChallengeXpAwardExpectation(
                                            claim.awardSequence(),
                                            claim.awardChainSha256(),
                                            claim.awardOperationId()
                                                    .orElseThrow(),
                                            claim.awardReceiptSha256()
                                                    .orElseThrow()));
                    if (xpAwards.matchesDurableProof(
                            player,
                            expectation)) {
                        boolean newlyVerified =
                                awardProofVerified.add(playerId);
                        awardProofBlocked.remove(playerId);
                        if (newlyVerified) {
                            refreshPlayer(playerId, true);
                        }
                        return;
                    }
                    awardProofVerified.remove(playerId);
                    if (awardProofBlocked.add(playerId)) {
                        plugin.getLogger().severe(
                                "SECURITY: Blocked Challenge XP claims for "
                                        + playerId + " because the durable "
                                        + "AdvancementXP award proof does not "
                                        + "match the latest acknowledged "
                                        + "Challenge claim. Restore the "
                                        + "matching player-data backup or "
                                        + "perform a reviewed recovery.");
                    }
                }));
    }

    private void scheduleClaimRecovery(UUID playerId) {
        runMain(() -> {
            if (closing || runtimeState != RuntimeState.READY) {
                return;
            }
            long delayTicks = Math.max(
                    1L,
                    Math.min(
                            20L * 60L,
                            (config.retryDelayMillis() + 49L) / 50L));
            plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
                if (closing || runtimeState != RuntimeState.READY) {
                    return;
                }
                Player online = plugin.getServer().getPlayer(playerId);
                if (online != null && online.isOnline()) {
                    recoverClaimsFor(online);
                }
            }, delayTicks);
        });
    }

    private void open(Player player, BackTarget target) {
        loadView(player.getUniqueId()).whenComplete((view, failure) ->
                runMain(() -> {
                    if (failure != null
                            || runtimeState != RuntimeState.READY) {
                        message(player, "unavailable", Map.of());
                        return;
                    }
                    if (player.isOnline()) {
                        menu.open(player, target, view);
                    }
                }));
    }

    private void reload(CommandSender sender) {
        runAsync(configLoader::load).whenComplete((loaded, failure) ->
                runMain(() -> {
                    if (failure != null || loaded == null) {
                        message(sender, "unavailable", Map.of());
                        plugin.getLogger().log(
                                Level.SEVERE,
                                "Challenge reload rejected; the previous validated "
                                        + "configuration remains active.",
                                failure == null ? null : unwrap(failure));
                        return;
                    }
                    SellChallengeConfig current = config;
                    if (current != null
                            && (!current.zone().equals(loaded.zone())
                            || !current.resetTime().equals(
                            loaded.resetTime()))) {
                        message(
                                sender,
                                "schedule-change-rejected",
                                Map.of());
                        plugin.getLogger().warning(
                                "Rejected live Challenge timezone/reset-time "
                                        + "change because persisted cycle IDs "
                                        + "and windows are immutable. Restore "
                                        + "the previous schedule or perform a "
                                        + "reviewed offline migration.");
                        return;
                    }
                    applyReload(sender, loaded);
                }));
    }

    /**
     * Applies a validated reload without inventing a runtime state.
     *
     * <p>Reload may only switch between READY and DISABLED, and only once the
     * module really reached READY. A FAILED module must stay FAILED (a wipe
     * would otherwise skip Challenges as if the owner had disabled them), and
     * a STARTING module must not be declared READY before its pending resets
     * and claims have been recovered. A module that was disabled at startup
     * never opened its store, so enabling it needs a restart.
     */
    private void applyReload(CommandSender sender, SellChallengeConfig loaded) {
        RuntimeState state = runtimeState;
        boolean toggleable = state == RuntimeState.READY
                || (state == RuntimeState.DISABLED && reachedReady);
        boolean disabledAtStartup = state == RuntimeState.DISABLED
                && !reachedReady;
        if (!toggleable && !(disabledAtStartup && !loaded.enabled())) {
            message(
                    sender,
                    state == RuntimeState.STARTING ? "starting" : "unavailable",
                    Map.of());
            plugin.getLogger().warning(
                    "Challenge reload was not applied because the module is "
                            + state + (disabledAtStartup
                            ? "; it was disabled at startup, so enabling it "
                            + "requires a restart."
                            : "; the previous configuration and state remain."));
            return;
        }
        config = loaded;
        schedule = new SellChallengeSchedule(
                loaded.zone(),
                loaded.resetTime());
        viewCache.clear();
        if (!loaded.enabled()) {
            runtimeState = RuntimeState.DISABLED;
            message(sender, "reloaded", Map.of());
            return;
        }
        ChallengePhase3Service currentStore = store;
        if (currentStore != null
                && currentStore.state() == ChallengePhase3State.READY) {
            runtimeState = RuntimeState.READY;
            message(sender, "reloaded", Map.of());
            return;
        }
        failModule(
                "Challenge reload found the store "
                        + (currentStore == null
                        ? "missing"
                        : currentStore.state().name())
                        + " instead of READY; Sell Challenges stay "
                        + "unavailable until a reviewed restart.",
                null);
        message(sender, "unavailable", Map.of());
    }

    private PoolToggleResult toggleFuturePoolFile(String definitionId) {
        try {
            SellChallengeConfig runtimeConfig = config;
            SellChallengeConfig diskConfig = configLoader.load();
            SellChallengeDefinition currentDefinition =
                    diskConfig.definition(definitionId);
            if (!sameSchedule(runtimeConfig, diskConfig)) {
                return new PoolToggleResult(
                        PoolToggleStatus.SCHEDULE_CONFLICT,
                        currentDefinition,
                        runtimeConfig);
            }
            String path = ChallengeAdminMenu.definitionRoot(
                    currentDefinition.category())
                    + "." + currentDefinition.key();
            boolean currentlyEnabled = currentDefinition.enabled();
            if (currentlyEnabled) {
                long enabled = diskConfig.enabled(
                                currentDefinition.category())
                        .size();
                if (enabled <= selectionCount(
                        currentDefinition.category())) {
                    return new PoolToggleResult(
                            PoolToggleStatus.MINIMUM_REQUIRED,
                            currentDefinition,
                            runtimeConfig);
                }
            }
            SellChallengeConfig loaded = configLoader.updateDefinitions(yaml -> {
                if (!sameSchedule(runtimeConfig, yaml)) {
                    throw new IOException(
                            "Challenge schedule changed before the future-pool update.");
                }
                if (!yaml.isConfigurationSection(path)
                        || yaml.getBoolean(path + ".enabled", true)
                        != currentlyEnabled) {
                    throw new IOException(
                            "Challenge definition changed before the future-pool update.");
                }
                yaml.set(path + ".enabled", !currentlyEnabled);
            });
            if (!sameSchedule(runtimeConfig, loaded)) {
                return new PoolToggleResult(
                        PoolToggleStatus.SCHEDULE_CONFLICT,
                        currentDefinition,
                        runtimeConfig);
            }
            SellChallengeDefinition changed =
                    loaded.definition(definitionId);
            return new PoolToggleResult(
                    PoolToggleStatus.APPLIED,
                    changed,
                    loaded);
        } catch (IOException | RuntimeException exception) {
            plugin.getLogger().log(
                    Level.WARNING,
                    "Could not update the Challenge future recycle pool.",
                    exception);
            return new PoolToggleResult(
                    PoolToggleStatus.FAILED,
                    config.definitions().getFirst(),
                    config);
        }
    }

    static boolean sameSchedule(
            SellChallengeConfig first,
            SellChallengeConfig second
    ) {
        return first != null
                && second != null
                && first.zone().equals(second.zone())
                && first.resetTime().equals(second.resetTime());
    }

    static boolean sameSchedule(
            SellChallengeConfig runtime,
            YamlConfiguration disk
    ) {
        if (runtime == null || disk == null) {
            return false;
        }
        try {
            return runtime.zone().equals(java.time.ZoneId.of(
                    disk.getString("schedule.timezone", "")))
                    && runtime.resetTime().equals(
                    java.time.LocalTime.parse(
                            disk.getString(
                                    "schedule.reset-time",
                                    "")));
        } catch (java.time.DateTimeException exception) {
            return false;
        }
    }

    private boolean ready(CommandSender sender) {
        if (runtimeState == RuntimeState.READY) {
            return true;
        }
        message(
                sender,
                runtimeState == RuntimeState.STARTING
                        ? "starting"
                        : "unavailable",
                Map.of());
        return false;
    }

    boolean isCurrentCycle(String cycleId) {
        CycleRuntime runtime = currentCycle;
        return runtime != null
                && runtime.cycle().cycleId().equals(cycleId);
    }

    private Map<String, String> replacements(
            ChallengeRuntimeView.Entry entry
    ) {
        ChallengeProgressSnapshot progress = entry.progress();
        return Map.of(
                "challenge", entry.definition().name(),
                "progress", SellValueFormatter.compact(
                        MoneyAmount.ofCents(progress.progressCents()),
                        currencySymbol()),
                "target", SellValueFormatter.compact(
                        MoneyAmount.ofCents(progress.targetCents()),
                        currencySymbol()),
                "xp", Long.toString(entry.definition().baseXp()),
                "keys", Long.toString(entry.definition().baseXp()));
    }

    private String definitionName(String definitionId) {
        CycleRuntime runtime = currentCycle;
        if (runtime != null) {
            SellChallengeDefinition definition =
                    runtime.definitions().get(definitionId);
            if (definition != null) {
                return definition.name();
            }
        }
        return configuredDefinitions().stream()
                .filter(definition -> definition.id()
                        .equals(definitionId))
                .map(SellChallengeDefinition::name)
                .findFirst()
                .orElse(title(definitionId));
    }

    private Material material(String key) {
        NamespacedKey namespaced = NamespacedKey.fromString(key);
        Material material = namespaced == null
                ? null
                : Registry.MATERIAL.get(namespaced);
        if (material == null
                || material.isAir()
                || material.isLegacy()
                || !material.isItem()) {
            throw new IllegalStateException(
                    "Persisted Challenge material is no longer a current item: "
                            + key);
        }
        return material;
    }

    private static ChallengeCategory category(String definitionId) {
        if (definitionId.startsWith("farming_")) {
            return ChallengeCategory.FARMING;
        }
        if (definitionId.startsWith("mob_")) {
            return ChallengeCategory.MOB;
        }
        if (definitionId.startsWith("mining_")) {
            return ChallengeCategory.MINING;
        }
        throw new IllegalStateException(
                "Persisted Challenge definition has no known category: "
                        + definitionId);
    }

    private void message(
            CommandSender sender,
            String key,
            Map<String, String> replacements
    ) {
        YamlConfiguration yaml = configView();
        Optional<ConfiguredMessage> configured =
                configuredMessage(yaml, key);
        if (configured.isEmpty()) {
            return;
        }
        ChallengeConfigPresentation.send(
                sender,
                configured.orElseThrow(),
                yaml.getString("messages.prefix", ""),
                replacements);
    }

    private void play(Player player, String path) {
        ChallengeConfigPresentation.play(configView(), player, path);
    }

    static Optional<ConfiguredMessage> configuredMessage(
            YamlConfiguration yaml,
            String key
    ) {
        return ChallengeConfigPresentation.message(
                yaml,
                key,
                MessageDelivery.CHAT)
                .filter(ConfiguredMessage::sendsPacket);
    }

    static boolean configuredSoundEnabled(
            YamlConfiguration yaml,
            String path
    ) {
        return ChallengeConfigPresentation.sound(yaml, path)
                .map(ConfiguredSound::enabled)
                .orElse(false);
    }

    private void failModule(String message, Throwable failure) {
        runtimeState = RuntimeState.FAILED;
        if (failure == null) {
            plugin.getLogger().severe(message);
        } else {
            plugin.getLogger().log(Level.SEVERE, message, failure);
        }
    }

    private void logConsumerFailure(Throwable failure) {
        long now = System.nanoTime();
        long previous = lastFailureLogNanos.get();
        if (previous != 0L
                && now - previous
                < java.util.concurrent.TimeUnit.SECONDS
                .toNanos(30L)) {
            return;
        }
        if (lastFailureLogNanos.compareAndSet(previous, now)) {
            plugin.getLogger().log(
                    Level.WARNING,
                    "Challenge receipt consumption is retained for retry.",
                    failure);
        }
    }

    private void runMain(Runnable runnable) {
        if (closing) {
            return;
        }
        if (Bukkit.isPrimaryThread()) {
            runnable.run();
        } else {
            plugin.getServer().getScheduler().runTask(plugin, runnable);
        }
    }

    private <T> CompletableFuture<T> callMainFuture(
            Supplier<CompletableFuture<T>> operation
    ) {
        CompletableFuture<T> result = new CompletableFuture<>();
        mainThreadCalls.add(result);
        result.whenComplete((value, failure) ->
                mainThreadCalls.remove(result));
        if (closing) {
            result.completeExceptionally(
                    new IllegalStateException(
                            "Challenge module is closing."));
            return result;
        }
        Runnable invocation = () -> {
            if (closing) {
                result.completeExceptionally(
                        new IllegalStateException(
                                "Challenge module is closing."));
                return;
            }
            try {
                CompletableFuture<T> submitted =
                        Objects.requireNonNull(
                                operation.get(),
                                "main-thread operation result");
                submitted.whenComplete((value, failure) -> {
                    if (failure == null) {
                        result.complete(value);
                    } else {
                        result.completeExceptionally(unwrap(failure));
                    }
                });
            } catch (Throwable failure) {
                result.completeExceptionally(failure);
            }
        };
        try {
            if (Bukkit.isPrimaryThread()) {
                invocation.run();
            } else {
                plugin.getServer().getScheduler().runTask(
                        plugin,
                        invocation);
            }
        } catch (Throwable failure) {
            result.completeExceptionally(failure);
        }
        return result;
    }

    private <T> CompletableFuture<T> runAsync(
            ThrowingSupplier<T> supplier
    ) {
        CompletableFuture<T> result = new CompletableFuture<>();
        if (closing) {
            result.completeExceptionally(
                    new IllegalStateException(
                            "Challenge module is closing."));
            return result;
        }
        plugin.getServer().getScheduler().runTaskAsynchronously(
                plugin,
                () -> {
                    try {
                        result.complete(supplier.get());
                    } catch (Throwable failure) {
                        result.completeExceptionally(failure);
                    }
                });
        return result;
    }

    private static boolean success(ChallengeMutationResult result) {
        return result != null
                && (result.status() == ChallengePhase3Status.APPLIED
                || result.status()
                == ChallengePhase3Status.ALREADY_APPLIED);
    }

    private static boolean openedFromMenu(String[] args) {
        for (String arg : args) {
            if (arg.equalsIgnoreCase("__menu")) {
                return true;
            }
        }
        return false;
    }

    private static String replace(
            String input,
            Map<String, String> replacements
    ) {
        String output = input == null ? "" : input;
        for (Map.Entry<String, String> replacement
                : replacements.entrySet()) {
            output = output.replace(
                    "%" + replacement.getKey() + "%",
                    replacement.getValue());
        }
        return output;
    }

    private static Component component(String value) {
        return LEGACY.deserialize(value == null ? "" : value)
                .decoration(TextDecoration.ITALIC, false);
    }

    private static String title(String value) {
        String normalized = value.replace('_', ' ')
                .replace('-', ' ')
                .trim();
        if (normalized.isEmpty()) {
            return "Challenge";
        }
        return Character.toUpperCase(normalized.charAt(0))
                + normalized.substring(1);
    }

    private static Throwable unwrap(Throwable failure) {
        Throwable current = failure;
        while ((current instanceof java.util.concurrent.CompletionException
                || current instanceof java.util.concurrent.ExecutionException)
                && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    private enum RuntimeState {
        STARTING,
        READY,
        DISABLED,
        FAILED,
        CLOSING,
        CLOSED
    }

    private enum PoolToggleStatus {
        APPLIED,
        MINIMUM_REQUIRED,
        SCHEDULE_CONFLICT,
        FAILED
    }

    private record CycleRuntime(
            ChallengeCycleSnapshot cycle,
            ChallengeSelectionEvent selection,
            Map<String, SellChallengeDefinition> definitions
    ) {
        CycleRuntime {
            definitions = Map.copyOf(definitions);
        }

        Set<String> activeIds() {
            return Set.copyOf(selection.activeDefinitionIds());
        }
    }

    private record PendingKey(
            UUID playerId,
            String cycleId,
            String definitionId
    ) {
    }

    private record ViewInputs(
            CycleRuntime runtime,
            List<ChallengeProgressSnapshot> currentProgress,
            List<ChallengeProgressSnapshot> claimableProgress
    ) {
        ViewInputs {
            currentProgress = List.copyOf(currentProgress);
            claimableProgress = List.copyOf(claimableProgress);
        }
    }

    private record PoolToggleResult(
            PoolToggleStatus status,
            SellChallengeDefinition definition,
            SellChallengeConfig config
    ) {
    }

    @FunctionalInterface
    private interface ThrowingSupplier<T> {
        T get() throws Exception;
    }
}
