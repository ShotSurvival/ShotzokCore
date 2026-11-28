package com.shotzok.homes;

import com.shotzok.core.AtomicConfigWriter;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Location;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

/**
 * Per-player home storage in {@code data/homes/<uuid>.yml}.
 *
 * <p>Every write replaces the file atomically. A file that cannot be read or
 * parsed is never treated as "no homes": that used to let the next
 * {@code /home set} write a one-home file over every home the player had. The
 * unreadable file is moved aside to {@code <uuid>.yml.corrupt-<millis>} for
 * staff to repair, and the player's homes stay unavailable - reads return
 * nothing and every change is refused with {@link HomesStorageException} -
 * until the server restarts or staff reset that player's homes.
 */
public final class HomesService {
    private final Logger logger;
    private final File homesFolder;
    private final Map<UUID, Map<Integer, HomeData>> cache = new HashMap<>();
    private final Set<UUID> unavailable = new HashSet<>();
    private java.util.function.Consumer<Player> homeSaved = ignored -> { };

    public HomesService(ShotzokHomesPlugin plugin) {
        this(new File(plugin.getDataFolder(), "homes"), plugin.getLogger());
        homeSaved = player -> plugin.bukkitPlugin().analyticsAction(player, "home-saved");
    }

    HomesService(File homesFolder, Logger logger) {
        this.logger = logger;
        this.homesFolder = homesFolder;
        if (!homesFolder.exists() && !homesFolder.mkdirs()) {
            logger.warning("Could not create homes data folder.");
        }
    }

    /** Read-only view; empty when the player's homes are unavailable. */
    public Map<Integer, HomeData> homes(UUID uuid) {
        Map<Integer, HomeData> loaded = loaded(uuid);
        return loaded == null ? Map.of() : java.util.Collections.unmodifiableMap(loaded);
    }

    /** False when this player's home file could not be read this session. */
    public boolean available(UUID uuid) {
        return loaded(uuid) != null;
    }

    public Optional<HomeData> home(UUID uuid, int slot) {
        return Optional.ofNullable(homes(uuid).get(slot));
    }

    public HomeData setHome(Player player, int slot) {
        UUID uuid = player.getUniqueId();
        Map<Integer, HomeData> homes = writable(uuid);
        Location location = player.getLocation();
        HomeData existing = homes.get(slot);
        String name = existing == null ? "Home " + slot : existing.name();
        HomeData home = new HomeData(
                slot,
                name,
                location.getWorld().getName(),
                location.getX(),
                location.getY(),
                location.getZ(),
                location.getYaw(),
                location.getPitch()
        );
        homes.put(slot, home);
        saveOrRestore(uuid, homes, slot, existing);
        homeSaved.accept(player);
        return home;
    }

    public Optional<HomeData> rename(UUID uuid, int slot, String name) {
        Map<Integer, HomeData> homes = writable(uuid);
        HomeData existing = homes.get(slot);
        if (existing == null) {
            return Optional.empty();
        }
        HomeData renamed = new HomeData(slot, name, existing.world(), existing.x(), existing.y(), existing.z(), existing.yaw(), existing.pitch());
        homes.put(slot, renamed);
        saveOrRestore(uuid, homes, slot, existing);
        return Optional.of(renamed);
    }

    public Optional<HomeData> delete(UUID uuid, int slot) {
        Map<Integer, HomeData> homes = writable(uuid);
        HomeData removed = homes.remove(slot);
        if (removed != null) {
            saveOrRestore(uuid, homes, slot, removed);
        }
        return Optional.ofNullable(removed);
    }

    public void reset(UUID uuid) throws IOException {
        cache.remove(uuid);
        unavailable.remove(uuid);
        Files.deleteIfExists(file(uuid).toPath());
    }

