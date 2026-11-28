package com.shotzok.challenges;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

final class ChallengeDataStore {
    private static final int MAXIMUM_WRITES_PER_DRAIN = 8;

    private final JavaPlugin plugin;
    private final File folder;
    private final ChallengeDataFileWriter fileWriter;
    private final Map<UUID, ChallengePlayerData> cache = new ConcurrentHashMap<>();
    private final Map<UUID, String> pendingWrites = new ConcurrentHashMap<>();
    private final Set<UUID> scheduledWrites = ConcurrentHashMap.newKeySet();
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "shotzok-challenges-io");
        thread.setDaemon(true);
        return thread;
    });

    ChallengeDataStore(JavaPlugin plugin, File folder) {
        this(plugin, folder, new ChallengeDataFileWriter(plugin, folder.toPath()));
    }

    ChallengeDataStore(JavaPlugin plugin, File folder, ChallengeDataFileWriter fileWriter) {
        this.plugin = plugin;
        this.folder = folder;
        this.fileWriter = fileWriter;
        if (!folder.exists() && !folder.mkdirs()) {
            plugin.getLogger().warning("Could not create challenge data folder.");
        }
    }

    ChallengePlayerData get(Player player, String cycleId) {
        ChallengePlayerData data = cache.computeIfAbsent(player.getUniqueId(), uuid -> load(uuid, player.getName(), cycleId));
        data.setName(player.getName());
        if (data.ensureCycle(cycleId)) {
            save(data);
        }
        return data;
    }

    void preload(Player player, String cycleId) {
        UUID uuid = player.getUniqueId();
        String name = player.getName();
        org.bukkit.scheduler.BukkitScheduler scheduler = plugin.getServer().getScheduler();
        try {
            ioExecutor.execute(() -> {
                ChallengePlayerData loaded = load(uuid, name, cycleId);
                scheduler.runTask(plugin, () -> cache.putIfAbsent(uuid, loaded));
            });
        } catch (RejectedExecutionException ignored) {
            // Lazy loading will handle this player if the plugin is still active.
        }
    }

    void save(ChallengePlayerData data) {
        enqueue(data.uuid(), serialize(data));
    }

    private void enqueue(UUID uuid, String contents) {
        pendingWrites.put(uuid, contents);
        scheduleDrain(uuid);
    }

    private void scheduleDrain(UUID uuid) {
        if (!scheduledWrites.add(uuid)) {
            return;
        }
        try {
            ioExecutor.execute(() -> drain(uuid));
        } catch (RejectedExecutionException ignored) {
            scheduledWrites.remove(uuid);
            // shutdown() performs a final synchronous fallback if required.
        }
    }

    private void drain(UUID uuid) {
        try {
            for (int write = 0; write < MAXIMUM_WRITES_PER_DRAIN; write++) {
                String contents = pendingWrites.remove(uuid);
                if (contents == null) {
                    return;
                }
                fileWriter.write(uuid, contents);
            }
        } finally {
            scheduledWrites.remove(uuid);
            if (pendingWrites.containsKey(uuid)) {
                scheduleDrain(uuid);
            }
        }
    }

    boolean saveAndWait(ChallengePlayerData data) {
        String contents = serialize(data);
        UUID uuid = data.uuid();
        pendingWrites.remove(uuid);
        try {
            return ioExecutor.submit(() -> {
                pendingWrites.remove(uuid);
                return fileWriter.write(uuid, contents);
            }).get();
        } catch (RejectedExecutionException exception) {
            return fileWriter.write(uuid, contents);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return false;
        } catch (ExecutionException exception) {
            plugin.getLogger().severe("Could not persist challenge claim for " + data.uuid() + ": " + exception.getMessage());
            return false;
        }
    }

    void reset(UUID uuid) throws IOException {
        cache.remove(uuid);
        pendingWrites.remove(uuid);
        try {
            ioExecutor.submit(() -> {
                try {
                    Files.deleteIfExists(file(uuid).toPath());
                } catch (IOException exception) {
                    throw new java.io.UncheckedIOException(exception);
                }
            }).get();
        } catch (RejectedExecutionException exception) {
            Files.deleteIfExists(file(uuid).toPath());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while resetting challenge data.", exception);
        } catch (ExecutionException exception) {
            Throwable cause = exception.getCause();
            if (cause instanceof java.io.UncheckedIOException unchecked) {
                throw unchecked.getCause();
            }
            throw new IOException("Could not reset challenge data.", cause);
        }
    }

    void shutdown() {
        for (ChallengePlayerData data : cache.values()) {
            enqueue(data.uuid(), serialize(data));
        }
        ioExecutor.shutdown();
        try {
            if (!ioExecutor.awaitTermination(10, TimeUnit.SECONDS)) {
                plugin.getLogger().warning("Challenge data writes did not finish in time; writing cached data synchronously.");
                ioExecutor.shutdownNow();
                try {
                    ioExecutor.awaitTermination(2, TimeUnit.SECONDS);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                }
                pendingWrites.clear();
                for (ChallengePlayerData data : cache.values()) {
                    fileWriter.write(data.uuid(), serialize(data));
                }
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            ioExecutor.shutdownNow();
            pendingWrites.clear();
            for (ChallengePlayerData data : cache.values()) {
                fileWriter.write(data.uuid(), serialize(data));
            }
        }
    }

    private ChallengePlayerData load(UUID uuid, String fallbackName, String fallbackCycle) {
        File file = file(uuid);
        if (!file.isFile()) {
            return new ChallengePlayerData(uuid, fallbackName, fallbackCycle, "", Map.of(), Map.of());
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        return new ChallengePlayerData(
                uuid,
                yaml.getString("name", fallbackName),
                yaml.getString("cycle", fallbackCycle),
                yaml.getString("pinned-challenge", ""),
                longs(yaml.getConfigurationSection("progress")),
                longs(yaml.getConfigurationSection("completions")));
    }

    private Map<String, Long> longs(ConfigurationSection section) {
        Map<String, Long> values = new HashMap<>();
        if (section == null) {
            return values;
        }
        for (String key : section.getKeys(false)) {
            values.put(key, Math.max(0L, section.getLong(key, 0L)));
        }
        return values;
    }

    private String serialize(ChallengePlayerData data) {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("name", data.name());
        yaml.set("cycle", data.cycleId());
        if (!data.pinnedChallengeId().isBlank()) {
            yaml.set("pinned-challenge", data.pinnedChallengeId());
        }
        data.progressSnapshot().forEach((id, value) -> yaml.set("progress." + id, value));
        data.completionsSnapshot().forEach((id, value) -> yaml.set("completions." + id, value));
        return yaml.saveToString();
    }

    private File file(UUID uuid) {
        return new File(folder, uuid + ".yml");
    }
}
