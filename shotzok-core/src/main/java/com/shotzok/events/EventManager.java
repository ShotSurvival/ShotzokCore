package com.shotzok.events;

import com.shotzok.core.PlayerInventoryBarrier;
import com.shotzok.economy.sell.PlayerDataDurabilityVerifier;
import com.shotzok.economy.sell.PlayerDataFileDurabilityVerifier;
import org.bukkit.NamespacedKey;
import org.bukkit.persistence.PersistentDataType;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import org.bukkit.Bukkit;
import org.bukkit.Difficulty;
import org.bukkit.GameMode;
import org.bukkit.GameRules;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.entity.EnderPearl;
import org.bukkit.entity.ThrowableProjectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityPortalEvent;
import org.bukkit.event.entity.EntityTeleportEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerBedEnterEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.world.PortalCreateEvent;
import io.papermc.paper.event.entity.EntityPortalReadyEvent;

final class EventManager implements Listener {
    /** How long an eliminated participant may stay on the death screen before a forced respawn. */
    private static final long RESPAWN_TIMEOUT_TICKS = 200L;
    private final ShotzokEventsPlugin module;
    private final EventWorldService worlds;
    private final EventRuntimeStore runtimeStore;
    private final Map<UUID, EventReturnLocation> returns = new HashMap<>();
    private final Map<UUID, EventPlayerSnapshot> snapshots = new HashMap<>();
    private final Map<UUID, UUID> restoreIds = new HashMap<>();
    private final Map<UUID, CompletableFuture<Boolean>> restoresInFlight = new HashMap<>();
    private PlayerDataDurabilityVerifier verifier;
    private final NamespacedKey restoreKey = new NamespacedKey("shotzokcore", "event_restore_id");
    private final NamespacedKey restorePhaseKey = new NamespacedKey("shotzokcore", "event_restore_phase");
    private final NamespacedKey restoreHashKey = new NamespacedKey("shotzokcore", "event_restore_hash");
    private final Map<UUID, EventReturnLocation> readyPositions = new HashMap<>();
    private final Map<UUID, EventReturnLocation> reconnectPositions = new HashMap<>();
    private final Map<UUID, Long> reconnectDeadlines = new HashMap<>();
    private final Map<UUID, Integer> pendingRespawns = new HashMap<>();
    private final Map<UUID, EventSpectatorSession> spectators = new HashMap<>();
    // Eliminated players keep their durable survival snapshot until leaving the arena.
    private final Set<UUID> eliminatedSpectators = new HashSet<>();
    private final EventCombatTracker combat;
    private final EventGroundController ground = new EventGroundController();
    private long celebrationEndsAtMillis;
    private final NamespacedKey celebrationFirework = new NamespacedKey("shotzokcore", "event_celebration");
    private final Map<UUID, PendingEventReward> pendingRewards = new java.util.LinkedHashMap<>();
    private final Set<UUID> allowedTeleports = ConcurrentHashMap.newKeySet();
    private final Set<UUID> allowedGameModeChanges = ConcurrentHashMap.newKeySet();
    private final Set<UUID> transitions = new HashSet<>();
    private final PlayerInventoryBarrier restoreGuard =
            new PlayerInventoryBarrier(restoreIds::containsKey, allowedTeleports::contains);
    private ActiveEvent active;
    private int timerTask = -1;
    private int winnerCheckTask = -1;
    private org.bukkit.scheduler.BukkitTask groundTask;
    private int lastCountdownSecond = Integer.MIN_VALUE;
    private long readyEndsAtMillis;
    private long liveStartedAtMillis;
    private long nextShrinkAtMillis;
    private double targetBorderRadius;
    private boolean stopRequested;
    private boolean stopRestoring;
    private String stopBroadcastKey = "broadcast-stopped";
    private TournamentEventContext tournamentContext;
    private boolean eventCompleted;

    EventManager(ShotzokEventsPlugin module) {
        this.module = module;
        this.worlds = new EventWorldService(module, world -> {
            evacuateWorld(world);
            persist();
        });
        this.runtimeStore = new EventRuntimeStore(module.plugin().getDataFolder(), module.plugin().getLogger());
        this.combat = new EventCombatTracker(this::liveParticipant,
                player -> active != null && active.wasParticipant(player.getUniqueId())
                        && player.getWorld().getName().equals(active.worldName()),
                () -> module.config().getLong("combat.kill-credit-seconds", 60L) * 1000L);
    }

    void onEnable() {
        Bukkit.getPluginManager().registerEvents(combat, module.plugin());
        Bukkit.getPluginManager().registerEvents(ground, module.plugin());
        EventRuntimeStore.RecoveryState recovery = runtimeStore.load();
        returns.putAll(recovery.returns());
        snapshots.putAll(recovery.snapshots());
        spectators.putAll(recovery.spectators());
        restoreIds.putAll(recovery.restoreIds());
        pendingRewards.putAll(recovery.pendingRewards());
        try {
            List<World> loadedWorlds = module.plugin().getServer().getWorlds();
            if (loadedWorlds.isEmpty() || loadedWorlds.getFirst().getEnvironment() != World.Environment.NORMAL) {
                throw new IOException("Primary playerdata world unavailable");
            }
            verifier = new PlayerDataFileDurabilityVerifier(
                    module.plugin().getServer().getWorldContainer().toPath(),
                    loadedWorlds.getFirst().getWorldFolder().toPath().resolve("playerdata"),
                    1024, module.plugin().getLogger());
        } catch (IOException | RuntimeException exception) {
            module.plugin().getLogger().severe("Event restores held: " + exception.getMessage());
        }
        Bukkit.getPluginManager().registerEvents(restoreGuard, module.plugin());
        recoverOnlinePlayers();
        if (!recovery.staleWorldName().isBlank()) {
            World stale = Bukkit.getWorld(recovery.staleWorldName());
            if (stale == null) {
                worlds.cleanupStaleWorld(recovery.staleWorldName());
            } else {
                worlds.cleanup(stale);
            }
        }
        // Folders from an earlier unload that failed; the recovered active
        // world above is handled on its own path, so it is excluded here.
        worlds.sweepLeftoverWorlds(recovery.staleWorldName().isBlank()
                ? Set.of()
                : Set.of(recovery.staleWorldName()));
        persist();
    }

    void onDisable() {
        cancelTimer();
        cancelWinnerCheck();
        ground.clear();
        if (groundTask != null) { groundTask.cancel(); groundTask = null; }
        combat.clear();
        restoreOnlineSpectators();
        persist();
        if (verifier != null) verifier.shutdown(1000);
        org.bukkit.event.HandlerList.unregisterAll(restoreGuard);
    }

    boolean publish(Player owner, String presetId) {
        return publish(owner, presetId, null);
    }

    boolean publishTournament(
            CommandSender owner,
            String presetId,
            TournamentEventContext context
    ) {
        return publish(owner, presetId, context);
    }

    private boolean publish(
            CommandSender owner,
            String presetId,
            TournamentEventContext context
    ) {
        if (active != null) {
            module.message(owner, "event-already-active", Map.of("event", active.preset().name()));
            return false;
        }
        EventPreset preset = module.preset(presetId);
        if (preset == null) {
            module.message(owner, "preset-not-found", Map.of());
            return false;
        }
        Set<String> kitIds = module.data().kits().stream().map(EventKit::id)
                .collect(java.util.stream.Collectors.toSet());
        List<String> errors = EventPresetValidator.validate(preset, module.themeIds(), kitIds);
        if (!errors.isEmpty()) {
            module.message(owner, "preset-invalid", Map.of("errors", String.join(", ", errors)));
            return false;
        }
        EventWorldService.WorldPreparation preparation;
        try {
            preparation = worlds.create(preset);
        } catch (RuntimeException exception) {
            module.plugin().getLogger().warning("Could not create event world: " + exception.getMessage());
            module.message(owner, "world-generation-failed", Map.of());
            return false;
        }
        EventPreset activePreset = preset.copy();
        activePreset.setSeed(preparation.seed());
        readyPositions.clear();
        reconnectPositions.clear();
        reconnectDeadlines.clear();
        pendingRespawns.clear();
        eliminatedSpectators.clear();
        combat.clear();
        ground.attach(preparation.world());
        tournamentContext = context;
        eventCompleted = false;
        targetBorderRadius = activePreset.startRadius();
        this.active = new ActiveEvent(activePreset, preparation.world().getName(), EventPhase.PREPARING,
                System.currentTimeMillis(), 0L);
        if (!persist()) {
            ActiveEvent failed = active;
            active = null;
            tournamentContext = null;
            eventCompleted = false;
            worlds.cleanup(preparation.world());
            module.message(owner, "runtime-save-failed", Map.of());
            return false;
        }
        if (owner instanceof Player player) {
            player.closeInventory();
            module.play(player, "sounds.publish");
        }
        module.message(owner, "world-preparing", Map.of("event", preset.name()));
        String expectedWorld = active.worldName();
        groundTask = Bukkit.getScheduler().runTaskTimer(module.plugin(),
                () -> ground.tick(module.config().getInt("ground-removal.blocks-per-tick", 2048)), 1L, 1L);
        preparation.ready().whenComplete((ignored, failure) -> Bukkit.getScheduler().runTask(module.plugin(),
                () -> finishPreparation(expectedWorld, failure)));
        return true;
    }

    void stop(CommandSender sender) {
        if (active == null) {
            module.message(sender, "no-active-event", Map.of());
            return;
        }
        if (stopRequested) {
            // A repeated stop force-proceeds: a dead participant who never sends
            // the respawn packet would otherwise hold the stop indefinitely.
            forcePendingRespawns();
            module.message(sender, "event-stop-in-progress", Map.of());
            return;
        }
        module.message(sender, "event-stopped-admin", Map.of("event", active.preset().name()));
        requestStop("broadcast-stopped");
    }

