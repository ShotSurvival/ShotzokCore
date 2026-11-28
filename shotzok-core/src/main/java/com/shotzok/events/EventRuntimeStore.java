package com.shotzok.events;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.GameMode;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;

final class EventRuntimeStore {
    private final File file;
    private final Logger logger;
    private boolean healthy = true;

    EventRuntimeStore(File pluginDataFolder, Logger logger) {
        this.file = new File(new File(new File(pluginDataFolder, "data"), "events"), "runtime.yml");
        this.logger = logger;
    }

    RecoveryState load() {
        YamlConfiguration yaml = new YamlConfiguration();
        if (file.isFile()) {
            try {
                yaml.load(file);
            } catch (IOException | InvalidConfigurationException exception) {
                healthy = false;
                logger.severe("Could not load event runtime recovery data: " + exception.getMessage());
                return new RecoveryState("", Map.of(), Map.of(), Map.of(), Map.of(), Map.of());
            }
        }
        Map<UUID, EventReturnLocation> returns = new HashMap<>();
        ConfigurationSection section = yaml.getConfigurationSection("returns");
        if (section != null) {
            for (String rawUuid : section.getKeys(false)) {
                try {
                    UUID uuid = UUID.fromString(rawUuid);
                    String path = "returns." + rawUuid;
                    returns.put(uuid, new EventReturnLocation(
                            yaml.getString(path + ".world", ""),
                            yaml.getDouble(path + ".x"),
                            yaml.getDouble(path + ".y"),
                            yaml.getDouble(path + ".z"),
                            (float) yaml.getDouble(path + ".yaw"),
                            (float) yaml.getDouble(path + ".pitch")));
                } catch (IllegalArgumentException exception) {
                    logger.warning("Ignored invalid UUID in event runtime data: " + rawUuid);
                }
            }
        }
        Map<UUID, EventPlayerSnapshot> snapshots = new HashMap<>();
        ConfigurationSection snapshotSection = yaml.getConfigurationSection("snapshots");
        if (snapshotSection != null) {
            for (String rawUuid : snapshotSection.getKeys(false)) {
                try {
                    UUID uuid = UUID.fromString(rawUuid);
                    String path = "snapshots." + rawUuid;
                    snapshots.put(uuid, new EventPlayerSnapshot(
                            itemArray(yaml.getList(path + ".storage"), 36),
                            itemArray(yaml.getList(path + ".armor"), 4),
                            yaml.getItemStack(path + ".offhand"),
                            itemArray(yaml.getList(path + ".ender-chest"), 27),
                            yaml.getInt(path + ".held-item-slot", 0),
                            combatState(yaml, path + ".state")));
                } catch (IllegalArgumentException exception) {
                    logger.warning("Ignored invalid UUID in event snapshot data: " + rawUuid);
                }
            }
        }
        Map<UUID, EventSpectatorSession> spectators = new HashMap<>();
        ConfigurationSection spectatorSection = yaml.getConfigurationSection("spectators");
        if (spectatorSection != null) {
            for (String rawUuid : spectatorSection.getKeys(false)) {
                try {
                    UUID uuid = UUID.fromString(rawUuid);
                    String path = "spectators." + rawUuid;
                    EventReturnLocation location = location(yaml, path + ".return");
                    spectators.put(uuid, new EventSpectatorSession(
                            yaml.getString(path + ".event-world", ""),
                            location,
                            gameMode(yaml.getString(path + ".game-mode", "SURVIVAL")),
                            yaml.getBoolean(path + ".allow-flight", false),
                            yaml.getBoolean(path + ".flying", false)));
                } catch (IllegalArgumentException exception) {
                    logger.warning("Ignored invalid spectator in event runtime data: " + rawUuid);
                }
            }
        }
        Map<UUID, UUID> restoreIds = new HashMap<>();
        ConfigurationSection restoring = yaml.getConfigurationSection("restore-ids");
        if (restoring != null) {
            for (String rawUuid : restoring.getKeys(false)) {
                try {
                    restoreIds.put(UUID.fromString(rawUuid), UUID.fromString(restoring.getString(rawUuid, "")));
                } catch (IllegalArgumentException exception) {
                    healthy = false;
                    throw new IllegalStateException("Invalid event restore identity; recovery is blocked", exception);
                }
            }
        }
        Map<UUID, PendingEventReward> rewards = new java.util.LinkedHashMap<>();
        ConfigurationSection rewardSection = yaml.getConfigurationSection("pending-rewards");
        if (rewardSection != null) {
            for (String rawId : rewardSection.getKeys(false)) {
                String path = "pending-rewards." + rawId;
                try {
                    UUID id = UUID.fromString(rawId);
                    rewards.put(id, new PendingEventReward(
                            id,
                            UUID.fromString(yaml.getString(path + ".player", "")),
                            yaml.getString(path + ".name", ""),
                            yaml.getString(path + ".event", ""),
                            yaml.getInt(path + ".place", 1),
                            yaml.getStringList(path + ".commands")));
                } catch (IllegalArgumentException exception) {
                    // Never guess a recipient. Log everything staff need to pay it manually.
                    logger.severe("Dropped unreadable pending event reward " + rawId + " (player="
                            + yaml.getString(path + ".player", "?") + ", commands="
                            + yaml.getStringList(path + ".commands") + "); pay it manually if still owed.");
                }
            }
        }
        return new RecoveryState(
                yaml.getString("active.world", ""),
                Map.copyOf(returns),
                Map.copyOf(snapshots),
                Map.copyOf(spectators), Map.copyOf(restoreIds),
                java.util.Collections.unmodifiableMap(rewards));
    }

