package com.shotzok.advancementxp.data;

import com.shotzok.core.AtomicConfigWriter;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

public final class PlayerDataService {
    private static final long DEFAULT_SHUTDOWN_TIMEOUT_MILLIS = 10_000L;

    private final JavaPlugin plugin;
    private final File playersFolder;
    private final Map<UUID, PlayerData> cache = new ConcurrentHashMap<>();
    private final Map<UUID, AtomicLong> writeGenerations =
            new ConcurrentHashMap<>();
    private final Map<String, UUID> nameIndex = new ConcurrentHashMap<>();
    private final ExecutorService ioExecutor;
    private final SnapshotWriter snapshotWriter;
    private final long shutdownTimeoutMillis;
    private final Set<CompletableFuture<Boolean>> pendingDurableWrites =
            ConcurrentHashMap.newKeySet();
    private final AtomicBoolean closing = new AtomicBoolean();
    private volatile boolean nameIndexReady;
    private volatile Runnable saveListener;

    public PlayerDataService(JavaPlugin plugin) {
        this(plugin, plugin.getDataFolder());
    }

    public PlayerDataService(JavaPlugin plugin, File dataFolder) {
        this(plugin, dataFolder, DEFAULT_SHUTDOWN_TIMEOUT_MILLIS, null);
    }