    private Map<Integer, HomeData> loaded(UUID uuid) {
        if (unavailable.contains(uuid)) {
            return null;
        }
        Map<Integer, HomeData> cached = cache.get(uuid);
        if (cached != null) {
            return cached;
        }
        try {
            Map<Integer, HomeData> homes = load(uuid);
            cache.put(uuid, homes);
            return homes;
        } catch (IOException exception) {
            unavailable.add(uuid);
            logger.severe("Homes for " + uuid + " are unavailable until restart or reset: "
                    + exception.getMessage());
            return null;
        }
    }

    private Map<Integer, HomeData> writable(UUID uuid) {
        Map<Integer, HomeData> homes = loaded(uuid);
        if (homes == null) {
            throw new HomesStorageException("Homes for " + uuid + " are unavailable.");
        }
        return homes;
    }

    private void saveOrRestore(UUID uuid, Map<Integer, HomeData> homes, int slot, HomeData previous) {
        try {
            save(uuid, homes);
        } catch (IOException exception) {
            if (previous == null) {
                homes.remove(slot);
            } else {
                homes.put(slot, previous);
            }
            logger.severe("Could not save homes for " + uuid + ": " + exception.getMessage());
            throw new HomesStorageException("Could not save homes for " + uuid + ".", exception);
        }
    }

    private Map<Integer, HomeData> load(UUID uuid) throws IOException {
        Map<Integer, HomeData> homes = new HashMap<>();
        File file = file(uuid);
        if (!file.exists()) {
            return homes;
        }

        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.loadFromString(Files.readString(file.toPath(), StandardCharsets.UTF_8));
        } catch (InvalidConfigurationException | IOException | RuntimeException exception) {
            throw new IOException(quarantine(file, exception), exception);
        }
        ConfigurationSection section = yaml.getConfigurationSection("homes");
        if (section == null) {
            return homes;
        }

        for (String key : section.getKeys(false)) {
            try {
                int slot = Integer.parseInt(key);
                String path = "homes." + key;
                String world = yaml.getString(path + ".location.world", "");
                if (world.isBlank()) {
                    continue;
                }
                homes.put(slot, new HomeData(
                        slot,
                        yaml.getString(path + ".name", "Home " + slot),
                        world,
                        yaml.getDouble(path + ".location.x"),
                        yaml.getDouble(path + ".location.y"),
                        yaml.getDouble(path + ".location.z"),
                        (float) yaml.getDouble(path + ".location.yaw"),
                        (float) yaml.getDouble(path + ".location.pitch")
                ));
            } catch (NumberFormatException ignored) {
                // Ignore malformed home slot keys.
            }
        }
        return homes;
    }

    /** Moves an unreadable file aside and returns a description for the log. */
    private String quarantine(File file, Exception cause) {
        Path source = file.toPath();
        Path target = source.resolveSibling(file.getName() + ".corrupt-" + System.currentTimeMillis());
        try {
            Files.move(source, target);
            return file.getName() + " could not be read (" + cause.getMessage()
                    + "); moved to " + target.getFileName() + " for repair";
        } catch (IOException moveFailure) {
            return file.getName() + " could not be read (" + cause.getMessage()
                    + ") and could not be moved aside (" + moveFailure.getMessage()
                    + "); it was left untouched";
        }
    }

    private void save(UUID uuid, Map<Integer, HomeData> homes) throws IOException {
        YamlConfiguration yaml = new YamlConfiguration();
        for (HomeData home : homes.values()) {
            String path = "homes." + home.slot();
            yaml.set(path + ".name", home.name());
            yaml.set(path + ".location.world", home.world());
            yaml.set(path + ".location.x", home.x());
            yaml.set(path + ".location.y", home.y());
            yaml.set(path + ".location.z", home.z());
            yaml.set(path + ".location.yaw", home.yaw());
            yaml.set(path + ".location.pitch", home.pitch());
        }
        if (!homesFolder.isDirectory() && !homesFolder.mkdirs()) {
            throw new IOException("Could not create " + homesFolder);
        }
        AtomicConfigWriter.writeUtf8(file(uuid).toPath(), yaml.saveToString());
    }

    private File file(UUID uuid) {
        return new File(homesFolder, uuid + ".yml");
    }
}