    void changeBorder(CommandSender sender, double amount, boolean shrink, int seconds) {
        if (active == null || active.phase() != EventPhase.LIVE || stopRequested) {
            module.message(sender, "arena-controls-live-only", Map.of());
            return;
        }
        World world = Bukkit.getWorld(active.worldName());
        if (world == null) return;
        double current = Math.min(targetBorderRadius, world.getWorldBorder().getSize() / 2D);
        double radius = shrink ? current - amount : amount;
        if (!Double.isFinite(amount) || amount <= 0D || radius < 1D || radius > current || seconds < 0 || seconds > 3600) {
            module.message(sender, "border-control-usage", Map.of());
            return;
        }
        world.getWorldBorder().changeSize(radius * 2D, seconds * 20L);
        targetBorderRadius = radius;
        nextShrinkAtMillis = System.currentTimeMillis()
                + Math.max(seconds, active.preset().shrinkIntervalSeconds()) * 1000L;
        module.message(sender, "border-controlled", Map.of("radius", String.valueOf(radius), "seconds", String.valueOf(seconds)));
    }

    void removeGround(CommandSender sender, int layers) {
        if (active == null || active.phase() != EventPhase.LIVE || stopRequested) {
            module.message(sender, "arena-controls-live-only", Map.of());
            return;
        }
        if (layers < 1) {
            module.message(sender, "floor-control-usage", Map.of());
            return;
        }
        int removed = ground.remove(layers);
        module.message(sender, removed < 0 ? "floor-no-bedrock" : "floor-controlled",
                Map.of("layers", String.valueOf(Math.max(0, removed)), "y", String.valueOf(ground.surfaceY())));
    }

    void join(Player player) {
        if (active == null) {
            module.message(player, "no-active-event", Map.of());
            return;
        }
        UUID uuid = player.getUniqueId();
        if (spectators.containsKey(uuid)) {
            module.message(player, "spectate-leave-first", Map.of());
            return;
        }
        if (stopRequested || transitions.contains(uuid) || restoreIds.containsKey(uuid)
                || module.plugin().hasEconomyInventoryTransfer(uuid)) {
            module.message(player, "event-transition-busy", Map.of());
            return;
        }
        if (active.phase() == EventPhase.PREPARING) {
            module.message(player, "event-preparing", Map.of("event", active.preset().name()));
            return;
        }
        if (active.isParticipant(uuid)) {
            if (!snapshots.containsKey(uuid)) {
                module.message(player, "snapshot-missing", Map.of());
                return;
            }
            module.message(player, "already-joined", activeValues());
            returnParticipantToLobby(player);
            return;
        }
        if (snapshots.containsKey(uuid) || returns.containsKey(uuid)) {
            module.message(player, "event-transition-busy", Map.of());
            return;
        }
        if (verifier == null) {
            module.message(player, "runtime-save-failed", Map.of());
            return;
        }
        if (active.phase() != EventPhase.JOINING) {
            module.message(player, "joining-closed", activeValues());
            return;
        }
        if (tournamentContext != null
                && !tournamentContext.allows(uuid)) {
            module.message(player, "tournament-not-eligible", activeValues());
            return;
        }
        EventPreset preset = active.preset();
        if (active.participantCount() >= maximumPlayers(preset)) {
            module.message(player, "event-full", activeValues());
            return;
        }
        if (!player.getItemOnCursor().getType().isAir()) {
            module.message(player, "join-cursor-not-empty", Map.of());
            return;
        }
        EventKit kit = module.kit(preset.kitId());
        if (kit == null) {
            module.message(player, "kit-not-found", Map.of());
            return;
        }
        player.closeInventory();
        EventReturnLocation returnLocation = safeReturn(player);
        EventPlayerSnapshot snapshot = EventPlayerSnapshot.capture(player, restorableFlight(player));
        ActiveEvent joinedEvent = active;
        transitions.add(uuid);
        returns.put(uuid, returnLocation);
        snapshots.put(uuid, snapshot);
        active.addParticipant(uuid);
        if (!persist()) {
            active.removeParticipant(uuid);
            returns.remove(uuid);
            snapshots.remove(uuid);
            transitions.remove(uuid);
            module.message(player, "runtime-save-failed", Map.of());
            return;
        }
        try {
            for (EnderPearl pearl : List.copyOf(player.getEnderPearls())) {
                pearl.remove();
            }
            snapshot.applyEventKit(player, kit);
        } catch (RuntimeException exception) {
            module.plugin().getLogger().severe(
                    "Could not apply event kit for " + player.getName() + ": " + exception.getMessage());
            rollbackJoin(player, joinedEvent).thenAccept(restored ->
                    module.message(player, restored ? "inventory-swap-failed" : "inventory-restore-failed", Map.of()));
            return;
        }
        teleportToLobby(player).whenComplete((success, failure) -> Bukkit.getScheduler().runTask(module.plugin(), () -> {
            transitions.remove(uuid);
            if (failure != null || !Boolean.TRUE.equals(success)) {
                if (!player.isOnline()) {
                    persist();
                    continueRequestedStop();
                    return;
                }
                module.message(player, "join-failed", Map.of());
                rollbackJoin(player, joinedEvent).thenAccept(restored -> {
                    if (!restored) module.message(player, "inventory-restore-failed", Map.of());
                });
                continueRequestedStop();
                return;
            }
            if (active != joinedEvent || stopRequested) {
                continueRequestedStop();
                return;
            }
            module.message(player, "joined", activeValues());
            broadcast("broadcast-player-joined", activeValues(), false);
            module.play(player, "sounds.join");
        }));
    }

    void leave(Player player) {
        UUID uuid = player.getUniqueId();
        if (transitions.contains(uuid) || stopRequested) {
            module.message(player, "event-transition-busy", Map.of());
            return;
        }
        EventSpectatorSession spectator = spectators.get(uuid);
        if (spectator != null) {
            beginSpectatorRestore(player, spectator, true);
            return;
        }
        if (active != null && active.isParticipant(uuid)) {
            if (active.phase() == EventPhase.LIVE) {
                int placement = eliminate(uuid, player.getName(), "broadcast-player-forfeit", false);
                if (placement > 0) {
                    module.message(player, "forfeited", Map.of("place", String.valueOf(placement)));
                }
                beginRestore(player, false, false);
                return;
            }
            beginRestore(player, true, true);
            return;
        }
        if (returns.containsKey(uuid) || snapshots.containsKey(uuid)) {
            beginRestore(player, true, false);
            return;
        }
        module.message(player, "not-in-event", Map.of());
    }

    void spectate(Player player) {
        UUID uuid = player.getUniqueId();
        if (eliminatedSpectators.contains(uuid)) { leave(player); return; }
        EventSpectatorSession existing = spectators.get(uuid);
        if (existing != null) {
            if (transitions.contains(uuid)) {
                module.message(player, "event-transition-busy", Map.of());
            } else {
                beginSpectatorRestore(player, existing, true);
            }
            return;
        }
        if (active == null) {
            module.message(player, "no-active-event", Map.of());
            return;
        }
        if (stopRequested || transitions.contains(uuid) || module.plugin().hasEconomyInventoryTransfer(uuid)) {
            module.message(player, "event-transition-busy", Map.of());
            return;
        }
        if (active.phase() == EventPhase.PREPARING
                || active.phase() == EventPhase.FINISHING) {
            module.message(player, "event-preparing", activeValues());
            return;
        }
        if (active.isParticipant(uuid)
                || snapshots.containsKey(uuid)
                || returns.containsKey(uuid)) {
            module.message(player, "spectate-participant-denied", Map.of());
            return;
        }
        World world = Bukkit.getWorld(active.worldName());
        if (world == null) {
            module.message(player, "spectate-failed", Map.of());
            return;
        }
        EventSpectatorSession session = EventSpectatorSession.capture(
                player,
                active.worldName(),
                safeReturn(player),
                restorableFlight(player));
        spectators.put(uuid, session);
        if (!persist()) {
            spectators.remove(uuid);
            module.message(player, "runtime-save-failed", Map.of());
            return;
        }

        Location destination = world.getSpawnLocation().add(0.5D, 1D, 0.5D);
        boolean teleported = false;
        player.closeInventory();
        try {
            setGameMode(player, GameMode.SPECTATOR);
            allowedTeleports.add(uuid);
            teleported = player.teleport(destination);
        } catch (RuntimeException exception) {
            module.plugin().getLogger().warning(
                    "Could not start event spectating for " + player.getName() + ": "
                            + exception.getMessage());
        } finally {
            allowedTeleports.remove(uuid);
        }
        if (!teleported) {
            try {
                restoreSpectatorState(player, session);
                spectators.remove(uuid);
                persist();
            } catch (RuntimeException exception) {
                module.plugin().getLogger().severe(
                        "Could not roll back event spectating for " + player.getName() + ": "
                                + exception.getMessage());
            }
            module.message(player, "spectate-failed", Map.of());
            return;
        }
        module.message(player, "spectating", activeValues());
        module.play(player, "sounds.join");
    }

    boolean isSpectating(Player player) {
        return spectators.containsKey(player.getUniqueId()) || eliminatedSpectators.contains(player.getUniqueId());
    }

    void status(CommandSender sender) {
        if (active == null) {
            module.message(sender, "no-active-event", Map.of());
            return;
        }
        module.message(sender, "event-status", activeValues());
    }

    boolean hasActive() {
        return active != null;
    }

    String activeName() {
        return active == null ? "" : active.preset().name();
    }

    String activePhase() {
        return active == null ? "" : phaseName(active.phase());
    }
    String activePhaseKey() { return active == null ? "IDLE" : active.phase().name(); }

    int participantCount() {
        return active == null ? 0 : active.participantCount();
    }

    java.util.Optional<UUID> activeTournamentId() {
        return tournamentContext == null
                ? java.util.Optional.empty()
                : java.util.Optional.of(tournamentContext.tournamentId());
    }

    private void finishPreparation(String expectedWorld, Throwable failure) {
        if (active == null || !active.worldName().equals(expectedWorld)) {
            worlds.cleanup(Bukkit.getWorld(expectedWorld));
            return;
        }
        if (failure != null) {
            module.plugin().getLogger().warning("Could not preload event world: " + failure.getMessage());
            requestStop("broadcast-generation-failed");
            return;
        }
        active.setPhase(EventPhase.JOINING);
        active.setJoinEndsAtMillis(System.currentTimeMillis() + active.preset().joinSeconds() * 1000L);
        lastCountdownSecond = Integer.MIN_VALUE;
        persist();
        if (automaticallyEnrollTournamentPlayers()) {
            for (UUID uuid : tournamentContext.eligiblePlayers()) {
                Player player = Bukkit.getPlayer(uuid);
                if (player != null) {
                    join(player);
                }
            }
        } else {
            broadcast("broadcast-open", activeValues(), true);
        }
        startTimer();
    }

