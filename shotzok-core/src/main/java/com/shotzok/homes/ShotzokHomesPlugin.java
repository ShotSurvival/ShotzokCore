package com.shotzok.homes;

import com.shotzok.core.DestinationTeleport;
import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.OwnerConfigLoader;
import com.shotzok.core.OwnerConfigProfile;
import com.shotzok.core.WorldTravelConfigValidation;
import com.shotzok.core.TeleportMovement;
import com.shotzok.core.text.ConfigText;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import java.util.concurrent.atomic.AtomicInteger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.Server;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;

public final class ShotzokHomesPlugin implements Listener {

    private final ShotzokCorePlugin plugin;
    private final File dataFolder;
    private final OwnerConfigLoader configLoader;
    private YamlConfiguration config;
    private HomesService homesService;
    private HomesDialog homesDialog;
    private HomesChestMenu homesChestMenu;
    private final Map<UUID, PendingTeleport> pendingTeleports = new HashMap<>();
    private final Map<UUID, Long> teleportCooldowns = new HashMap<>();
    private final DestinationTeleport teleports;

    public ShotzokHomesPlugin(ShotzokCorePlugin plugin) {
        this.plugin = plugin;
        this.teleports = new DestinationTeleport(plugin);
        this.dataFolder = new File(plugin.getDataFolder(), "data");
        this.configLoader = new OwnerConfigLoader(
                plugin,
                OwnerConfigProfile.HOMES);
    }

    public void onEnable() {
        initializeConfig();
        migrateLegacyData();
        this.homesService = new HomesService(this);
        this.homesDialog = new HomesDialog(this, homesService);
        this.homesChestMenu = new HomesChestMenu(this, homesService);
        getServer().getPluginManager().registerEvents(homesChestMenu, plugin);
        getServer().getPluginManager().registerEvents(this, plugin);
    }