    synchronized void save(
            ActiveEvent active,
            Map<UUID, EventReturnLocation> returns,
            Map<UUID, EventPlayerSnapshot> snapshots,
            Map<UUID, EventSpectatorSession> spectators
    ) throws IOException {
        save(active, returns, snapshots, spectators, Map.of());
    }

    synchronized void save(
            ActiveEvent active,
            Map<UUID, EventReturnLocation> returns,
            Map<UUID, EventPlayerSnapshot> snapshots,
            Map<UUID, EventSpectatorSession> spectators,
            Map<UUID, UUID> restoreIds
    ) throws IOException {
        save(active, returns, snapshots, spectators, restoreIds, Map.of());
    }

    synchronized void save(
            ActiveEvent active,
            Map<UUID, EventReturnLocation> returns,
            Map<UUID, EventPlayerSnapshot> snapshots,
            Map<UUID, EventSpectatorSession> spectators,
            Map<UUID, UUID> restoreIds,
            Map<UUID, PendingEventReward> pendingRewards
    ) throws IOException {
        if (!healthy) throw new IOException("Refusing to overwrite malformed event runtime data");
        YamlConfiguration yaml = new YamlConfiguration();
        restoreIds.forEach((player, id) -> yaml.set("restore-ids." + player, id.toString()));
        if (active != null) {
            yaml.set("active.preset-id", active.preset().id());
            yaml.set("active.world", active.worldName());
            yaml.set("active.phase", active.phase().name());
            yaml.set("active.created-at", active.createdAtMillis());
            yaml.set("active.join-ends-at", active.joinEndsAtMillis());
            yaml.set("active.participants", active.participants().stream().map(UUID::toString).toList());
        }
        for (Map.Entry<UUID, EventReturnLocation> entry : returns.entrySet()) {
            String path = "returns." + entry.getKey();
            EventReturnLocation location = entry.getValue();
            yaml.set(path + ".world", location.worldName());
            yaml.set(path + ".x", location.x());
            yaml.set(path + ".y", location.y());
            yaml.set(path + ".z", location.z());
            yaml.set(path + ".yaw", location.yaw());
            yaml.set(path + ".pitch", location.pitch());
        }
        for (Map.Entry<UUID, EventPlayerSnapshot> entry : snapshots.entrySet()) {
            String path = "snapshots." + entry.getKey();
            EventPlayerSnapshot snapshot = entry.getValue();
            yaml.set(path + ".storage", java.util.Arrays.asList(snapshot.storage()));
            yaml.set(path + ".armor", java.util.Arrays.asList(snapshot.armor()));
            yaml.set(path + ".offhand", snapshot.offhand());
            yaml.set(path + ".ender-chest", java.util.Arrays.asList(snapshot.enderChest()));
            yaml.set(path + ".held-item-slot", snapshot.heldItemSlot());
            EventPlayerSnapshot.CombatState state = snapshot.combatState();
            if (state != null) {
                yaml.set(path + ".state.health", state.health());
                yaml.set(path + ".state.food-level", state.foodLevel());
                yaml.set(path + ".state.saturation", state.saturation());
                yaml.set(path + ".state.exhaustion", state.exhaustion());
                yaml.set(path + ".state.experience", state.experience());
                yaml.set(path + ".state.level", state.level());
                yaml.set(path + ".state.total-experience", state.totalExperience());
                yaml.set(path + ".state.game-mode", state.gameMode().name());
                yaml.set(path + ".state.allow-flight", state.allowFlight());
                yaml.set(path + ".state.flying", state.flying());
                yaml.set(path + ".state.fire-ticks", state.fireTicks());
                yaml.set(path + ".state.potion-effects", state.potionEffects());
            }
        }
        for (Map.Entry<UUID, EventSpectatorSession> entry : spectators.entrySet()) {
            String path = "spectators." + entry.getKey();
            EventSpectatorSession spectator = entry.getValue();
            yaml.set(path + ".event-world", spectator.eventWorldName());
            writeLocation(yaml, path + ".return", spectator.returnLocation());
            yaml.set(path + ".game-mode", spectator.gameMode().name());
            yaml.set(path + ".allow-flight", spectator.allowFlight());
            yaml.set(path + ".flying", spectator.flying());
        }
        for (PendingEventReward reward : pendingRewards.values()) {
            String path = "pending-rewards." + reward.id();
            yaml.set(path + ".player", reward.playerId().toString());
            yaml.set(path + ".name", reward.playerName());
            yaml.set(path + ".event", reward.eventName());
            yaml.set(path + ".place", reward.place());
            yaml.set(path + ".commands", reward.commands());
        }
        atomicSave(yaml);
    }