    PlayerDataService(
            JavaPlugin plugin,
            File dataFolder,
            long shutdownTimeoutMillis,
            SnapshotWriter snapshotWriter
    ) {
        this.plugin = plugin;
        this.playersFolder = new File(dataFolder, "players");
        if (shutdownTimeoutMillis <= 0L) {
            throw new IllegalArgumentException(
                    "shutdownTimeoutMillis must be positive");
        }
        this.shutdownTimeoutMillis = shutdownTimeoutMillis;
        this.snapshotWriter = snapshotWriter == null
                ? this::writeSnapshot
                : snapshotWriter;
        this.ioExecutor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(
                    runnable,
                    "shotzok-playerdata-io");
            /*
             * A filesystem/provider stall must not pin the Paper JVM after
             * the bounded shutdown deadline. No concurrent fallback writer is
             * started: the ordered queue remains the only writer.
             */
            thread.setDaemon(true);
            return thread;
        });
        if (!playersFolder.exists() && !playersFolder.mkdirs()) {
            plugin.getLogger().warning("Could not create players data folder.");
        }
        ioExecutor.execute(this::buildNameIndex);
    }

    public void setSaveListener(Runnable saveListener) {
        this.saveListener = saveListener;
    }

    public PlayerData get(Player player) {
        PlayerData data = get(player.getUniqueId(), player.getName());
        data.setName(player.getName());
        indexName(player.getName(), player.getUniqueId());
        return data;
    }

    public PlayerData get(UUID uuid, String fallbackName) {
        PlayerData data = cache.computeIfAbsent(uuid, id -> load(id, fallbackName));
        writeGenerations.computeIfAbsent(uuid, ignored -> new AtomicLong());
        indexName(data.name(), uuid);
        return data;
    }

    public void preload(UUID uuid, String name) {
        try {
            ioExecutor.execute(() -> get(uuid, name));
        } catch (RejectedExecutionException ignored) {
            // Executor is shutting down; the join-time load will happen lazily instead.
        }
    }

    public Optional<PlayerData> findByName(String name) {
        String wanted = name.toLowerCase(Locale.ROOT);
        for (PlayerData data : cache.values()) {
            if (data.name().equalsIgnoreCase(name)) {
                return Optional.of(data);
            }
        }
        UUID indexed = nameIndex.get(wanted);
        if (indexed != null) {
            return Optional.of(get(indexed, name));
        }
        if (nameIndexReady) {
            return Optional.empty();
        }
        return scanDiskForName(wanted);
    }

    public String cachedName(UUID uuid) {
        PlayerData data = cache.get(uuid);
        return data == null ? "" : data.name();
    }

    public List<PlayerData> allKnown() {
        File[] files = playersFolder.listFiles((dir, fileName) -> fileName.endsWith(".yml"));
        if (files != null) {
            for (File file : files) {
                try {
                    UUID uuid = UUID.fromString(file.getName().replace(".yml", ""));
                    get(uuid, "");
                } catch (IllegalArgumentException ignored) {
                    // Skip files not named as UUIDs.
                }
            }
        }
        return new ArrayList<>(cache.values());
    }

    public void save(PlayerData data) {
        if (cache.get(data.uuid()) != data) {
            plugin.getLogger().warning(
                    "Refused stale player-data snapshot for " + data.uuid()
                            + " after a cache generation change.");
            return;
        }
        indexName(data.name(), data.uuid());
        String contents = serialize(data);
        File file = file(data.uuid());
        long generation = generation(data.uuid());
        try {
            ioExecutor.execute(() -> {
                if (current(data, generation)) {
                    snapshotWriter.write(
                        file,
                        contents,
                        data.uuid());
                }
            });
        } catch (RejectedExecutionException ignored) {
            // Closing is fail-closed; no concurrent fallback writer is safe.
        }
        Runnable listener = saveListener;
        if (listener != null) {
            listener.run();
        }
    }

    /**
     * Queues a complete immutable YAML snapshot and completes only after the
     * replacement is durable. Callers must not block the Paper main thread on
     * the returned future.
     */
    public CompletableFuture<Boolean> saveDurable(PlayerData data) {
        if (cache.get(data.uuid()) != data) {
            plugin.getLogger().warning(
                    "Refused stale durable player-data snapshot for "
                            + data.uuid()
                            + " after a cache generation change.");
            return CompletableFuture.completedFuture(false);
        }
        indexName(data.name(), data.uuid());
        String contents = serialize(data);
        File target = file(data.uuid());
        long generation = generation(data.uuid());
        CompletableFuture<Boolean> result = new CompletableFuture<>();
        pendingDurableWrites.add(result);
        DurableWriteTask task = new DurableWriteTask(
                target,
                contents,
                data.uuid(),
                data,
                generation,
                result);
        try {
            ioExecutor.execute(task);
        } catch (RejectedExecutionException exception) {
            task.reject();
        }
        return result;
    }

    public boolean saveAndWait(PlayerData data) {
        try {
            return saveDurable(data).get();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return false;
        } catch (java.util.concurrent.ExecutionException exception) {
            plugin.getLogger().severe(
                    "Could not save player data for " + data.uuid() + ": "
                            + exception.getCause().getMessage());
            return false;
        }
    }

    public CompletableFuture<Boolean> reset(UUID uuid) {
        PlayerData previous = get(uuid, "");
        PlayerData reset = new PlayerData(
                uuid,
                previous.name(),
                1,
                0L,
                0,
                Set.of(),
                Set.of(),
                previous.challengeAwardProof(),
                previous.challengeResetProof(),
                previous.challengeKeyAwardProof(),
                previous.pendingAdvancementKeyReward().orElse(null));
        writeGenerations.computeIfAbsent(
                uuid,
                ignored -> new AtomicLong()).incrementAndGet();
        cache.put(uuid, reset);
        return saveDurable(reset);
    }

    /**
     * Applies the AdvancementXP leg of a Challenge reset exactly once.
     *
     * <p>A replay of the same reset ID persists the current snapshot without
     * clearing level/XP again. This both re-proves durability after an unknown
     * save outcome and preserves XP legitimately earned after the first
     * application.</p>
     */
    public CompletableFuture<Boolean> resetChallengeProgression(
            UUID resetId,
            UUID playerId
    ) {
        java.util.Objects.requireNonNull(resetId, "resetId");
        java.util.Objects.requireNonNull(playerId, "playerId");
        PlayerData previous = get(playerId, "");
        ChallengeResetProof proof = previous.challengeResetProof();
        if (!proof.validFor(playerId)) {
            plugin.getLogger().severe(
                    "SECURITY: Refused Challenge reset for " + playerId
                            + " because its durable reset proof is invalid.");
            return CompletableFuture.completedFuture(false);
        }
        if (proof.matches(resetId, playerId)) {
            return saveDurable(previous);
        }
        PlayerData reset = new PlayerData(
                playerId,
                previous.name(),
                1,
                0L,
                0,
                Set.of(),
                Set.of(),
                previous.challengeAwardProof(),
                ChallengeResetProof.applied(resetId, playerId),
                previous.challengeKeyAwardProof(),
                previous.pendingAdvancementKeyReward().orElse(null));
        writeGenerations.computeIfAbsent(
                playerId,
                ignored -> new AtomicLong()).incrementAndGet();
        cache.put(playerId, reset);
        return saveDurable(reset);
    }

    public void shutdown() {
        if (!closing.compareAndSet(false, true)) {
            return;
        }
        ioExecutor.shutdown();
        boolean drained = false;
        try {
            drained = ioExecutor.awaitTermination(
                    shutdownTimeoutMillis,
                    TimeUnit.MILLISECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
        if (!drained) {
            List<Runnable> abandoned = ioExecutor.shutdownNow();
            for (Runnable task : abandoned) {
                if (task instanceof DurableWriteTask durableWrite) {
                    durableWrite.reject();
                }
            }
            /*
             * Also release a caller whose currently-running filesystem call
             * ignored interruption. A late successful write is harmless: the
             * false result prevents the Challenge claim from being
             * acknowledged, and replay verifies the durable award proof.
             */
            pendingDurableWrites.forEach(future ->
                    future.complete(false));
            plugin.getLogger().severe(
                    "Player data IO exceeded the "
                            + shutdownTimeoutMillis
                            + " ms shutdown deadline. Pending durable writes "
                            + "were failed closed; no concurrent fallback "
                            + "writer was started.");
        }
    }

    private String serialize(PlayerData data) {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("name", data.name());
        yaml.set("level", data.level());
        yaml.set("xp", data.xp());
        yaml.set("rebirths", data.rebirths());
        yaml.set("rewarded-advancements", new ArrayList<>(data.rewardedAdvancements()));
        yaml.set("claimed-level-rewards", new ArrayList<>(data.claimedRewards()));
        ChallengeAwardProof proof = data.challengeAwardProof();
        yaml.set(
                "challenge-xp-award.sequence",
                proof.storedSequence());
        yaml.set(
                "challenge-xp-award.chain-sha256",
                proof.storedChainSha256());
        yaml.set(
                "challenge-xp-award.operation-id",
                proof.storedOperationId());
        yaml.set(
                "challenge-xp-award.receipt-sha256",
                proof.storedReceiptSha256());
        ChallengeResetProof resetProof = data.challengeResetProof();
        yaml.set(
                "challenge-xp-reset.operation-id",
                resetProof.storedOperationId());
        yaml.set(
                "challenge-xp-reset.player-id",
                resetProof.storedPlayerId());
        ChallengeKeyAwardProof keyProof = data.challengeKeyAwardProof();
        yaml.set("challenge-key-award.sequence", keyProof.storedSequence());
        yaml.set("challenge-key-award.chain-sha256", keyProof.storedChainSha256());
        yaml.set("challenge-key-award.operation-id", keyProof.storedOperationId());
        yaml.set("challenge-key-award.receipt-sha256", keyProof.storedReceiptSha256());
        yaml.set("challenge-key-award.state", keyProof.storedState());
        PendingAdvancementKeyReward pending =
                data.pendingAdvancementKeyReward().orElse(null);
        yaml.set("advancement-key-reward.pending.advancement",
                pending == null ? null : pending.advancement());
        yaml.set("advancement-key-reward.pending.keys",
                pending == null ? null : pending.keys());
        return yaml.saveToString();
    }

    private boolean writeSnapshot(
            File file,
            String contents,
            UUID uuid
    ) {
        Path target = file.toPath();
        IOException lastFailure = null;
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                /*
                 * The Challenge award acknowledgement is allowed to advance
                 * only after the shared durable replacement succeeds. Its
                 * temporary file is forced before the atomic/fallback move and
                 * failed attempts are cleaned before this ordered queue retries.
                */
                AtomicConfigWriter.writeUtf8(target, contents);
                return true;
            } catch (IOException exception) {
                lastFailure = exception;
                if (attempt < 3) {
                    try {
                        Thread.sleep(25L * attempt);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        }
        plugin.getLogger().severe(
                "Could not save player data for " + uuid + " after "
                        + "three ordered replacement attempts: "
                        + (lastFailure == null
                        ? "interrupted"
                        : lastFailure.getMessage()));
        return false;
    }

    private void buildNameIndex() {
        File[] files = playersFolder.listFiles((dir, fileName) -> fileName.endsWith(".yml"));
        if (files != null) {
            for (File file : files) {
                UUID uuid;
                try {
                    uuid = UUID.fromString(file.getName().replace(".yml", ""));
                } catch (IllegalArgumentException ignored) {
                    continue;
                }
                String storedName = YamlConfiguration.loadConfiguration(file).getString("name", "");
                indexName(storedName, uuid);
            }
        }
        nameIndexReady = true;
    }

    private void indexName(String name, UUID uuid) {
        if (name != null && !name.isBlank()) {
            nameIndex.put(name.toLowerCase(Locale.ROOT), uuid);
        }
    }

    private Optional<PlayerData> scanDiskForName(String wanted) {
        File[] files = playersFolder.listFiles((dir, fileName) -> fileName.endsWith(".yml"));
        if (files == null) {
            return Optional.empty();
        }
        for (File file : files) {
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
            String storedName = yaml.getString("name", "");
            if (storedName.toLowerCase(Locale.ROOT).equals(wanted)) {
                try {
                    UUID uuid = UUID.fromString(file.getName().replace(".yml", ""));
                    return Optional.of(get(uuid, storedName));
                } catch (IllegalArgumentException ignored) {
                    return Optional.empty();
                }
            }
        }
        return Optional.empty();
    }

    private PlayerData load(UUID uuid, String fallbackName) {
        File file = file(uuid);
        if (!file.exists()) {
            return new PlayerData(uuid, fallbackName == null ? "" : fallbackName, 1, 0L, Set.of(), Set.of());
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        Set<String> advancements = new HashSet<>(yaml.getStringList("rewarded-advancements"));
        Set<Integer> claims = new HashSet<>();
        for (String raw : yaml.getStringList("claimed-level-rewards")) {
            try {
                claims.add(Integer.parseInt(raw));
            } catch (NumberFormatException ignored) {
                // Ignore malformed claim entries.
            }
        }
        for (Integer value : yaml.getIntegerList("claimed-level-rewards")) {
            claims.add(value);
        }
        ChallengeAwardProof awardProof = ChallengeAwardProof.stored(
                yaml.get("challenge-xp-award.sequence", "0"),
                yaml.get("challenge-xp-award.chain-sha256", "0".repeat(64)),
                yaml.get("challenge-xp-award.operation-id", ""),
                yaml.get("challenge-xp-award.receipt-sha256", ""));
        if (!awardProof.valid()) {
            plugin.getLogger().severe(
                    "Invalid Challenge XP award proof for " + uuid
                            + "; Challenge XP awards are blocked for this player.");
        }
        ChallengeResetProof resetProof = ChallengeResetProof.stored(
                yaml.get("challenge-xp-reset.operation-id", ""),
                yaml.get("challenge-xp-reset.player-id", ""));
        if (!resetProof.validFor(uuid)) {
            plugin.getLogger().severe(
                    "Invalid Challenge XP reset proof for " + uuid
                            + "; Challenge progression resets are blocked for "
                            + "this player.");
        }
        ChallengeKeyAwardProof keyProof = ChallengeKeyAwardProof.stored(
                yaml.get("challenge-key-award.sequence", "0"),
                yaml.get("challenge-key-award.chain-sha256", "0".repeat(64)),
                yaml.get("challenge-key-award.operation-id", ""),
                yaml.get("challenge-key-award.receipt-sha256", ""),
                yaml.get("challenge-key-award.state", "NONE"));
        if (!keyProof.valid()) {
            plugin.getLogger().severe(
                    "Invalid Challenge Key award proof for " + uuid
                            + "; Challenge Key awards are blocked for this player.");
        }
        PendingAdvancementKeyReward pending = null;
        String pendingAdvancement = yaml.getString(
                "advancement-key-reward.pending.advancement", "");
        long pendingKeys = yaml.getLong("advancement-key-reward.pending.keys", 0L);
        if (!pendingAdvancement.isBlank() || pendingKeys != 0L) {
            try {
                pending = new PendingAdvancementKeyReward(
                        pendingAdvancement, pendingKeys);
                plugin.getLogger().severe(
                        "SECURITY: Advancement Key reward for " + uuid
                                + " is in manual hold (" + pendingAdvancement
                                + ", " + pendingKeys + " Keys). It will not be replayed automatically.");
            } catch (IllegalArgumentException exception) {
                plugin.getLogger().severe(
                        "Invalid pending Advancement Key reward for " + uuid
                                + "; all new Advancement Key rewards are blocked.");
                pending = new PendingAdvancementKeyReward("invalid:hold", 1L);
            }
        }
        return new PlayerData(
                uuid,
                yaml.getString("name", fallbackName == null ? "" : fallbackName),
                yaml.getInt("level", 1),
                yaml.getLong("xp", 0L),
                yaml.getInt("rebirths", 0),
                advancements,
                claims,
                awardProof,
                resetProof,
                keyProof,
                pending
        );
    }

    private File file(UUID uuid) {
        return new File(playersFolder, uuid + ".yml");
    }

    private void notifySaved() {
        Runnable listener = saveListener;
        if (listener != null) {
            listener.run();
        }
    }

    private long generation(UUID playerId) {
        return writeGenerations.computeIfAbsent(
                playerId,
                ignored -> new AtomicLong()).get();
    }

    private boolean current(PlayerData data, long generation) {
        return cache.get(data.uuid()) == data
                && generation(data.uuid()) == generation;
    }

    @FunctionalInterface
    interface SnapshotWriter {
        boolean write(File file, String contents, UUID uuid);
    }

    private final class DurableWriteTask implements Runnable {
        private final File target;
        private final String contents;
        private final UUID playerId;
        private final PlayerData data;
        private final long generation;
        private final CompletableFuture<Boolean> result;

        private DurableWriteTask(
                File target,
                String contents,
                UUID playerId,
                PlayerData data,
                long generation,
                CompletableFuture<Boolean> result
        ) {
            this.target = target;
            this.contents = contents;
            this.playerId = playerId;
            this.data = data;
            this.generation = generation;
            this.result = result;
        }

        @Override
        public void run() {
            boolean saved = false;
            try {
                if (current(data, generation)) {
                    saved = snapshotWriter.write(
                            target,
                            contents,
                            playerId);
                }
                if (saved) {
                    notifySaved();
                }
            } catch (RuntimeException exception) {
                plugin.getLogger().severe(
                        "Unexpected player data writer failure for "
                                + playerId + ": "
                                + exception.getMessage());
            } finally {
                pendingDurableWrites.remove(result);
                result.complete(saved);
            }
        }

        private void reject() {
            pendingDurableWrites.remove(result);
            result.complete(false);
        }
    }
}