    private void startTimer() {
        cancelTimer();
        timerTask = Bukkit.getScheduler().scheduleSyncRepeatingTask(module.plugin(), this::tick, 20L, 20L);
    }

    private void tick() {
        if (active == null) {
            cancelTimer();
            return;
        }
        switch (active.phase()) {
            case JOINING -> tickJoining();
            case READY -> tickReady();
            case LIVE -> tickLive();
            case FINISHING -> tickCelebration();
            default -> {
            }
        }
    }

    private void tickJoining() {
        int seconds = remainingSeconds();
        Map<String, String> values = activeValues();
        for (UUID uuid : active.participants()) {
            Player player = Bukkit.getPlayer(uuid);
            if (player != null) {
                player.sendActionBar(module.text(
                        module.config().getString("messages.join-countdown-actionbar",
                                "&eEvent starts in &f%time% &8| &f%players%&7/&f%max_players%"),
                        values));
            }
        }
        if (seconds <= 0) {
            // A last-second join must finish its kit/lobby teleport before READY spreads it again.
            if (!transitions.isEmpty()) return;
            if (active.participantCount() < minimumPlayers(active.preset())) {
                requestStop("broadcast-not-enough-players");
                return;
            }
            // READY is driven by the same repeating task. Cancelling it here leaves
            // the event permanently showing "Fight starts in" without ever going LIVE.
            beginReady();
            return;
        }
        if (!automaticallyEnrollTournamentPlayers()
                && seconds != lastCountdownSecond
                && module.config().getIntegerList("join.countdown-broadcast-seconds").contains(seconds)) {
            lastCountdownSecond = seconds;
            broadcast("broadcast-countdown", values, true);
        }
    }

    private void beginReady() {
        if (active == null) return;
        if (tournamentContext != null
                && tournamentContext.stage() == 1
                && !module.lockTournamentRoster(
                tournamentContext, active.participants())) {
            requestStop("broadcast-tournament-save-failed");
            return;
        }
        active.setPhase(EventPhase.READY);
        readyEndsAtMillis = System.currentTimeMillis()
                + Math.max(3, module.config().getInt("live.countdown-seconds", 10)) * 1000L;
        lastCountdownSecond = Integer.MIN_VALUE;
        spreadParticipants();
        persist();
        broadcast("broadcast-ready", activeValues(), false);
        for (UUID uuid : active.participants()) {
            Player player = Bukkit.getPlayer(uuid);
            if (player != null) module.play(player, "sounds.ready");
        }
    }

    private void spreadParticipants() {
        if (active == null) return;
        World world = Bukkit.getWorld(active.worldName());
        if (world == null) {
            requestStop("broadcast-generation-failed");
            return;
        }
        List<UUID> players = active.participants().stream().sorted().toList();
        double maximumRing = Math.max(0D, active.preset().startRadius() - 1.5D);
        double ring = players.size() <= 1 ? 0D : Math.min(maximumRing, Math.max(8D, players.size() * 1.75D));
        double y = world.getSpawnLocation().getY();
        for (int index = 0; index < players.size(); index++) {
            UUID uuid = players.get(index);
            Player player = Bukkit.getPlayer(uuid);
            if (player == null) continue;
            double angle = players.size() <= 1 ? 0D : (Math.PI * 2D * index) / players.size();
            Location destination = new Location(
                    world,
                    Math.cos(angle) * ring + 0.5D,
                    y,
                    Math.sin(angle) * ring + 0.5D,
                    (float) Math.toDegrees(angle) + 90F,
                    0F);
            readyPositions.put(uuid, EventReturnLocation.from(destination));
            transitions.add(uuid);
            allowedTeleport(player, destination).whenComplete((success, failure) ->
                    Bukkit.getScheduler().runTask(module.plugin(), () -> {
                        transitions.remove(uuid);
                        if (failure != null || !Boolean.TRUE.equals(success)) {
                            module.message(player, "start-teleport-failed", Map.of());
                            beginRestore(player, true, true);
                        }
                        continueRequestedStop();
                    }));
        }
    }

    private void tickReady() {
        if (active.participantCount() < minimumPlayers(active.preset())) {
            requestStop("broadcast-not-enough-players");
            return;
        }
        int seconds = secondsUntil(readyEndsAtMillis);
        Map<String, String> values = activeValues();
        for (UUID uuid : active.participants()) {
            Player player = Bukkit.getPlayer(uuid);
            if (player != null) {
                player.sendActionBar(module.text(
                        module.config().getString("messages.ready-actionbar",
                                "&eFight starts in &f%time% &8| &f%players% alive"),
                        values));
            }
        }
        if (seconds <= 0) {
            if (!transitions.isEmpty()) {
                readyEndsAtMillis = System.currentTimeMillis() + 1000L;
                return;
            }
            startLive();
            return;
        }
        if (seconds != lastCountdownSecond
                && module.config().getIntegerList("live.countdown-sound-seconds").contains(seconds)) {
            lastCountdownSecond = seconds;
            for (UUID uuid : active.participants()) {
                Player player = Bukkit.getPlayer(uuid);
                if (player != null) module.play(player, "sounds.countdown");
            }
        }
    }

    private void startLive() {
        if (active == null) return;
        active.setPhase(EventPhase.LIVE);
        liveStartedAtMillis = System.currentTimeMillis();
        nextShrinkAtMillis = liveStartedAtMillis + active.preset().shrinkDelaySeconds() * 1000L;
        targetBorderRadius = active.preset().startRadius();
        World world = Bukkit.getWorld(active.worldName());
        if (world != null) {
            world.setDifficulty(Difficulty.NORMAL);
            world.setGameRule(GameRules.PVP, true);
            world.getWorldBorder().setDamageAmount(
                    Math.max(0D, module.config().getDouble("live.border-damage-per-block", 0.2D)));
            world.getWorldBorder().setDamageBuffer(
                    Math.max(0D, module.config().getDouble("live.border-safe-zone", 5D)));
        }
        persist();
        broadcast("broadcast-live", activeValues(), false);
        for (UUID uuid : active.participants()) {
            Player player = Bukkit.getPlayer(uuid);
            if (player != null) module.play(player, "sounds.live");
        }
        scheduleWinnerCheck();
    }

    private void tickLive() {
        long now = System.currentTimeMillis();
        expireReconnectGrace(now);
        shrinkBorder(now);
        if (active == null || active.phase() != EventPhase.LIVE) return;
        Map<String, String> values = new HashMap<>(activeValues());
        Set<UUID> viewers = new HashSet<>(active.participants());
        viewers.addAll(eliminatedSpectators);
        for (UUID uuid : viewers) {
            Player player = Bukkit.getPlayer(uuid);
            if (player != null) {
                values.put("kills", String.valueOf(active.kills(uuid)));
                String actionbar = module.config().getString("messages.live-actionbar",
                        "&c%players% alive &8| &eBorder: &f%border% &8| &7%time%");
                if (actionbar != null && !actionbar.isBlank() && !actionbar.contains("%kills%")) {
                    String killsLabel = module.config().getString("combat.kills-actionbar", "&eKills: &f%kills%");
                    if (killsLabel != null && !killsLabel.isBlank()) actionbar += " &8| " + killsLabel;
                }
                player.sendActionBar(module.text(
                        actionbar,
                        values));
            }
        }
    }

    private void shrinkBorder(long now) {
        if (active == null || now < nextShrinkAtMillis
                || targetBorderRadius <= active.preset().minimumRadius()) {
            return;
        }
        EventPreset preset = active.preset();
        double nextRadius = EventCombatRules.nextBorderRadius(
                targetBorderRadius, preset.minimumRadius(), preset.shrinkBlocks());
        World world = Bukkit.getWorld(active.worldName());
        if (world != null) {
            int transitionSeconds = module.config().getBoolean("live.smooth-border", true)
                    ? preset.shrinkIntervalSeconds()
                    : 0;
            world.getWorldBorder().changeSize(nextRadius * 2D, transitionSeconds * 20L);
        }
        targetBorderRadius = nextRadius;
        nextShrinkAtMillis = now + preset.shrinkIntervalSeconds() * 1000L;
        broadcast("broadcast-border-shrink", activeValues(), false);
    }

    private void expireReconnectGrace(long now) {
        if (active == null || active.phase() != EventPhase.LIVE) return;
        List<UUID> expired = reconnectDeadlines.entrySet().stream()
                .filter(entry -> entry.getValue() <= now)
                .map(Map.Entry::getKey)
                .toList();
        for (UUID uuid : expired) {
            reconnectDeadlines.remove(uuid);
            String name = playerName(uuid);
            eliminate(uuid, name, "broadcast-player-grace-expired", false);
        }
    }

    private int eliminate(UUID uuid, String playerName, String broadcastKey, boolean awaitingRespawn) {
        if (active == null || active.phase() != EventPhase.LIVE || !active.isParticipant(uuid)) return -1;
        int placement = active.participantCount();
        active.removeParticipant(uuid);
        reconnectDeadlines.remove(uuid);
        reconnectPositions.remove(uuid);
        readyPositions.remove(uuid);
        if (awaitingRespawn) {
            pendingRespawns.put(uuid, placement);
            transitions.add(uuid);
            Bukkit.getScheduler().runTaskLater(module.plugin(),
                    () -> forcePendingRespawn(uuid), 1L);
        }
        Map<String, String> values = new HashMap<>(activeValues());
        values.put("player", playerName == null ? uuid.toString() : playerName);
        values.put("place", String.valueOf(placement));
        broadcast(broadcastKey, values, false);
        persist();
        scheduleWinnerCheck();
        return placement;
    }

