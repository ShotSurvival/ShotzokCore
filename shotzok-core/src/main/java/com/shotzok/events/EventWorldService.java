package com.shotzok.events;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.bukkit.Bukkit;
import org.bukkit.Difficulty;
import org.bukkit.GameRules;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.WorldType;
import org.bukkit.block.Biome;
import org.bukkit.configuration.ConfigurationSection;

final class EventWorldService {
    private static final String WORLD_PREFIX = "shotzok_event_";
    /** Exactly the names {@link #create} generates: prefix, preset id, base-36 time, 8 hex. */
    private static final Pattern GENERATED_WORLD_NAME = Pattern.compile(
            Pattern.quote(WORLD_PREFIX) + "[a-z0-9_-]+_[0-9a-z]+_[0-9a-f]{8}");
    /** Files every Paper world folder has; a folder without any is not swept. */
    private static final List<String> WORLD_MARKERS = List.of("level.dat", "uid.dat", "session.lock");
    private final ShotzokEventsPlugin module;
    private final Consumer<World> evacuator;

    EventWorldService(ShotzokEventsPlugin module) {
        this(module, world -> { });
    }

    /**
     * @param evacuator moves players still inside an event world out through
     *                  the manager's restore path before an unload retry
     */
    EventWorldService(ShotzokEventsPlugin module, Consumer<World> evacuator) {
        this.module = module;
        this.evacuator = evacuator;
    }

    WorldPreparation create(EventPreset preset) {
        if (!Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("Event worlds must be created on the main thread");
        }
        EventWorldTheme theme = theme(preset.themeId());
        long seed = preset.seed() == null ? ThreadLocalRandom.current().nextLong() : preset.seed();
        String worldName = WORLD_PREFIX + safeId(preset.id()) + "_"
                + Long.toUnsignedString(System.currentTimeMillis(), 36) + "_"
                + UUID.randomUUID().toString().substring(0, 8);
        WorldCreator creator = new WorldCreator(worldName)
                .environment(World.Environment.NORMAL)
                .type(WorldType.FLAT)
                // Paper decodes the vanilla flat settings even when our generator supplies all terrain.
                .generatorSettings("{\"layers\":[{\"block\":\"minecraft:air\",\"height\":1}],"
                        + "\"biome\":\"minecraft:plains\",\"structure_overrides\":[]}")
                .seed(seed)
                .generateStructures(false)
                .generator(new EventChunkGenerator(theme))
                .biomeProvider(new EventBiomeProvider(theme.biome()));
        World world = creator.createWorld();
        if (world == null) {
            throw new IllegalStateException("Paper returned no event world");
        }
        configure(world, preset, theme);
        int radius = Math.max(0, Math.min(8,
                module.config().getInt("world-generation.preload-chunk-radius", 2)));
        List<CompletableFuture<?>> chunks = new ArrayList<>();
        for (int x = -radius; x <= radius; x++) {
            for (int z = -radius; z <= radius; z++) {
                chunks.add(world.getChunkAtAsync(x, z, true));
            }
        }
        CompletableFuture<Void> ready = CompletableFuture.allOf(chunks.toArray(CompletableFuture[]::new));
        return new WorldPreparation(world, theme, seed, ready);
    }