    public void onDisable() {
        for (PendingTeleport pending : pendingTeleports.values()) {
            pending.cancel();
        }
        pendingTeleports.clear();
    }

    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player) || !player.hasPermission("shotzokhomes.use")) {
            return List.of();
        }
        if (args.length == 1) {
            List<String> values = new ArrayList<>(List.of("set", "tp", "teleport", "rename", "delete", "help"));
            if (sender.hasPermission("shotzokhomes.admin")) {
                values.add("admin");
            }
            if (sender.hasPermission("shotzokhomes.reload")) {
                values.add("reload");
            }
            return filter(values, args[0]);
        }
        String sub = args[0].toLowerCase();
        if (sub.equals("admin")) {
            return adminTabComplete(player, args);
        }
        if (args.length == 2 && List.of("set", "rename", "delete", "del", "remove").contains(sub)) {
            return filter(availableSlots(player), args[1]);
        }
        if (args.length >= 2 && List.of("tp", "teleport").contains(sub)) {
            return filter(homeTargets(player), join(args, 1));
        }
        return List.of();
    }

    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            if (!sender.hasPermission("shotzokhomes.reload")) {
                message(sender, "no-permission");
                return true;
            }
            if (!reloadConfigSafely()) {
                return true;
            }
            message(sender, "reloaded");
            return true;
        }

        if (!(sender instanceof Player player)) {
            message(sender, "player-only");
            return true;
        }
        if (!player.hasPermission("shotzokhomes.use")) {
            message(player, "no-permission");
            return true;
        }

        if (args.length == 0 || openedFromMenu(args)) {
            openHomes(player, openedFromMenu(args));
            return true;
        }

        String sub = args[0].toLowerCase();
        if (!sub.equals("admin") && !sub.equals("help")
                && !homesService.available(player.getUniqueId())) {
            storageUnavailable(player);
            return true;
        }
        try {
            return switch (sub) {
                case "admin" -> adminCommand(player, args);
                case "set" -> setCommand(player, args);
                case "tp", "teleport" -> teleportCommand(player, args);
                case "delete", "del", "remove" -> deleteCommand(player, args);
                case "rename" -> renameCommand(player, args);
                case "help" -> {
                    message(player, "help");
                    yield true;
                }
                default -> {
                    message(player, "help");
                    yield true;
                }
            };
        } catch (HomesStorageException exception) {
            storageUnavailable(player);
            return true;
        }
    }

    /**
     * Tells a player their homes could not be read or saved. The text is
     * {@code messages.storage-unavailable}, with a code default because the
     * key is not in shipped or existing owner configs.
     */
    public void storageUnavailable(CommandSender sender) {
        String raw = getConfig().getString("messages.storage-unavailable",
                "&cYour homes could not be loaded or saved right now. Nothing was changed; please tell staff.");
        if (raw == null || raw.isBlank()) {
            return;
        }
        sender.sendMessage(ConfigText.parse(getConfig().getString("messages.prefix", "") + raw, Map.of()));
    }

    public void openHomes(Player player) {
        openHomes(player, false);
    }

    /**
     * Dialog or chest, decided by the shared Settings client rule (Floodgate,
     * Geyser, the Bedrock name prefixes, the global dialog switch and the
     * dialog protocol floor). {@code homes.yml client-support.dialogs.enabled}
     * can only opt Homes out of dialogs; its old {@code minimum-protocol} is
     * no longer read, because a second copy of the rule is how Homes once
     * showed dialogs to prefixed Bedrock players.
     */
    boolean shouldUseDialog(Player player) {
        return getConfig().getBoolean("client-support.dialogs.enabled", true)
                && plugin.shouldUseDialog(player);
    }

    public void openHomes(Player player, boolean returnToMenu) {
        if (!homesService.available(player.getUniqueId())) {
            storageUnavailable(player);
            return;
        }
        if (shouldUseDialog(player)) {
            try {
                homesDialog.openList(player, returnToMenu);
                return;
            } catch (RuntimeException exception) {
                getLogger().warning("Could not open homes dialog for " + player.getName() + ", using fallback GUI: " + exception.getMessage());
            }
        }
        homesChestMenu.openList(player);
    }

    public boolean validSlot(Player player, int slot) {
        return HomeSlotPolicy.isUnlocked(
                slot,
                homeLimit(player),
                homesService.home(player.getUniqueId(), slot).isPresent());
    }

    public boolean entitledSlot(Player player, int slot) {
        return HomeSlotPolicy.isEntitled(slot, homeLimit(player));
    }

    public int homeLimit(Player player) {
        int limit = Math.max(1, getConfig().getInt("limits.default", 3));
        return getConfig().getMapList("limits.permission-limits").stream()
                .filter(rule -> player.hasPermission(String.valueOf(rule.get("permission"))))
                .filter(rule -> rule.get("homes") instanceof Number)
                .map(rule -> Math.max(1, ((Number) rule.get("homes")).intValue()))
                .max(Comparator.naturalOrder())
                .orElse(limit);
    }

    public int displayHomeLimit(Player player) {
        int limit = homeLimit(player);
        int storedDisplay = homesService.homes(player.getUniqueId()).keySet().stream()
                .filter(slot -> slot >= 1)
                .max(Comparator.naturalOrder())
                .orElse(limit);
        if (!getConfig().getBoolean("locked-homes.enabled", true)) {
            return Math.max(limit, storedDisplay);
        }
        int configuredDisplay = Math.max(1, getConfig().getInt("locked-homes.display-slots", 5));
        int permissionDisplay = getConfig().getMapList("limits.permission-limits").stream()
                .filter(rule -> rule.get("homes") instanceof Number)
                .map(rule -> Math.max(1, ((Number) rule.get("homes")).intValue()))
                .max(Comparator.naturalOrder())
                .orElse(limit);
        return Math.max(storedDisplay, Math.max(configuredDisplay, permissionDisplay));
    }

    public void sendLockedHomeUpsell(Player player) {
        String storeLink = getConfig().getString("locked-homes.store-link", "https://example.com/store");
        Map<String, String> replacements = Map.of(
                "store_link", storeLink,
                "storelink", storeLink
        );
        String rawChat = legacyStoreTokens(getConfig().getString(
                "locked-homes.chat-message", "&aStore: {storelink}"));
        if (!rawChat.isBlank()) {
            Component chatMessage = ConfigText.parse(rawChat, replacements);
            if (!storeLink.isBlank()) {
                chatMessage = chatMessage.clickEvent(ClickEvent.openUrl(storeLink));
            }
            player.sendMessage(chatMessage);
        }
        String rawActionbar = legacyStoreTokens(getConfig().getString(
                "locked-homes.actionbar", "&aLink has been sent in chat."));
        if (!rawActionbar.isBlank()) {
            player.sendActionBar(ConfigText.parse(rawActionbar, replacements));
        }
        playTeleportSound(player, "locked-homes.sound");
    }

    public void teleportToHome(Player player, int slot) {
        if (!validSlot(player, slot)) {
            message(player, "invalid-slot");
            return;
        }
        HomeData home = homesService.home(player.getUniqueId(), slot).orElse(null);
        if (home == null) {
            message(player, "home-missing");
            return;
        }
        Location location = home.location();
        if (location == null) {
            message(player, "missing-world");
            return;
        }
        startTeleport(player, home, location);
    }

    public Optional<HomeData> resolveHome(Player player, String target) {
        return resolveHome(player.getUniqueId(), target).filter(home -> validSlot(player, home.slot()));
    }

    public Optional<HomeData> resolveHome(UUID uuid, String target) {
        String wanted = target == null ? "" : target.trim();
        if (wanted.isBlank()) {
            return Optional.empty();
        }
        try {
            int slot = Integer.parseInt(wanted);
            return homesService.home(uuid, slot);
        } catch (NumberFormatException ignored) {
            // Match by home name below.
        }
        return homesService.homes(uuid).values().stream()
                .filter(home -> home.name().equalsIgnoreCase(wanted))
                .findFirst();
    }

    public String sanitizeHomeName(String input) {
        String cleaned = input == null ? "" : input.replaceAll("[\\r\\n\\t]", " ").replaceAll("\\s+", " ").trim();
        int max = maxHomeNameLength();
        if (cleaned.length() > max) {
            cleaned = cleaned.substring(0, max).trim();
        }
        return cleaned;
    }

    public int maxHomeNameLength() {
        return 24;
    }

    public void message(CommandSender sender, String key) {
        message(sender, key, Map.of());
    }

    public void message(CommandSender sender, String key, Map<String, String> replacements) {
        String prefix = getConfig().getString("messages.prefix", "");
        if (getConfig().isList("messages." + key)) {
            for (String line : getConfig().getStringList("messages." + key)) {
                if (line == null || line.isBlank()) {
                    continue;
                }
                sender.sendMessage(ConfigText.parse(line, replacements));
            }
            return;
        }
        String raw = getConfig().getString("messages." + key, key);
        if (raw == null || raw.isBlank()) {
            return;
        }
        sender.sendMessage(ConfigText.parse(prefix + raw, replacements));
    }

    public void openAdminHomes(Player admin, UUID targetUuid, String targetName) {
        if (!homesService.available(targetUuid)) {
            storageUnavailable(admin);
            return;
        }
        if (homesService.homes(targetUuid).isEmpty()) {
            message(admin, "admin-no-homes", Map.of("player", targetName));
            return;
        }
        if (shouldUseDialog(admin)) {
            try {
                homesDialog.openAdminList(admin, targetUuid, targetName);
                return;
            } catch (RuntimeException exception) {
                getLogger().warning("Could not open admin homes dialog for " + admin.getName() + ", using fallback GUI: " + exception.getMessage());
            }
        }
        homesChestMenu.openAdminList(admin, targetUuid, targetName);
    }

    public void resetPlayerData(UUID uuid) throws IOException {
        homesService.reset(uuid);
    }

    public void teleportAdminToHome(Player admin, UUID targetUuid, String targetName, int slot) {
        if (!admin.hasPermission("shotzokhomes.admin")) {
            message(admin, "no-permission");
            admin.closeInventory();
            return;
        }
        HomeData home = homesService.home(targetUuid, slot).orElse(null);
        if (home == null) {
            message(admin, "home-missing");
            return;
        }
        Location location = home.location();
        if (location == null) {
            message(admin, "missing-world");
            return;
        }
        // A player's home is often in a chunk nobody has loaded: load it off-thread.
        teleports.teleport(admin, location, null, moved -> {
            if (!moved) {
                message(admin, "teleport-failed");
                return;
            }
            playTeleportSound(admin, "teleport.sounds.success");
            message(admin, "admin-teleported", Map.of("player", targetName, "home", home.name()));
        });
    }

    public void actionBar(Player player, String key) {
        actionBar(player, key, Map.of());
    }

    public void actionBar(Player player, String key, Map<String, String> replacements) {
        String raw = getConfig().getString("messages." + key, key);
        if (raw == null || raw.isBlank()) {
            return;
        }
        player.sendActionBar(ConfigText.parse(raw, replacements));
    }

    public YamlConfiguration getConfig() {
        return config;
    }

    public File getDataFolder() {
        return dataFolder;
    }

    public Server getServer() {
        return plugin.getServer();
    }

    public Logger getLogger() {
        return plugin.getLogger();
    }

    public ShotzokCorePlugin bukkitPlugin() {
        return plugin;
    }

    public void openMainMenu(Player player) {
        plugin.openMainMenu(player);
    }

    private boolean openedFromMenu(String[] args) {
        return args.length == 1 && args[0].equalsIgnoreCase("__menu");
    }

    private boolean setCommand(Player player, String[] args) {
        Integer slot = slot(player, args);
        if (slot == null) {
            return true;
        }
        HomeData home = homesService.setHome(player, slot);
        message(player, "home-created", Map.of("home", home.name()));
        return true;
    }

    private boolean adminCommand(Player admin, String[] args) {
        if (!admin.hasPermission("shotzokhomes.admin")) {
            message(admin, "no-permission");
            return true;
        }
        if (args.length < 2) {
            message(admin, "help");
            return true;
        }
        Optional<TargetPlayer> target = targetPlayer(args[1]);
        if (target.isEmpty()) {
            message(admin, "admin-player-not-found");
            return true;
        }
        TargetPlayer targetPlayer = target.get();
        if (args.length == 2) {
            openAdminHomes(admin, targetPlayer.uuid(), targetPlayer.name());
            return true;
        }
        String action = args[2].toLowerCase();
        if (action.equals("homes")) {
            openAdminHomes(admin, targetPlayer.uuid(), targetPlayer.name());
            return true;
        }
        if (action.equals("tp") || action.equals("teleport")) {
            if (args.length < 4) {
                message(admin, "help");
                return true;
            }
            String homeTarget = join(args, 3);
            resolveHome(targetPlayer.uuid(), homeTarget).ifPresentOrElse(home -> teleportAdminToHome(admin, targetPlayer.uuid(), targetPlayer.name(), home.slot()), () -> message(admin, "home-missing"));
            return true;
        }
        message(admin, "help");
        return true;
    }

    private boolean teleportCommand(Player player, String[] args) {
        if (args.length < 2) {
            message(player, "help");
            return true;
        }
        String target = join(args, 1);
        resolveHome(player, target).ifPresentOrElse(home -> teleportToHome(player, home.slot()), () -> message(player, "home-missing"));
        return true;
    }

    private boolean deleteCommand(Player player, String[] args) {
        Integer slot = slot(player, args);
        if (slot == null) {
            return true;
        }
        homesService.delete(player.getUniqueId(), slot).ifPresentOrElse(deleted -> message(player, "home-deleted", Map.of("home", deleted.name())), () -> message(player, "home-missing"));
        return true;
    }

    private boolean renameCommand(Player player, String[] args) {
        Integer slot = slot(player, args);
        if (slot == null) {
            return true;
        }
        if (args.length < 3) {
            message(player, "rename-help", Map.of("slot", String.valueOf(slot)));
            return true;
        }
        StringBuilder rawName = new StringBuilder();
        for (int index = 2; index < args.length; index++) {
            if (!rawName.isEmpty()) {
                rawName.append(' ');
            }
            rawName.append(args[index]);
        }
        String name = sanitizeHomeName(rawName.toString());
        if (name.isBlank()) {
            message(player, "invalid-name", Map.of("max", String.valueOf(maxHomeNameLength())));
            return true;
        }
        homesService.rename(player.getUniqueId(), slot, name).ifPresentOrElse(renamed -> message(player, "home-renamed", Map.of("home", renamed.name())), () -> message(player, "home-missing"));
        return true;
    }

    private Integer slot(Player player, String[] args) {
        if (args.length < 2) {
            message(player, "help");
            return null;
        }
        try {
            int slot = Integer.parseInt(args[1]);
            if (!validSlot(player, slot)) {
                message(player, "invalid-slot");
                return null;
            }
            return slot;
        } catch (NumberFormatException exception) {
            message(player, "invalid-slot");
            return null;
        }
    }

    private String legacyStoreTokens(String input) {
        return (input == null ? "" : input)
                .replace("{storelink}", "%storelink%")
                .replace("{store_link}", "%store_link%");
    }

    private Component legacy(String input) {
        return ConfigText.item(input == null ? "" : input, Map.of());
    }

    private void startTeleport(Player player, HomeData home, Location destination) {
        UUID uuid = player.getUniqueId();
        if (pendingTeleports.containsKey(uuid) || teleports.inFlight(uuid)) {
            actionBar(player, "teleport-already-pending");
            return;
        }

        long now = System.currentTimeMillis();
        long cooldownUntil = teleportCooldowns.getOrDefault(uuid, 0L);
        if (cooldownUntil > now) {
            actionBar(player, "teleport-cooldown", Map.of("seconds", String.valueOf(Math.max(1L, (cooldownUntil - now + 999L) / 1000L))));
            return;
        }

        int warmupSeconds = player.hasPermission(getConfig().getString("teleport.bypass-warmup-permission", "shotzokhomes.teleport.instant"))
                ? 0
                : Math.max(0, getConfig().getInt("teleport.warmup-seconds", 5));
        if (warmupSeconds <= 0) {
            completeTeleport(player, home, destination, null);
            return;
        }

        actionBar(player, "teleport-starting", Map.of("home", home.name(), "seconds", String.valueOf(warmupSeconds)));
        playTeleportSound(player, "teleport.sounds.countdown");
        Location start = player.getLocation();
        // The countdown hides the destination chunk load.
        DestinationTeleport.Preload preload = teleports.preload(destination);
        BukkitTask warmupTask = getServer().getScheduler().runTaskLater(plugin, () -> {
            pendingTeleports.remove(uuid);
            if (!player.isOnline()) {
                preload.release();
                return;
            }
            completeTeleport(player, home, destination, preload);
        }, warmupSeconds * 20L);

        BukkitTask countdownTask = null;
        if (warmupSeconds > 1) {
            countdownTask = new BukkitRunnable() {
                private int seconds = warmupSeconds - 1;

                @Override
                public void run() {
                    if (!pendingTeleports.containsKey(uuid) || !player.isOnline()) {
                        cancel();
                        return;
                    }
                    if (seconds <= 0) {
                        cancel();
                        return;
                    }
                    actionBar(player, "teleport-countdown", Map.of("seconds", String.valueOf(seconds)));
                    playTeleportSound(player, "teleport.sounds.countdown");
                    seconds--;
                }
            }.runTaskTimer(plugin, 20L, 20L);
        }
        pendingTeleports.put(uuid, new PendingTeleport(warmupTask, countdownTask, start, preload));
    }

    private void completeTeleport(
            Player player, HomeData home, Location destination, DestinationTeleport.Preload preload) {
        teleports.teleport(player, destination, preload, moved -> {
            if (!moved) {
                actionBar(player, "teleport-failed");
                return;
            }
            playTeleportSound(player, "teleport.sounds.success");
            int cooldownSeconds = teleportCooldownSeconds(player);
            if (cooldownSeconds > 0) {
                teleportCooldowns.put(player.getUniqueId(), System.currentTimeMillis() + cooldownSeconds * 1000L);
            }
            actionBar(player, "teleporting", Map.of("home", home.name()));
            plugin.analyticsAction(player, "home-teleported");
        });
    }

    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        PendingTeleport pending = pendingTeleports.get(event.getPlayer().getUniqueId());
        if (pending == null || event.getTo() == null
                || !TeleportMovement.hasMovedOneBlock(pending.start(), event.getTo())) {
            return;
        }
        pending.cancel();
        pendingTeleports.remove(event.getPlayer().getUniqueId());
        playTeleportSound(event.getPlayer(), "teleport.sounds.cancel");
        actionBar(event.getPlayer(), "teleport-cancelled");
    }

    /**
     * Real damage cancels a home warmup, so /home cannot be used to escape a
     * fight. Uses the shared {@link TeleportMovement#damageCancelsWarmup} rule:
     * cancelled and zero-damage hits do not count.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof Player player)
                || !TeleportMovement.damageCancelsWarmup(event)
                || !getConfig().getBoolean("teleport.cancel-on-damage", true)) {
            return;
        }
        PendingTeleport pending = pendingTeleports.remove(player.getUniqueId());
        if (pending == null) {
            return;
        }
        pending.cancel();
        playTeleportSound(player, "teleport.sounds.cancel");
        String raw = getConfig().getString("messages.teleport-cancelled-damage",
                "&cTeleport cancelled because you took damage");
        if (raw != null && !raw.isBlank()) {
            player.sendActionBar(ConfigText.parse(raw, Map.of()));
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        teleports.forget(event.getPlayer().getUniqueId());
        PendingTeleport pending = pendingTeleports.remove(event.getPlayer().getUniqueId());
        if (pending != null) {
            pending.cancel();
        }
    }

    private void playTeleportSound(Player player, String path) {
        if (!getConfig().getBoolean(path + ".enabled", true)) {
            return;
        }
        String soundName = getConfig().getString(path + ".sound", "UI_BUTTON_CLICK");
        Sound sound;
        try {
            sound = com.shotzok.core.sound.ConfiguredSoundAdapter.byName(soundName);
        } catch (IllegalArgumentException exception) {
            getLogger().warning("Invalid homes sound in config at " + path + ".sound: " + soundName);
            return;
        }
        float volume = (float) getConfig().getDouble(path + ".volume", 1.0D);
        float pitch = (float) getConfig().getDouble(path + ".pitch", 1.0D);
        player.playSound(player.getLocation(), sound, volume, pitch);
    }

    private int teleportCooldownSeconds(Player player) {
        int defaultCooldown = Math.max(0, getConfig().getInt("teleport.cooldown-seconds", 30));
        return getConfig().getMapList("teleport.cooldown-permissions").stream()
                .filter(rule -> player.hasPermission(String.valueOf(rule.get("permission"))))
                .filter(rule -> rule.get("seconds") instanceof Number)
                .map(rule -> Math.max(0, ((Number) rule.get("seconds")).intValue()))
                .min(Comparator.naturalOrder())
                .orElse(defaultCooldown);
    }

    private List<String> availableSlots(Player player) {
        Set<Integer> available = new HashSet<>();
        for (int slot = 1; slot <= homeLimit(player); slot++) {
            available.add(slot);
        }
        homesService.homes(player.getUniqueId()).keySet().stream()
                .filter(slot -> slot >= 1)
                .forEach(available::add);
        return available.stream()
                .sorted()
                .map(String::valueOf)
                .toList();
    }

    private List<String> homeTargets(Player player) {
        List<String> targets = new ArrayList<>();
        for (HomeData home : homesService.homes(player.getUniqueId()).values()) {
            if (validSlot(player, home.slot())) {
                targets.add(String.valueOf(home.slot()));
                targets.add(home.name());
            }
        }
        return targets;
    }

    private List<String> adminTabComplete(Player admin, String[] args) {
        if (!admin.hasPermission("shotzokhomes.admin")) {
            return List.of();
        }
        if (args.length == 2) {
            return playerNameSuggestions(args[1]);
        }
        if (args.length == 3) {
            return filter(List.of("homes", "tp", "teleport"), args[2]);
        }
        if (args.length >= 4 && List.of("tp", "teleport").contains(args[2].toLowerCase())) {
            Optional<TargetPlayer> target = targetPlayer(args[1]);
            if (target.isEmpty()) {
                return List.of();
            }
            return filter(homeTargets(target.get().uuid()), join(args, 3));
        }
        return List.of();
    }

    private List<String> homeTargets(UUID uuid) {
        List<String> targets = new ArrayList<>();
        for (HomeData home : homesService.homes(uuid).values()) {
            targets.add(String.valueOf(home.slot()));
            targets.add(home.name());
        }
        return targets;
    }

    private static final int MAX_OFFLINE_SUGGESTIONS = 50;

    /**
     * Name suggestions for {@code /homes admin <player>}.
     *
     * <p>Tab completion runs on the main thread for every keystroke, so the
     * offline history is only walked once the admin has typed something and the
     * walk stops at {@link #MAX_OFFLINE_SUGGESTIONS}. Membership is tested
     * against a set rather than the result list, which used to make the whole
     * pass quadratic in the number of players the server has ever seen.
     */
    private List<String> playerNameSuggestions(String prefix) {
        String needle = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        List<String> names = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Player player : getServer().getOnlinePlayers()) {
            String name = player.getName();
            if (name.toLowerCase(Locale.ROOT).startsWith(needle)
                    && seen.add(name.toLowerCase(Locale.ROOT))) {
                names.add(name);
            }
        }
        if (needle.isBlank()) {
            return names;
        }
        int added = 0;
        for (OfflinePlayer player : getServer().getOfflinePlayers()) {
            if (added >= MAX_OFFLINE_SUGGESTIONS) {
                break;
            }
            String name = player.getName();
            if (name == null || !name.toLowerCase(Locale.ROOT).startsWith(needle)
                    || !seen.add(name.toLowerCase(Locale.ROOT))) {
                continue;
            }
            names.add(name);
            added++;
        }
        return names;
    }

    /**
     * Resolves an admin's target without walking the whole player history.
     *
     * <p>{@code getOfflinePlayerIfCached} answers from Paper's user cache and
     * never blocks on a Mojang lookup, so a name the server has never seen is a
     * miss rather than a stall.
     */
    private Optional<TargetPlayer> targetPlayer(String name) {
        Player online = getServer().getPlayerExact(name);
        if (online != null) {
            return Optional.of(new TargetPlayer(online.getUniqueId(), online.getName()));
        }
        OfflinePlayer cached = getServer().getOfflinePlayerIfCached(name);
        if (cached != null && cached.getName() != null) {
            return Optional.of(new TargetPlayer(cached.getUniqueId(), cached.getName()));
        }
        return Optional.empty();
    }

    private List<String> filter(List<String> values, String prefix) {
        String lower = prefix == null ? "" : prefix.toLowerCase();
        return values.stream().filter(value -> value.toLowerCase().startsWith(lower)).toList();
    }

    private String join(String[] args, int start) {
        StringBuilder builder = new StringBuilder();
        for (int index = start; index < args.length; index++) {
            if (!builder.isEmpty()) {
                builder.append(' ');
            }
            builder.append(args[index]);
        }
        return builder.toString();
    }

    private void initializeConfig() {
        File legacyConfig = new File("plugins/ShotzokHomes/config.yml");
        try {
            this.config = configLoader.loadInitialValidated(
                    legacyConfig.toPath(),
                    WorldTravelConfigValidation::homes);
            if (configLoader.lastLoadMutated()) {
                getLogger().info(
                        "Updated homes.yml with missing default options.");
            }
        } catch (IOException exception) {
            getLogger().severe(
                    "Could not initialize homes.yml: "
                            + exception.getMessage());
            throw new IllegalStateException(
                    "Could not initialize homes.yml.",
                    exception);
        }
    }

    private boolean reloadConfigSafely() {
        OwnerConfigLoader.ReloadResult<YamlConfiguration> result =
                configLoader.reloadValidated(WorldTravelConfigValidation::homes);
        if (!result.accepted()) {
            return false;
        }
        this.config = result.value();
        if (configLoader.lastLoadMutated()) {
            getLogger().info("Updated homes.yml with missing default options.");
        }
        return true;
    }

    private void migrateLegacyData() {
        if (!dataFolder.exists() && !dataFolder.mkdirs()) {
            getLogger().warning("Could not create homes data folder.");
        }
        File target = new File(dataFolder, "homes");
        File legacyHomes = new File("plugins/ShotzokHomes/homes");
        if (legacyHomes.isDirectory()) {
            int copied = copyMissingDirectoryFiles(legacyHomes, target);
            if (copied > 0) {
                getLogger().info("Migrated " + copied + " missing homes player data file(s) from ShotzokHomes.");
            }
        }
    }

    private void copyDirectory(File source, File target) {
        try {
            Files.walk(source.toPath()).forEach(path -> {
                try {
                    File destination = target.toPath().resolve(source.toPath().relativize(path)).toFile();
                    if (Files.isDirectory(path)) {
                        if (!destination.exists() && !destination.mkdirs()) {
                            getLogger().warning("Could not create folder " + destination.getPath() + ".");
                        }
                    } else {
                        copyFile(path.toFile(), destination);
                    }
                } catch (RuntimeException exception) {
                    throw exception;
                }
            });
        } catch (IOException exception) {
            getLogger().warning("Could not migrate " + source.getPath() + ": " + exception.getMessage());
        }
    }

    private int copyMissingDirectoryFiles(File source, File target) {
        AtomicInteger copied = new AtomicInteger();
        try {
            Files.walk(source.toPath()).forEach(path -> {
                try {
                    File destination = target.toPath().resolve(source.toPath().relativize(path)).toFile();
                    if (Files.isDirectory(path)) {
                        if (!destination.exists() && !destination.mkdirs()) {
                            getLogger().warning("Could not create folder " + destination.getPath() + ".");
                        }
                        return;
                    }
                    if (destination.exists()) {
                        return;
                    }
                    copyFile(path.toFile(), destination);
                    copied.incrementAndGet();
                } catch (RuntimeException exception) {
                    throw exception;
                }
            });
        } catch (IOException exception) {
            getLogger().warning("Could not migrate " + source.getPath() + ": " + exception.getMessage());
        }
        return copied.get();
    }

    private void copyFile(File source, File target) {
        try {
            File parent = target.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                getLogger().warning("Could not create folder for " + target.getPath() + ".");
                return;
            }
            Files.copy(source.toPath(), target.toPath(), StandardCopyOption.COPY_ATTRIBUTES);
        } catch (IOException exception) {
            getLogger().warning("Could not migrate " + source.getPath() + ": " + exception.getMessage());
        }
    }

    private record PendingTeleport(
            BukkitTask warmupTask,
            BukkitTask countdownTask,
            Location start,
            DestinationTeleport.Preload preload
    ) {
        private void cancel() {
            warmupTask.cancel();
            if (countdownTask != null) {
                countdownTask.cancel();
            }
            preload.release();
        }
    }

    private record TargetPlayer(UUID uuid, String name) {
    }
}