    private void forcePendingRespawns() {
        for (UUID uuid : List.copyOf(pendingRespawns.keySet())) {
            forcePendingRespawn(uuid);
        }
    }

    /**
     * Unsticks an eliminated participant who has not respawned. A dead player is
     * respawned (the normal respawn handler then restores them); anyone else still
     * pending goes through the regular teleport-and-restore path.
     */
    private void forcePendingRespawn(UUID uuid) {
        if (!pendingRespawns.containsKey(uuid)) return;
        Player player = Bukkit.getPlayer(uuid);
        if (player == null) {
            pendingRespawns.remove(uuid);
            transitions.remove(uuid);
            persist();
            continueRequestedStop();
            return;
        }
        if (player.isDead()) {
            try {
                player.spigot().respawn();
            } catch (RuntimeException exception) {
                module.plugin().getLogger().warning(
                        "Could not force event respawn for " + player.getName() + ": " + exception.getMessage());
            }
            if (!pendingRespawns.containsKey(uuid)) return;
            if (player.isDead()) {
                // Still dead: retry later rather than restoring a dead player.
                Bukkit.getScheduler().runTaskLater(module.plugin(),
                        () -> forcePendingRespawn(uuid), RESPAWN_TIMEOUT_TICKS);
                return;
            }
        }
        Integer placement = pendingRespawns.remove(uuid);
        if (placement != null) finishDeathRestore(player, placement);
    }

    private void finishDeathRestore(Player player, int placement) {
        UUID uuid = player.getUniqueId();
        boolean teleportPending = false;
        try {
            World world = active == null ? null : Bukkit.getWorld(active.worldName());
            if (!stopRequested && world != null && (active.phase() == EventPhase.LIVE
                    || active.phase() == EventPhase.FINISHING)) {
                if (!player.getWorld().equals(world)) {
                    // Do not change mode or release the transition until the teleport finishes.
                    allowedTeleport(player, world.getSpawnLocation()).whenComplete((success, failure) ->
                            Bukkit.getScheduler().runTask(module.plugin(), () -> {
                                if (failure == null && Boolean.TRUE.equals(success)) finishDeathRestore(player, placement);
                                else {
                                    transitions.remove(uuid);
                                    beginRestore(player, false, false);
                                }
                            }));
                    teleportPending = true;
                    return;
                }
                player.getInventory().clear();
                eliminatedSpectators.add(uuid);
                allowedGameModeChanges.add(uuid);
                try { player.setGameMode(GameMode.SPECTATOR); }
                finally { allowedGameModeChanges.remove(uuid); }
                module.message(player, "eliminated-spectating", Map.of("place", String.valueOf(placement),
                        "kills", String.valueOf(active.kills(uuid))));
            } else {
                transitions.remove(uuid);
                beginRestore(player, false, false);
                // beginRestore owns the transition only if it started; an early return leaves the stop to us.
                teleportPending = transitions.contains(uuid);
            }
            persist();
        } catch (RuntimeException exception) {
            module.plugin().getLogger().severe(
                    "Could not restore eliminated player " + player.getName() + ": " + exception.getMessage());
            module.message(player, "inventory-restore-failed", Map.of());
        } finally {
            if (!teleportPending) {
                transitions.remove(uuid);
                continueRequestedStop();
            }
        }
    }

    private void scheduleWinnerCheck() {
        if (winnerCheckTask >= 0 || active == null) return;
        winnerCheckTask = Bukkit.getScheduler().runTask(module.plugin(), () -> {
            winnerCheckTask = -1;
            checkForWinners();
        }).getTaskId();
    }

    private void checkForWinners() {
        if (active == null || active.phase() != EventPhase.LIVE || stopRequested) return;
        int alive = active.participantCount();
        boolean waitingForReconnect = active.participants().stream().anyMatch(reconnectDeadlines::containsKey);
        if (!EventCombatRules.shouldFinish(
                alive, active.preset().maximumWinners(), waitingForReconnect)) {
            return;
        }

        active.setPhase(EventPhase.FINISHING);
        List<UUID> winners = EventCombatRules.rankWinners(active.participants(), this::winnerHealth);
        if (tournamentContext != null && winners.isEmpty()) {
            broadcast("broadcast-no-winner", activeValues(), false);
            persist();
            requestStop("broadcast-finished");
            return;
        }
        if (tournamentContext != null && (winners.size() != 1
                || !module.recordTournamentWinner(
                        tournamentContext, winners))) {
            persist();
            requestStop("broadcast-tournament-save-failed");
            return;
        }
        eventCompleted = !winners.isEmpty();
        if (winners.isEmpty()) {
            broadcast("broadcast-no-winner", activeValues(), false);
        } else {
            for (int index = 0; index < winners.size(); index++) {
                rewardWinner(winners.get(index), index + 1);
            }
        }
        persist();
        if (winners.isEmpty()) requestStop("broadcast-finished");
        else {
            celebrationEndsAtMillis = System.currentTimeMillis()
                    + module.config().getLong("celebration.duration-seconds", 10L) * 1000L;
            World world = Bukkit.getWorld(active.worldName());
            if (world != null) {
                for (Player viewer : world.getPlayers()) {
                    viewer.showTitle(net.kyori.adventure.title.Title.title(
                            module.text(module.config().getString("celebration.title", "&6&lVICTORY ROYALE")),
                            module.text(module.config().getString("celebration.subtitle", "&f%winners% won %event%!"),
                                    Map.of("winners", winners.stream().map(this::playerName).collect(java.util.stream.Collectors.joining(", ")),
                                            "event", active.preset().name())),
                            net.kyori.adventure.title.Title.Times.times(java.time.Duration.ofMillis(250),
                                    java.time.Duration.ofSeconds(module.config().getLong("celebration.duration-seconds", 10L)),
                                    java.time.Duration.ofMillis(500))));
                }
            }
            tickCelebration();
        }
    }

    private void tickCelebration() {
        if (active == null || stopRequested || !eventCompleted) return;
        if (System.currentTimeMillis() >= celebrationEndsAtMillis) {
            requestStop("broadcast-finished");
            return;
        }
        for (UUID uuid : active.participants()) {
            Player winner = Bukkit.getPlayer(uuid);
            if (winner == null) continue;
            winner.sendActionBar(module.text(module.config().getString("celebration.actionbar",
                    "&6&lVictory Royale! &8| &eKills: &f%kills%"),
                    Map.of("kills", String.valueOf(active.kills(uuid)))));
            if (!module.config().getBoolean("celebration.fireworks.enabled", true)) continue;
            org.bukkit.entity.Firework firework = winner.getWorld().spawn(winner.getLocation().add(0D, 2D, 0D),
                    org.bukkit.entity.Firework.class);
            firework.getPersistentDataContainer().set(celebrationFirework, PersistentDataType.BYTE, (byte) 1);
            org.bukkit.inventory.meta.FireworkMeta meta = firework.getFireworkMeta();
            meta.addEffect(org.bukkit.FireworkEffect.builder().with(org.bukkit.FireworkEffect.Type.BALL_LARGE)
                    .withColor(org.bukkit.Color.fromRGB(module.config().getInt("celebration.fireworks.color", 0xFFAA00)))
                    .withFlicker().withTrail().build());
            meta.setPower(0);
            firework.setFireworkMeta(meta);
        }
    }

    private double winnerHealth(UUID uuid) {
        Player player = Bukkit.getPlayer(uuid);
        return player == null ? -1D : player.getHealth();
    }

    private void rewardWinner(UUID uuid, int place) {
        String name = playerName(uuid);
        Map<String, String> values = new HashMap<>(activeValues());
        values.put("player", name);
        values.put("place", String.valueOf(place));
        values.put("event", active.preset().name());
        if (tournamentContext == null
                || module.tournamentWinnerCommandsAllowed(
                        tournamentContext, uuid)) {
            List<String> commands = new ArrayList<>();
            for (String rawCommand : active.preset().winnerCommands()) {
                String command = module.replace(rawCommand, values)
                        .replaceFirst("^/+", "").trim();
                if (!command.isBlank()) commands.add(command);
            }
            // The winner still holds the event kit; the restore that follows replaces
            // the whole inventory. Commands run only after that restore is verified.
            if (!commands.isEmpty()) {
                PendingEventReward reward = new PendingEventReward(
                        UUID.randomUUID(), uuid, name, active.preset().name(), place, commands);
                pendingRewards.put(reward.id(), reward);
                module.plugin().getLogger().info("Queued event reward " + reward.id() + " for " + name
                        + " (place " + place + ") until their event restore completes: " + commands);
            }
        }
        broadcast("broadcast-winner", values, false);
        Player player = Bukkit.getPlayer(uuid);
        if (player != null) {
            module.message(player, "winner", values);
            module.play(player, "sounds.winner");
        }
    }