    private static EventReturnLocation location(YamlConfiguration yaml, String path) {
        return new EventReturnLocation(
                yaml.getString(path + ".world", ""),
                yaml.getDouble(path + ".x"),
                yaml.getDouble(path + ".y"),
                yaml.getDouble(path + ".z"),
                (float) yaml.getDouble(path + ".yaw"),
                (float) yaml.getDouble(path + ".pitch"));
    }

    private static void writeLocation(
            YamlConfiguration yaml,
            String path,
            EventReturnLocation location
    ) {
        yaml.set(path + ".world", location.worldName());
        yaml.set(path + ".x", location.x());
        yaml.set(path + ".y", location.y());
        yaml.set(path + ".z", location.z());
        yaml.set(path + ".yaw", location.yaw());
        yaml.set(path + ".pitch", location.pitch());
    }

    private static GameMode gameMode(String raw) {
        try {
            return GameMode.valueOf(raw == null ? "SURVIVAL" : raw);
        } catch (IllegalArgumentException exception) {
            return GameMode.SURVIVAL;
        }
    }

    private static EventPlayerSnapshot.CombatState combatState(YamlConfiguration yaml, String path) {
        if (!yaml.contains(path + ".game-mode")) return null;
        GameMode gameMode;
        try {
            gameMode = GameMode.valueOf(yaml.getString(path + ".game-mode", "SURVIVAL"));
        } catch (IllegalArgumentException exception) {
            gameMode = GameMode.SURVIVAL;
        }
        java.util.List<PotionEffect> effects = new java.util.ArrayList<>();
        java.util.List<?> rawEffects = yaml.getList(path + ".potion-effects");
        if (rawEffects != null) {
            for (Object value : rawEffects) {
                if (value instanceof PotionEffect effect) effects.add(effect);
            }
        }
        return new EventPlayerSnapshot.CombatState(
                yaml.getDouble(path + ".health", 20D),
                yaml.getInt(path + ".food-level", 20),
                (float) yaml.getDouble(path + ".saturation", 5D),
                (float) yaml.getDouble(path + ".exhaustion", 0D),
                (float) yaml.getDouble(path + ".experience", 0D),
                yaml.getInt(path + ".level", 0),
                yaml.getInt(path + ".total-experience", 0),
                gameMode,
                yaml.getBoolean(path + ".allow-flight", false),
                yaml.getBoolean(path + ".flying", false),
                yaml.getInt(path + ".fire-ticks", 0),
                effects);
    }

    private static ItemStack[] itemArray(java.util.List<?> source, int size) {
        ItemStack[] result = new ItemStack[size];
        if (source == null) return result;
        for (int index = 0; index < Math.min(size, source.size()); index++) {
            Object value = source.get(index);
            if (value instanceof ItemStack item) result[index] = item.clone();
        }
        return result;
    }

    private void atomicSave(YamlConfiguration yaml) throws IOException {
        File parent = file.getParentFile();
        if (parent != null) Files.createDirectories(parent.toPath());
        File temporary = new File(parent, file.getName() + "." + UUID.randomUUID() + ".tmp");
        yaml.save(temporary);
        try (var channel = java.nio.channels.FileChannel.open(temporary.toPath(),
                java.nio.file.StandardOpenOption.WRITE)) {
            channel.force(true);
        }
        try {
            Files.move(temporary.toPath(), file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary.toPath());
        }
    }

    record RecoveryState(
            String staleWorldName,
            Map<UUID, EventReturnLocation> returns,
            Map<UUID, EventPlayerSnapshot> snapshots,
            Map<UUID, EventSpectatorSession> spectators,
            Map<UUID, UUID> restoreIds,
            Map<UUID, PendingEventReward> pendingRewards
    ) {
    }
}