    EventWorldTheme theme(String id) {
        ConfigurationSection section = module.config().getConfigurationSection("world-themes." + id);
        if (section == null) throw new IllegalArgumentException("Unknown world theme: " + id);
        NamespacedKey biomeKey = NamespacedKey.minecraft(section.getString("biome", "PLAINS")
                .toLowerCase(Locale.ROOT));
        Biome biome = RegistryAccess.registryAccess().getRegistry(RegistryKey.BIOME).get(biomeKey);
        if (biome == null) throw new IllegalArgumentException("Unknown biome in world theme " + id + ": " + biomeKey);
        List<EventWorldTheme.Layer> layers = new ArrayList<>();
        for (var rawLayer : section.getMapList("layers")) {
            Object rawMaterial = rawLayer.get("material");
            Material material = Material.matchMaterial(rawMaterial == null ? "" : String.valueOf(rawMaterial));
            int height = integer(rawLayer.get("height"));
            if (material == null || !material.isBlock()) {
                throw new IllegalArgumentException("Invalid block material in world theme " + id + ": " + rawMaterial);
            }
            layers.add(new EventWorldTheme.Layer(material, height));
        }
        EventWorldTheme theme = new EventWorldTheme(
                id,
                section.getString("name", id),
                section.getInt("base-y", 0),
                biome,
                layers);
        if (theme.surfaceY() < -60 || theme.surfaceY() > 300) {
            throw new IllegalArgumentException("Theme surface must be between Y -60 and Y 300: " + id);
        }
        return theme;
    }

    void cleanup(World world) {
        if (world == null || !isEventWorld(world.getName())) return;
        String worldName = world.getName();
        if (Bukkit.unloadWorld(world, false)) {
            cleanupStaleWorld(worldName);
            return;
        }
        /*
         * Unload refuses while anyone is still in the world. Move whoever is
         * left through the manager's restore-aware evacuation and retry once
         * on the next tick. If it still fails, the folder is removed by the
         * startup sweep after the next restart instead of lingering forever.
         */
        int remaining = world.getPlayers().size();
        try {
            evacuator.accept(world);
        } catch (RuntimeException exception) {
            module.plugin().getLogger().warning("Could not evacuate event world " + worldName + ": "
                    + exception.getMessage());
        }
        if (!module.plugin().isEnabled()) {
            module.plugin().getLogger().warning("Could not unload event world " + worldName
                    + " during shutdown; its folder will be deleted by the startup sweep.");
            return;
        }
        Bukkit.getScheduler().runTask(module.plugin(), () -> {
            World retry = Bukkit.getWorld(worldName);
            if (retry == null) {
                cleanupStaleWorld(worldName);
                return;
            }
            if (!Bukkit.unloadWorld(retry, false)) {
                module.plugin().getLogger().warning("Could not unload event world " + worldName
                        + " (" + remaining + " player(s) were still inside, "
                        + retry.getPlayers().size() + " after evacuation); its folder will be"
                        + " deleted by the startup sweep after the next restart.");
                return;
            }
            cleanupStaleWorld(worldName);
        });
    }

    void cleanupStaleWorld(String worldName) {
        Path target = safeWorldPath(worldName);
        if (target == null || !Files.exists(target)) return;
        Bukkit.getScheduler().runTaskAsynchronously(module.plugin(), () -> deleteWorldFolder(worldName, target));
    }

    /**
     * Startup sweep for event world folders a failed unload left behind.
     *
     * <p>Only folders this service created are candidates: a directory (never a
     * symbolic link) directly inside the world container whose name matches the
     * exact generated {@code shotzok_event_<preset>_<time>_<id>} pattern, that
     * carries a Minecraft world marker, is not a loaded world and is not in
     * {@code excluded}. Nothing else is ever touched.
     */
    void sweepLeftoverWorlds(Set<String> excluded) {
        List<Path> leftovers;
        try {
            leftovers = leftoverWorldFolders(
                    Bukkit.getWorldContainer().toPath(),
                    name -> Bukkit.getWorld(name) != null,
                    excluded);
        } catch (IOException | RuntimeException exception) {
            module.plugin().getLogger().warning("Could not scan for leftover event worlds: "
                    + exception.getMessage());
            return;
        }
        if (leftovers.isEmpty()) return;
        module.plugin().getLogger().info("Deleting " + leftovers.size()
                + " leftover event world folder(s): "
                + leftovers.stream().map(path -> path.getFileName().toString()).toList());
        Bukkit.getScheduler().runTaskAsynchronously(module.plugin(), () -> {
            for (Path leftover : leftovers) {
                deleteWorldFolder(leftover.getFileName().toString(), leftover);
            }
        });
    }