    /**
     * Runs a winner's queued commands once their event inventory is gone. The rewards
     * are removed from durable runtime storage before anything is dispatched, so a
     * crash can lose a reward (it is logged) but can never pay it twice.
     */
    private void dispatchPendingRewards(Player player) {
        UUID uuid = player.getUniqueId();
        if (snapshots.containsKey(uuid) || returns.containsKey(uuid) || restoreIds.containsKey(uuid)) return;
        List<PendingEventReward> due = pendingRewards.values().stream()
                .filter(reward -> reward.playerId().equals(uuid))
                .toList();
        if (due.isEmpty()) return;
        due.forEach(reward -> pendingRewards.remove(reward.id()));
        if (!persist()) {
            due.forEach(reward -> pendingRewards.put(reward.id(), reward));
            module.plugin().getLogger().severe("Event rewards for " + player.getName()
                    + " are held because runtime storage could not be saved.");
            return;
        }
        for (PendingEventReward reward : due) {
            module.plugin().getLogger().info("Dispatching event reward " + reward.id() + " for "
                    + player.getName() + " (" + reward.eventName() + ", place " + reward.place() + "): "
                    + reward.commands());
            for (String command : reward.commands()) {
                try {
                    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command);
                } catch (RuntimeException exception) {
                    module.plugin().getLogger().warning(
                            "Winner command failed for " + player.getName() + ": "
                                    + exception.getMessage());
                }
            }
        }
    }

    private String playerName(UUID uuid) {
        Player online = Bukkit.getPlayer(uuid);
        if (online != null) return online.getName();
        String name = Bukkit.getOfflinePlayer(uuid).getName();
        return name == null ? uuid.toString() : name;
    }

    private void requestStop(String broadcastKey) {
        if (active == null || stopRestoring) return;
        stopRequested = true;
        stopBroadcastKey = broadcastKey;
        cancelTimer();
        continueRequestedStop();
    }

    private void continueRequestedStop() {
        if (!stopRequested || stopRestoring || active == null || !transitions.isEmpty()) return;
        stopRestoring = true;
        stopActive(stopBroadcastKey);
    }

    private void stopActive(String broadcastKey) {
        ActiveEvent stopped = active;
        if (stopped == null) return;
        TournamentEventContext stoppedTournament = tournamentContext;
        boolean stoppedCompleted = eventCompleted;
        cancelTimer();
        cancelWinnerCheck();
        combat.clear();
        ground.clear();
        if (groundTask != null) { groundTask.cancel(); groundTask = null; }
        Map<String, String> values = values(stopped);
        broadcast(broadcastKey, values, false);
        World world = Bukkit.getWorld(stopped.worldName());
        List<CompletableFuture<?>> teleports = new ArrayList<>();
        Set<UUID> handled = new HashSet<>();
        for (Map.Entry<UUID, EventSpectatorSession> entry
                : List.copyOf(spectators.entrySet())) {
            EventSpectatorSession spectator = entry.getValue();
            if (!spectator.eventWorldName().equals(stopped.worldName())) continue;
            Player player = Bukkit.getPlayer(entry.getKey());
            if (player == null) continue;
            handled.add(entry.getKey());
            teleports.add(completeSpectatorReturnTeleport(player, spectator, false));
        }
        for (UUID uuid : stopped.participants()) {
            Player player = Bukkit.getPlayer(uuid);
            if (player == null) continue;
            handled.add(uuid);
            EventReturnLocation stored = returns.get(uuid);
            Location destination = stored == null ? primarySpawn() : stored.resolve();
            if (destination != null) {
                teleports.add(completeReturnTeleport(player, destination));
            }
        }
        if (world != null) {
            for (Player player : List.copyOf(world.getPlayers())) {
                if (!handled.add(player.getUniqueId())) continue;
                EventReturnLocation stored = returns.get(player.getUniqueId());
                Location destination = stored == null ? primarySpawn() : stored.resolve();
                if (destination != null) {
                    teleports.add(completeReturnTeleport(player, destination));
                }
            }
        }
        persist();
        CompletableFuture.allOf(teleports.toArray(CompletableFuture[]::new))
                .whenComplete((ignored, failure) -> Bukkit.getScheduler().runTask(module.plugin(),
                        () -> {
                            active = null;
                            tournamentContext = null;
                            eventCompleted = false;
                            stopRequested = false;
                            stopRestoring = false;
                            readyPositions.clear();
                            reconnectPositions.clear();
                            reconnectDeadlines.clear();
                            pendingRespawns.clear();
                            eliminatedSpectators.clear();
                            celebrationEndsAtMillis = 0L;
                            persist();
                            finishWorldCleanup(world);
                            if (stoppedTournament != null) {
                                module.tournamentEventCleaned(
                                        stoppedTournament,
                                        stoppedCompleted && failure == null);
                            }
                        }));
    }

    private void finishWorldCleanup(World world) {
        if (world == null) return;
        evacuateWorld(world);
        persist();
        worlds.cleanup(world);
    }

    /**
     * Moves everyone still inside an event world to the primary spawn and
     * restores their survival inventory through the normal restore path.
     * Also used by {@link EventWorldService} before its single unload retry.
     */
    private void evacuateWorld(World world) {
        if (world == null) return;
        Location fallback = primarySpawn();
        if (fallback != null) {
            for (Player player : List.copyOf(world.getPlayers())) {
                allowedTeleports.add(player.getUniqueId());
                try {
                    if (player.teleport(fallback)) {
                        try {
                            restoreSnapshotAndClear(player);
                        } catch (RuntimeException exception) {
                            module.plugin().getLogger().severe(
                                    "Could not restore event inventory for " + player.getName() + ": "
                                            + exception.getMessage());
                        }
                    }
                } finally {
                    allowedTeleports.remove(player.getUniqueId());
                }
            }
        }
    }

    private CompletableFuture<Void> completeReturnTeleport(Player player, Location destination) {
        CompletableFuture<Void> completed = new CompletableFuture<>();
        UUID uuid = player.getUniqueId();
        transitions.add(uuid);
        allowedTeleport(player, destination).whenComplete((success, failure) ->
                Bukkit.getScheduler().runTask(module.plugin(), () -> {
                    try {
                        if (failure == null && Boolean.TRUE.equals(success)) {
                            restoreSnapshotAndClear(player).whenComplete((restored, restoreFailure) -> {
                                if (restoreFailure == null && Boolean.TRUE.equals(restored)) completed.complete(null);
                                else completed.completeExceptionally(new IllegalStateException("Event restore is held"));
                            });
                        } else {
                            completed.completeExceptionally(new IllegalStateException("Event return teleport failed"));
                        }
                    } catch (RuntimeException exception) {
                        module.plugin().getLogger().severe(
                                "Could not restore event inventory for " + player.getName() + ": "
                                        + exception.getMessage());
                        module.message(player, "inventory-restore-failed", Map.of());
                        completed.completeExceptionally(exception);
                    } finally {
                        transitions.remove(uuid);
                    }
                }));
        return completed;
    }

    private void beginSpectatorRestore(
            Player player,
            EventSpectatorSession session,
            boolean notify
    ) {
        completeSpectatorReturnTeleport(player, session, notify);
    }

    private CompletableFuture<Void> completeSpectatorReturnTeleport(
            Player player,
            EventSpectatorSession session,
            boolean notify
    ) {
        CompletableFuture<Void> completed = new CompletableFuture<>();
        UUID uuid = player.getUniqueId();
        Location destination = session.returnLocation().resolve();
        if (destination == null) {
            module.message(player, "return-failed", Map.of());
            completed.complete(null);
            return completed;
        }
        transitions.add(uuid);
        try {
            restoreSpectatorState(player, session);
        } catch (RuntimeException exception) {
            transitions.remove(uuid);
            module.plugin().getLogger().severe(
                    "Could not restore event spectator state for " + player.getName() + ": "
                            + exception.getMessage());
            module.message(player, "return-failed", Map.of());
            completed.complete(null);
            return completed;
        }
        allowedTeleport(player, destination).whenComplete((success, failure) ->
                Bukkit.getScheduler().runTask(module.plugin(), () -> {
                    try {
                        if (spectators.get(uuid) != session) {
                            return;
                        }
                        if (failure != null || !Boolean.TRUE.equals(success)) {
                            module.message(player, "return-failed", Map.of());
                            return;
                        }
                        player.saveData();
                        spectators.remove(uuid);
                        persist();
                        if (notify) {
                            module.message(player, "spectate-left", Map.of());
                        }
                    } catch (RuntimeException exception) {
                        module.plugin().getLogger().severe(
                                "Could not finish event spectator restore for "
                                        + player.getName() + ": " + exception.getMessage());
                        module.message(player, "return-failed", Map.of());
                    } finally {
                        transitions.remove(uuid);
                        completed.complete(null);
                        continueRequestedStop();
                    }
                }));
        return completed;
    }

    private CompletableFuture<Boolean> teleportToLobby(Player player) {
        if (active == null) return CompletableFuture.completedFuture(false);
        World world = Bukkit.getWorld(active.worldName());
        if (world == null) return CompletableFuture.completedFuture(false);
        Location spawn = world.getSpawnLocation().add(0.5D, 0D, 0.5D);
        return allowedTeleport(player, spawn);
    }

    private void returnParticipantToLobby(Player player) {
        if (active == null) return;
        World world = Bukkit.getWorld(active.worldName());
        if (world == null) return;
        returnParticipantTo(player, world.getSpawnLocation().add(0.5D, 0D, 0.5D), false);
    }

    private void returnParticipantTo(Player player, Location destination, boolean reconnect) {
        UUID uuid = player.getUniqueId();
        if (transitions.contains(uuid)) return;
        transitions.add(uuid);
        allowedTeleport(player, destination).whenComplete((success, failure) ->
                Bukkit.getScheduler().runTask(module.plugin(), () -> {
                    transitions.remove(uuid);
                    if (failure != null || !Boolean.TRUE.equals(success)) {
                        module.message(player, "join-failed", Map.of());
                    } else if (reconnect && active != null && active.isParticipant(uuid)) {
                        reconnectDeadlines.remove(uuid);
                        reconnectPositions.remove(uuid);
                        Map<String, String> values = new HashMap<>(activeValues());
                        values.put("player", player.getName());
                        broadcast("broadcast-player-reconnected", values, false);
                        module.message(player, "reconnected", values);
                        persist();
                        scheduleWinnerCheck();
                    }
                    continueRequestedStop();
                }));
    }

    private void beginRestore(Player player, boolean notify, boolean broadcastLeave) {
        UUID uuid = player.getUniqueId();
        EventReturnLocation stored = returns.get(uuid);
        Location destination = stored == null ? primarySpawn() : stored.resolve();
        if (destination == null) {
            module.message(player, "return-failed", Map.of());
            return;
        }
        ActiveEvent restoringEvent = active;
        transitions.add(uuid);
        allowedTeleport(player, destination).whenComplete((success, failure) ->
                Bukkit.getScheduler().runTask(module.plugin(), () -> {
                    if (failure != null || !Boolean.TRUE.equals(success)) {
                        transitions.remove(uuid);
                        module.message(player, "return-failed", Map.of());
                        continueRequestedStop();
                        return;
                    }
                    try {
                        restoreSnapshotAndClear(player).thenAccept(restored -> {
                            if (notify && restored) module.message(player, "left", Map.of());
                            if (!restored) module.message(player, "inventory-restore-failed", Map.of());
                        });
                    } catch (RuntimeException exception) {
                        transitions.remove(uuid);
                        module.plugin().getLogger().severe(
                                "Could not restore event inventory for " + player.getName() + ": "
                                        + exception.getMessage());
                        module.message(player, "inventory-restore-failed", Map.of());
                        continueRequestedStop();
                        return;
                    }
                    if (active == restoringEvent && active != null) {
                        active.removeParticipant(uuid);
                    }
                    persist();
                    if (broadcastLeave && active == restoringEvent && active != null) {
                        broadcast("broadcast-player-left", activeValues(), false);
                    }
                    transitions.remove(uuid);
                    if (active == restoringEvent && active != null
                            && active.phase() == EventPhase.READY
                            && active.participantCount()
                            < minimumPlayers(active.preset())) {
                        requestStop("broadcast-not-enough-players");
                    }
                    continueRequestedStop();
                }));
    }

    private CompletableFuture<Boolean> rollbackJoin(Player player, ActiveEvent joinedEvent) {
        UUID uuid = player.getUniqueId();
        CompletableFuture<Boolean> restored;
        try {
            restored = restoreSnapshotAndClear(player);
        } catch (RuntimeException exception) {
            restored = CompletableFuture.completedFuture(false);
            module.plugin().getLogger().severe(
                    "Could not roll back event inventory for " + player.getName() + ": " + exception.getMessage());
        }
        if (active == joinedEvent) joinedEvent.removeParticipant(uuid);
        transitions.remove(uuid);
        persist();
        return restored;
    }

    private CompletableFuture<Boolean> restoreSnapshotAndClear(Player player) {
        UUID uuid = player.getUniqueId();
        if (!player.isOnline() || Bukkit.getPlayer(uuid) != player) return CompletableFuture.completedFuture(false);
        CompletableFuture<Boolean> existing = restoresInFlight.get(uuid);
        if (existing != null) return existing;
        EventPlayerSnapshot snapshot = snapshots.get(uuid);
        EventReturnLocation storedReturn = returns.get(uuid);
        if (snapshot == null && storedReturn == null) return CompletableFuture.completedFuture(true);
        UUID restoreId = restoreIds.computeIfAbsent(uuid, ignored -> UUID.randomUUID());
        // Persist the unique restore intent before touching the player's inventory.
        if (!persist() || verifier == null) return CompletableFuture.completedFuture(false);
        byte[] hash;
        try {
            hash = java.security.MessageDigest.getInstance("SHA-256").digest(
                    (uuid + ":" + restoreId).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
        var data = player.getPersistentDataContainer();
        boolean applied = restoreId.toString().equals(data.get(restoreKey, PersistentDataType.STRING))
                && "EVENT_RESTORED".equals(data.get(restorePhaseKey, PersistentDataType.STRING))
                && java.util.Arrays.equals(hash, data.get(restoreHashKey, PersistentDataType.BYTE_ARRAY));
        CompletableFuture<Boolean> completion = new CompletableFuture<>();
        restoresInFlight.put(uuid, completion);
        try {
            if (!applied && snapshot != null) {
                allowedGameModeChanges.add(uuid);
                try { snapshot.restore(player); }
                finally { allowedGameModeChanges.remove(uuid); }
            }
            data.set(restoreKey, PersistentDataType.STRING, restoreId.toString());
            data.set(restorePhaseKey, PersistentDataType.STRING, "EVENT_RESTORED");
            data.set(restoreHashKey, PersistentDataType.BYTE_ARRAY, hash);
            player.saveData();
            verifier.verify(uuid, new PlayerDataDurabilityVerifier.Marker(restoreId, "EVENT_RESTORED", hash,
                    restoreKey.toString(), restorePhaseKey.toString(), restoreHashKey.toString()))
                    .whenComplete((result, failure) -> {
                        if (!module.plugin().isEnabled()) return;
                        Runnable finish = () -> {
                            boolean success = false;
                            if (failure == null && result != null && result.verified()
                                    && restoresInFlight.get(uuid) == completion
                                    && player.isOnline() && Bukkit.getPlayer(uuid) == player
                                    && restoreId.equals(restoreIds.get(uuid))) {
                                snapshots.remove(uuid);
                                returns.remove(uuid);
                                restoreIds.remove(uuid);
                                success = persist();
                                if (!success) {
                                    if (snapshot != null) snapshots.put(uuid, snapshot);
                                    if (storedReturn != null) returns.put(uuid, storedReturn);
                                    restoreIds.put(uuid, restoreId);
                                }
                            }
                            restoresInFlight.remove(uuid, completion);
                            if (!success) module.plugin().getLogger().severe(
                                    "Event restore held for " + uuid + "; recovery proof retained.");
                            else {
                                eliminatedSpectators.remove(uuid);
                                dispatchPendingRewards(player);
                            }
                            completion.complete(success);
                        };
                        if (Bukkit.isPrimaryThread()) finish.run();
                        else Bukkit.getScheduler().runTask(module.plugin(), finish);
                    });
        } catch (RuntimeException exception) {
            restoresInFlight.remove(uuid, completion);
            completion.complete(false);
            module.plugin().getLogger().severe("Event restore held for " + uuid + ": " + exception.getMessage());
        }
        return completion;
    }

    private void recoverOnlinePlayers() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            UUID uuid = player.getUniqueId();
            EventSpectatorSession spectator = spectators.get(uuid);
            if (spectator != null) {
                restoreSpectatorImmediately(player, spectator);
                continue;
            }
            if (!snapshots.containsKey(uuid) && !returns.containsKey(uuid)) {
                if (!restoreIds.containsKey(uuid)) dispatchPendingRewards(player);
                continue;
            }
            EventReturnLocation stored = returns.get(uuid);
            Location destination = stored == null ? primarySpawn() : stored.resolve();
            if (destination == null) continue;
            allowedTeleports.add(uuid);
            try {
                if (player.teleport(destination)) {
                    try {
                        restoreSnapshotAndClear(player);
                    } catch (RuntimeException exception) {
                        module.plugin().getLogger().severe(
                                "Could not recover event inventory for " + player.getName() + ": "
                                        + exception.getMessage());
                        module.message(player, "inventory-restore-failed", Map.of());
                    }
                }
            } finally {
                allowedTeleports.remove(uuid);
            }
        }
    }

    private void restoreOnlineSpectators() {
        for (Map.Entry<UUID, EventSpectatorSession> entry
                : List.copyOf(spectators.entrySet())) {
            Player player = Bukkit.getPlayer(entry.getKey());
            if (player != null) {
                restoreSpectatorImmediately(player, entry.getValue());
            }
        }
    }

    private boolean restoreSpectatorImmediately(
            Player player,
            EventSpectatorSession session
    ) {
        UUID uuid = player.getUniqueId();
        Location destination;
        try {
            destination = session.returnLocation().resolve();
            restoreSpectatorState(player, session);
        } catch (RuntimeException exception) {
            module.plugin().getLogger().severe(
                    "Could not restore event spectator state for " + player.getName() + ": "
                            + exception.getMessage());
            return false;
        }
        if (destination == null) return false;
        boolean teleported = false;
        allowedTeleports.add(uuid);
        try {
            teleported = player.teleport(destination);
        } catch (RuntimeException exception) {
            module.plugin().getLogger().severe(
                    "Could not return event spectator " + player.getName() + ": "
                            + exception.getMessage());
        } finally {
            allowedTeleports.remove(uuid);
        }
        if (teleported && spectators.get(uuid) == session) {
            try {
                player.saveData();
                spectators.remove(uuid);
            } catch (RuntimeException exception) {
                module.plugin().getLogger().severe(
                        "Could not save restored event spectator " + player.getName() + ": "
                                + exception.getMessage());
                return false;
            }
        }
        return teleported;
    }

    private void setGameMode(Player player, GameMode gameMode) {
        UUID uuid = player.getUniqueId();
        allowedGameModeChanges.add(uuid);
        try {
            player.setGameMode(gameMode);
        } finally {
            allowedGameModeChanges.remove(uuid);
        }
    }

    private void restoreSpectatorState(
            Player player,
            EventSpectatorSession session
    ) {
        UUID uuid = player.getUniqueId();
        allowedGameModeChanges.add(uuid);
        try {
            session.restoreState(player);
        } finally {
            allowedGameModeChanges.remove(uuid);
        }
    }

    private CompletableFuture<Boolean> allowedTeleport(Player player, Location destination) {
        allowedTeleports.add(player.getUniqueId());
        CompletableFuture<Boolean> future = player.teleportAsync(destination);
        future.whenComplete((ignored, failure) -> allowedTeleports.remove(player.getUniqueId()));
        return future;
    }

    /**
     * Flight to restore after the event. Double Jump's region grant is temporary and
     * tracked only by that module; restoring it untracked would be permanent flight.
     */
    private EventPlayerSnapshot.FlightState restorableFlight(Player player) {
        return EventPlayerSnapshot.FlightState.of(
                player, module.plugin().doubleJumpGrantedFlight(player.getUniqueId()));
    }

    private EventReturnLocation safeReturn(Player player) {
        if (!worlds.isEventWorld(player.getWorld().getName())) {
            return EventReturnLocation.from(player.getLocation());
        }
        Location spawn = primarySpawn();
        return EventReturnLocation.from(spawn == null ? player.getLocation() : spawn);
    }

    private Location primarySpawn() {
        return Bukkit.getWorlds().isEmpty() ? null : Bukkit.getWorlds().getFirst().getSpawnLocation();
    }

    private Location resolvePosition(EventReturnLocation position) {
        if (position == null || active == null || !position.worldName().equals(active.worldName())) return null;
        World world = Bukkit.getWorld(position.worldName());
        return world == null
                ? null
                : new Location(world, position.x(), position.y(), position.z(), position.yaw(), position.pitch());
    }

    private boolean persist() {
        try {
            runtimeStore.save(active, returns, snapshots, spectators, restoreIds, pendingRewards);
            return true;
        } catch (IOException exception) {
            module.plugin().getLogger().severe("Could not save event runtime state: " + exception.getMessage());
            return false;
        }
    }

    private void cancelTimer() {
        if (timerTask >= 0) Bukkit.getScheduler().cancelTask(timerTask);
        timerTask = -1;
    }

    private void cancelWinnerCheck() {
        if (winnerCheckTask >= 0) Bukkit.getScheduler().cancelTask(winnerCheckTask);
        winnerCheckTask = -1;
    }

    private int remainingSeconds() {
        if (active == null || active.joinEndsAtMillis() <= 0) return 0;
        return (int) Math.max(0L, (active.joinEndsAtMillis() - System.currentTimeMillis() + 999L) / 1000L);
    }

    private int secondsUntil(long targetMillis) {
        return (int) Math.max(0L, (targetMillis - System.currentTimeMillis() + 999L) / 1000L);
    }

    private Map<String, String> activeValues() {
        return active == null ? Map.of() : values(active);
    }

    private Map<String, String> values(ActiveEvent event) {
        Map<String, String> values = new HashMap<>();
        EventPreset preset = event.preset();
        values.put("event", preset.name());
        values.put("phase", phaseName(event.phase()));
        values.put("players", String.valueOf(event.participantCount()));
        values.put("minimum_players", String.valueOf(minimumPlayers(preset)));
        values.put("max_players", String.valueOf(maximumPlayers(preset)));
        int time = 0;
        if (event == active) {
            time = switch (event.phase()) {
                case JOINING -> remainingSeconds();
                case READY -> secondsUntil(readyEndsAtMillis);
                case LIVE -> (int) Math.max(0L, (System.currentTimeMillis() - liveStartedAtMillis) / 1000L);
                default -> 0;
            };
        }
        values.put("time", formatTime(time));
        double border = event == active && targetBorderRadius > 0D
                ? targetBorderRadius
                : preset.startRadius();
        values.put("border", border == Math.rint(border)
                ? String.valueOf((long) border)
                : String.format(Locale.ROOT, "%.1f", border));
        return values;
    }

    private String phaseName(EventPhase phase) {
        return module.config().getString("phases." + phase.name().toLowerCase(Locale.ROOT), phase.name());
    }

    private int minimumPlayers(EventPreset preset) {
        return tournamentContext == null
                ? preset.minimumPlayers()
                : tournamentContext.minimumPlayers();
    }

    private int maximumPlayers(EventPreset preset) {
        return tournamentContext == null
                ? preset.maximumPlayers()
                : tournamentContext.maximumPlayers(preset);
    }

    private boolean automaticallyEnrollTournamentPlayers() {
        return tournamentContext != null
                && tournamentContext.automaticallyEnrollOnlinePlayers();
    }

    private String formatTime(int seconds) {
        int minutes = seconds / 60;
        int remainder = seconds % 60;
        return minutes > 0 ? String.format(Locale.ROOT, "%d:%02d", minutes, remainder) : remainder + "s";
    }

    private void broadcast(String key, Map<String, String> values, boolean clickable) {
        String raw = module.config().getString("messages." + key, "");
        if (raw.isBlank()) return;
        Component component = module.text(
                module.config().getString("messages.prefix", "") + raw,
                values);
        if (clickable) {
            component = component.clickEvent(ClickEvent.runCommand("/event"))
                    .hoverEvent(HoverEvent.showText(module.text(
                            module.config().getString("messages.join-hover", "&eClick to join the event."))));
        }
        Bukkit.broadcast(component);
    }

    private boolean protectedParticipant(Player player) {
        UUID uuid = player.getUniqueId();
        if (restoreIds.containsKey(uuid)) return true;
        if (spectators.containsKey(uuid)) return true;
        if (snapshots.containsKey(uuid) && !liveParticipant(player)) return true;
        return eventParticipant(player) && active.phase() != EventPhase.LIVE;
    }

    private boolean eventParticipant(Player player) {
        return active != null
                && active.isParticipant(player.getUniqueId())
                && player.getWorld().getName().equals(active.worldName());
    }

    private boolean liveParticipant(Player player) {
        return eventParticipant(player) && active.phase() == EventPhase.LIVE;
    }

    private boolean eventWorld(World world) {
        return active != null && world != null && world.getName().equals(active.worldName());
    }

    boolean isManagedEventWorld(String worldName) {
        return worlds.isEventWorld(worldName);
    }

    boolean ownsInventory(UUID uuid) {
        return snapshots.containsKey(uuid) || returns.containsKey(uuid)
                || spectators.containsKey(uuid) || transitions.contains(uuid)
                || restoreIds.containsKey(uuid) || (active != null && active.isParticipant(uuid));
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player player && protectedParticipant(player)) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDamageByEntity(EntityDamageByEntityEvent event) {
        if (event.getDamager().getPersistentDataContainer().has(celebrationFirework, PersistentDataType.BYTE)) {
            event.setCancelled(true);
            return;
        }
        // The shared attacker rule, so a spectator's arrow, TNT, cloud or pet is
        // blocked the same way as a direct hit.
        com.shotzok.core.PlayerAttackers.resolve(event.getDamager())
                .filter(attacker -> spectators.containsKey(attacker.player().getUniqueId())
                        || eliminatedSpectators.contains(attacker.player().getUniqueId()))
                .ifPresent(attacker -> event.setCancelled(true));
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDeath(PlayerDeathEvent event) {
        Player player = event.getEntity();
        if (!eventParticipant(player)) return;
        boolean live = active.phase() == EventPhase.LIVE;
        event.setKeepInventory(!live);
        event.setKeepLevel(true);
        if (!live) event.getDrops().clear();
        event.setDroppedExp(0);
        event.deathMessage(null);
        if (live) {
            UUID killer = combat.claim(player, event.getDamageSource());
            if (killer != null && active.wasParticipant(killer)) {
                int kills = active.recordKill(killer);
                Player attacker = Bukkit.getPlayer(killer);
                if (attacker != null) module.message(attacker, "kill-credited",
                        Map.of("player", player.getName(), "kills", String.valueOf(kills)));
            }
            eliminate(player.getUniqueId(), player.getName(), "broadcast-player-death-eliminated", true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onRespawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();
        Integer placement = pendingRespawns.remove(uuid);
        if (placement != null) {
            World world = active == null || stopRequested ? null : Bukkit.getWorld(active.worldName());
            EventReturnLocation stored = returns.get(uuid);
            Location destination = world != null ? world.getSpawnLocation()
                    : stored == null ? primarySpawn() : stored.resolve();
            if (destination != null) event.setRespawnLocation(destination);
            Bukkit.getScheduler().runTask(module.plugin(), () -> finishDeathRestore(player, placement));
            return;
        }
        if (active == null || !active.isParticipant(uuid)) return;
        Location destination = active.phase() == EventPhase.LIVE
                ? resolvePosition(reconnectPositions.getOrDefault(uuid, readyPositions.get(uuid)))
                : resolvePosition(readyPositions.get(uuid));
        World world = Bukkit.getWorld(active.worldName());
        if (destination != null) event.setRespawnLocation(destination);
        else if (world != null) event.setRespawnLocation(world.getSpawnLocation().add(0.5D, 0D, 0.5D));
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onFood(FoodLevelChangeEvent event) {
        if (event.getEntity() instanceof Player player && protectedParticipant(player)) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onBreak(BlockBreakEvent event) {
        if (protectedParticipant(event.getPlayer())
                || (liveParticipant(event.getPlayer()) && !active.preset().allowBlockBreak())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPlace(BlockPlaceEvent event) {
        if (protectedParticipant(event.getPlayer())
                || (liveParticipant(event.getPlayer()) && !active.preset().allowBlockPlace())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDrop(PlayerDropItemEvent event) {
        if (protectedParticipant(event.getPlayer())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPickup(EntityPickupItemEvent event) {
        if (event.getEntity() instanceof Player player && protectedParticipant(player)) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInteract(PlayerInteractEvent event) {
        if (protectedParticipant(event.getPlayer())) {
            event.setCancelled(true);
            return;
        }
        if (liveParticipant(event.getPlayer())
                && event.getAction() == Action.RIGHT_CLICK_BLOCK
                && event.getItem() != null
                && event.getItem().getType() == Material.END_CRYSTAL
                && !active.preset().allowBlockPlace()) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        if (protectedParticipant(event.getPlayer())) event.setCancelled(true);
    }

    // PlayerInteractAtEntityEvent and PlayerArmorStandManipulateEvent extend
    // PlayerInteractEntityEvent but have their own handler lists, so the guard
    // above never sees them. Without these, kit items can be hung on armor stands.
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInteractAtEntity(PlayerInteractAtEntityEvent event) {
        if (protectedParticipant(event.getPlayer())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onArmorStandManipulate(PlayerArmorStandManipulateEvent event) {
        if (protectedParticipant(event.getPlayer())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onConsume(PlayerItemConsumeEvent event) {
        if (protectedParticipant(event.getPlayer())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onSwap(PlayerSwapHandItemsEvent event) {
        if (protectedParticipant(event.getPlayer())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onBucketEmpty(PlayerBucketEmptyEvent event) {
        if (protectedParticipant(event.getPlayer())
                || (liveParticipant(event.getPlayer()) && !active.preset().allowBlockPlace())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onBucketFill(PlayerBucketFillEvent event) {
        if (protectedParticipant(event.getPlayer())
                || (liveParticipant(event.getPlayer()) && !active.preset().allowBlockBreak())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInventoryClick(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player player
                && protectedParticipant(player)
                && !(event.getView().getTopInventory().getHolder() instanceof EventMenuHolder)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player player
                && protectedParticipant(player)
                && !(event.getView().getTopInventory().getHolder() instanceof EventMenuHolder)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onProjectile(ProjectileLaunchEvent event) {
        if (event.getEntity() instanceof ThrowableProjectile projectile
                && projectile.getShooter() instanceof Player player) {
            if (protectedParticipant(player)
                    || (liveParticipant(player)
                    && projectile instanceof EnderPearl
                    && !active.preset().allowEnderPearls())) {
                event.setCancelled(true);
                if (projectile instanceof EnderPearl) {
                    module.message(player, "pearls-disabled", Map.of());
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onEntityExplode(EntityExplodeEvent event) {
        if (!eventWorld(event.getLocation().getWorld())) return;
        if (active == null || active.phase() != EventPhase.LIVE) {
            event.setCancelled(true);
        } else if (!active.preset().allowBlockBreak()) {
            event.blockList().clear();
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onBlockExplode(BlockExplodeEvent event) {
        if (!eventWorld(event.getBlock().getWorld())) return;
        if (active == null || active.phase() != EventPhase.LIVE) {
            event.setCancelled(true);
        } else if (!active.preset().allowBlockBreak()) {
            event.blockList().clear();
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPortal(PlayerPortalEvent event) {
        if (managedEventWorld(event.getFrom().getWorld())
                || managedEventWorld(event.getTo() == null ? null : event.getTo().getWorld())) {
            event.setCancelled(true);
            module.message(event.getPlayer(), "portals-disabled", Map.of());
        }
    }

    // Items, boats and other entities carrying kit loot must never leave an event
    // world. Each of these events has its own handler list; PlayerPortalEvent
    // above only covers players.
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPortalCreate(PortalCreateEvent event) {
        if (managedEventWorld(event.getWorld())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onEntityPortalReady(EntityPortalReadyEvent event) {
        if (!(event.getEntity() instanceof Player)
                && (managedEventWorld(event.getEntity().getWorld())
                || managedEventWorld(event.getTargetWorld()))) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onEntityPortal(EntityPortalEvent event) {
        if (crossesManagedEventWorld(event.getFrom(), event.getTo())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onEntityTeleport(EntityTeleportEvent event) {
        if (crossesManagedEventWorld(event.getFrom(), event.getTo())) event.setCancelled(true);
    }

    private boolean crossesManagedEventWorld(Location from, Location to) {
        World fromWorld = from == null ? null : from.getWorld();
        World toWorld = to == null ? null : to.getWorld();
        if (toWorld == null) return managedEventWorld(fromWorld);
        return !toWorld.equals(fromWorld)
                && (managedEventWorld(fromWorld) || managedEventWorld(toWorld));
    }

    private boolean managedEventWorld(World world) {
        return world != null && worlds.isEventWorld(world.getName());
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onBedEnter(PlayerBedEnterEvent event) {
        if (!eventWorld(event.getBed().getWorld())) return;
        event.setCancelled(true);
        module.message(event.getPlayer(), "beds-disabled", Map.of());
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onTeleport(PlayerTeleportEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        if (allowedTeleports.contains(uuid)) return;
        if (eliminatedSpectators.contains(uuid)) {
            World destination = event.getTo() == null ? null : event.getTo().getWorld();
            if (active != null && destination != null && destination.getName().equals(active.worldName())) return;
            event.setCancelled(true);
            module.message(event.getPlayer(), "use-event-leave", Map.of());
            return;
        }
        EventSpectatorSession spectator = spectators.get(uuid);
        if (spectator != null) {
            World destination = event.getTo() == null ? null : event.getTo().getWorld();
            if (destination != null
                    && destination.getName().equals(spectator.eventWorldName())
                    && active != null
                    && active.worldName().equals(spectator.eventWorldName())) {
                return;
            }
            event.setCancelled(true);
            module.message(event.getPlayer(), "spectate-teleport-blocked", Map.of());
            return;
        }
        if (snapshots.containsKey(uuid) && !liveParticipant(event.getPlayer())) {
            event.setCancelled(true);
            return;
        }
        boolean fromEvent = eventWorld(event.getFrom().getWorld());
        boolean toEvent = eventWorld(event.getTo() == null ? null : event.getTo().getWorld());
        if (toEvent && (active == null || !active.isParticipant(uuid))) {
            event.setCancelled(true);
            return;
        }
        if (fromEvent && event.getTo() != null
                && !event.getFrom().getWorld().equals(event.getTo().getWorld())) {
            event.setCancelled(true);
            module.message(event.getPlayer(), "use-event-leave", Map.of());
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        Player player = event.getPlayer();
        String raw = event.getMessage().substring(1).split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        int namespace = raw.indexOf(':');
        String root = namespace >= 0 ? raw.substring(namespace + 1) : raw;
        if (spectators.containsKey(player.getUniqueId())) {
            if (!root.equals("event")) {
                event.setCancelled(true);
                module.message(player, "command-blocked", Map.of());
            }
            return;
        }
        boolean locked = eventParticipant(player) || snapshots.containsKey(player.getUniqueId());
        if (!locked || player.hasPermission("shotzokcore.event.admin")) return;
        String commandPath = active != null && active.phase() == EventPhase.LIVE
                ? "live.allowed-commands"
                : "pre-game.allowed-commands";
        List<String> allowed = module.config().getStringList(commandPath);
        if (!allowed.contains(root)) {
            event.setCancelled(true);
            module.message(player, "command-blocked", Map.of());
        }
    }

    @EventHandler
    public void onMove(PlayerMoveEvent event) {
        Player player = event.getPlayer();
        if (!eventParticipant(player) || event.getTo() == null || active == null) return;
        if (active.phase() == EventPhase.READY) {
            Location anchor = resolvePosition(readyPositions.get(player.getUniqueId()));
            if (anchor != null && (event.getTo().getX() != anchor.getX()
                    || event.getTo().getY() != anchor.getY()
                    || event.getTo().getZ() != anchor.getZ())) {
                event.setTo(new Location(anchor.getWorld(), anchor.getX(), anchor.getY(), anchor.getZ(),
                        event.getTo().getYaw(), event.getTo().getPitch()));
            }
            return;
        }
        if (active.phase() != EventPhase.LIVE
                && event.getTo().getY() < player.getWorld().getMinHeight() + 4) {
            event.setTo(event.getPlayer().getWorld().getSpawnLocation().add(0.5D, 0D, 0.5D));
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();
        eliminatedSpectators.remove(uuid);
        CompletableFuture<Boolean> abandoned = restoresInFlight.remove(uuid);
        if (abandoned != null) abandoned.complete(false);
        EventSpectatorSession spectator = spectators.get(uuid);
        if (spectator != null) {
            transitions.remove(uuid);
            restoreSpectatorImmediately(player, spectator);
            persist();
            return;
        }
        if (pendingRespawns.remove(uuid) != null) {
            transitions.remove(uuid);
            persist();
            continueRequestedStop();
            return;
        }
        if (active == null || stopRequested) return;
        if (!active.isParticipant(uuid)) return;

        if (active.phase() == EventPhase.LIVE) {
            reconnectPositions.put(uuid, EventReturnLocation.from(player.getLocation()));
            if (active.preset().disconnectPolicy() == DisconnectPolicy.GRACE) {
                long deadline = System.currentTimeMillis() + active.preset().disconnectGraceSeconds() * 1000L;
                reconnectDeadlines.put(uuid, deadline);
                Map<String, String> values = new HashMap<>(activeValues());
                values.put("player", player.getName());
                values.put("reconnect_time", formatTime(active.preset().disconnectGraceSeconds()));
                broadcast("broadcast-player-disconnected", values, false);
                persist();
            } else {
                eliminate(uuid, player.getName(), "broadcast-player-disconnect-eliminated", false);
            }
            return;
        }

        active.removeParticipant(uuid);
        readyPositions.remove(uuid);
        reconnectPositions.remove(uuid);
        reconnectDeadlines.remove(uuid);
        persist();
        broadcast("broadcast-player-left", activeValues(), false);
        if (active.phase() == EventPhase.READY
                && active.participantCount()
                < minimumPlayers(active.preset())) {
            requestStop("broadcast-not-enough-players");
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        UUID joiningUuid = player.getUniqueId();
        boolean timelyGraceReconnect = active != null
                && active.phase() == EventPhase.LIVE
                && active.isParticipant(joiningUuid)
                && reconnectDeadlines.getOrDefault(joiningUuid, 0L) > System.currentTimeMillis();
        if (timelyGraceReconnect) {
            reconnectDeadlines.remove(joiningUuid);
            persist();
        }
        Bukkit.getScheduler().runTaskLater(module.plugin(), () -> {
            if (!player.isOnline()) return;
            UUID uuid = player.getUniqueId();
            EventSpectatorSession spectator = spectators.get(uuid);
            if (spectator != null) {
                beginSpectatorRestore(player, spectator, false);
            } else if (restoreIds.containsKey(uuid)) {
                beginRestore(player, false, false);
            } else if (active != null && active.isParticipant(uuid)) {
                if (active.phase() == EventPhase.LIVE) {
                    Long deadline = reconnectDeadlines.get(uuid);
                    if (deadline != null && deadline <= System.currentTimeMillis()) {
                        reconnectDeadlines.remove(uuid);
                        eliminate(uuid, player.getName(), "broadcast-player-grace-expired", false);
                        beginRestore(player, false, false);
                        return;
                    }
                    Location destination = resolvePosition(reconnectPositions.get(uuid));
                    if (destination == null) destination = resolvePosition(readyPositions.get(uuid));
                    if (destination == null) {
                        World world = Bukkit.getWorld(active.worldName());
                        if (world != null) destination = world.getSpawnLocation().add(0.5D, 0D, 0.5D);
                    }
                    if (destination != null) {
                        returnParticipantTo(player, destination, timelyGraceReconnect || deadline != null);
                    }
                } else if (active.phase() == EventPhase.READY) {
                    Location destination = resolvePosition(readyPositions.get(uuid));
                    if (destination != null) returnParticipantTo(player, destination, false);
                    else returnParticipantToLobby(player);
                } else {
                    returnParticipantToLobby(player);
                }
            } else if (returns.containsKey(uuid) || snapshots.containsKey(uuid)) {
                beginRestore(player, false, false);
            } else {
                // Rewards whose restore finished but whose dispatch did not (crash,
                // storage failure) are delivered once the player is back.
                dispatchPendingRewards(player);
            }
        }, 20L);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onGameModeChange(PlayerGameModeChangeEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        if ((spectators.containsKey(uuid) || eliminatedSpectators.contains(uuid))
                && !allowedGameModeChanges.contains(uuid)
                && event.getNewGameMode() != GameMode.SPECTATOR) {
            event.setCancelled(true);
            module.message(event.getPlayer(), "spectate-gamemode-locked", Map.of());
        }
    }
}