    static List<Path> leftoverWorldFolders(
            Path worldContainer,
            java.util.function.Predicate<String> loaded,
            Set<String> excluded
    ) throws IOException {
        Path container = worldContainer.toAbsolutePath().normalize();
        if (!Files.isDirectory(container, LinkOption.NOFOLLOW_LINKS)) return List.of();
        List<Path> leftovers = new ArrayList<>();
        try (var children = Files.list(container)) {
            for (Path child : children.toList()) {
                String name = child.getFileName().toString();
                if (!GENERATED_WORLD_NAME.matcher(name).matches()
                        || excluded.contains(name)
                        || loaded.test(name)
                        || Files.isSymbolicLink(child)
                        || !Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)
                        || !child.toAbsolutePath().normalize().getParent().equals(container)
                        || WORLD_MARKERS.stream().noneMatch(marker ->
                        Files.exists(child.resolve(marker), LinkOption.NOFOLLOW_LINKS))) {
                    continue;
                }
                leftovers.add(child);
            }
        }
        leftovers.sort(Comparator.naturalOrder());
        return List.copyOf(leftovers);
    }

    private void deleteWorldFolder(String worldName, Path target) {
        try (var paths = Files.walk(target)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        } catch (IOException exception) {
            module.plugin().getLogger().warning(
                    "Could not delete stale event world " + worldName + ": " + exception.getMessage());
        }
    }

    boolean isEventWorld(String worldName) {
        return worldName != null && worldName.startsWith(WORLD_PREFIX);
    }

    private void configure(World world, EventPreset preset, EventWorldTheme theme) {
        world.setAutoSave(false);
        world.setDifficulty(Difficulty.PEACEFUL);
        world.setTime(module.config().getLong("world-generation.time", 6000L));
        world.setStorm(false);
        world.setThundering(false);
        world.setSpawnLocation(0, theme.surfaceY() + 1, 0);
        world.setGameRule(GameRules.SPAWN_MOBS, false);
        world.setGameRule(GameRules.SPAWN_MONSTERS, false);
        world.setGameRule(GameRules.PVP, false);
        world.setGameRule(GameRules.ADVANCE_TIME, false);
        world.setGameRule(GameRules.ADVANCE_WEATHER, false);
        world.setGameRule(GameRules.FIRE_SPREAD_RADIUS_AROUND_PLAYER, 0);
        world.setGameRule(GameRules.MOB_GRIEFING, false);
        world.setGameRule(GameRules.SHOW_ADVANCEMENT_MESSAGES, false);
        world.setGameRule(GameRules.IMMEDIATE_RESPAWN, true);
        world.setGameRule(GameRules.KEEP_INVENTORY, false);
        world.getWorldBorder().setCenter(0D, 0D);
        world.getWorldBorder().setSize(preset.startRadius() * 2D);
        world.getWorldBorder().setDamageAmount(0D);
        world.getWorldBorder().setWarningDistance(
                module.config().getInt("world-generation.border-warning-distance", 10));
    }

    private Path safeWorldPath(String worldName) {
        if (!isEventWorld(worldName)) return null;
        Path container = Bukkit.getWorldContainer().toPath().toAbsolutePath().normalize();
        Path target = container.resolve(worldName).toAbsolutePath().normalize();
        return target.startsWith(container) ? target : null;
    }

    private int integer(Object value) {
        if (value instanceof Number number) return number.intValue();
        try {
            return Integer.parseInt(String.valueOf(value));
        } catch (NumberFormatException exception) {
            return 0;
        }
    }

    private String safeId(String id) {
        String safe = id == null ? "event" : id.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]", "-");
        return safe.isBlank() ? "event" : safe;
    }

    record WorldPreparation(World world, EventWorldTheme theme, long seed, CompletableFuture<Void> ready) {
    }
}
