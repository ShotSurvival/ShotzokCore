package com.shotzok.afk;

import com.sk89q.worldedit.IncompleteRegionException;
import com.sk89q.worldedit.LocalSession;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.regions.Region;
import com.shotzok.core.OwnerConfigLoader;
import com.shotzok.core.OwnerConfigProfile;
import com.shotzok.core.ShotzokCorePlugin;
import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.scheduler.BukkitTask;

public final class ShotzokAfkPlugin implements Listener {
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();
    private final ShotzokCorePlugin plugin;
    private final OwnerConfigLoader configLoader;
    private YamlConfiguration config;
    private List<AfkArea> areas = List.of();
    private final RewardTimer rewardTimer = new RewardTimer();
    private final Set<UUID> pendingPayouts = new HashSet<>();
    private final Set<UUID> activeAccounts = new HashSet<>();
    private BukkitTask rewardTask;
    private long generation;
    private boolean ready;

    public ShotzokAfkPlugin(ShotzokCorePlugin plugin) {
        this.plugin = plugin;
        this.configLoader = new OwnerConfigLoader(plugin, OwnerConfigProfile.AFK_REWARDS);
    }

    public void onEnable() {
        try {
            AfkConfigMigration.importLegacy(plugin.getDataFolder().toPath());
            publishConfig(configLoader.loadInitialValidated(this::decodeConfig));
        } catch (IOException | RuntimeException exception) {
            plugin.getLogger().log(Level.SEVERE, "AFK rewards disabled: afk-rewards.yml failed validation.", exception);
            return;
        }
        ready = true;
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        restartRewardEngine();
    }

    public void onDisable() {
        ready = false;
        generation++;
        cancelRewardEngine();
        rewardTimer.clear();
        activeAccounts.clear();
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID account = event.getPlayer().getUniqueId();
        rewardTimer.remove(account);
        activeAccounts.remove(account);
    }

    public boolean onAreaCommand(CommandSender sender, String[] args) {
        if (config == null) {
            return true;
        }
        if (!sender.hasPermission("shotzokcore.afkarea.admin")) {
            message(sender, "no-permission", Map.of());
            return true;
        }
        if (!ready) {
            message(sender, "unavailable", Map.of());
            return true;
        }
        if (args.length == 0) {
            message(sender, "area-usage", Map.of());
            return true;
        }
        return switch (args[0].toLowerCase(Locale.ROOT)) {
            case "create" -> createArea(sender, args);
            case "delete" -> deleteArea(sender, args);
            case "list" -> listAreas(sender);
            case "reload" -> reloadAreas(sender);
            default -> {
                message(sender, "area-usage", Map.of());
                yield true;
            }
        };
    }

    public List<String> onAreaTabComplete(CommandSender sender, String[] args) {
        if (!ready || config == null
                || !sender.hasPermission("shotzokcore.afkarea.admin")) {
            return List.of();
        }
        if (args.length == 1) {
            return startsWith(args[0], List.of("create", "delete", "list", "reload"));
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("delete")) {
            return startsWith(args[1], areas.stream().map(AfkArea::id).toList());
        }
        return List.of();
    }

    public boolean isInsideAfkArea(Location location) {
        return areas.stream().anyMatch(area -> area.contains(location));
    }

    private boolean createArea(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            message(sender, "player-only", Map.of());
            return true;
        }
        if (args.length != 2) {
            message(player, "area-usage", Map.of());
            return true;
        }
        String id = normalizeAreaId(args[1]);
        if (!validAreaId(id)) {
            message(player, "area-invalid-id", Map.of());
            return true;
        }
        if (config.contains("areas." + id)) {
            message(player, "area-exists", Map.of("area", id));
            return true;
        }
        if (!plugin.getServer().getPluginManager().isPluginEnabled("FastAsyncWorldEdit")
                && !plugin.getServer().getPluginManager().isPluginEnabled("WorldEdit")) {
            message(player, "area-worldedit-missing", Map.of());
            return true;
        }
        AreaSelection selection = worldEditSelection(player);
        if (selection == null) {
            message(player, "area-selection-missing", Map.of());
            return true;
        }
        AfkArea area = new AfkArea(
                id,
                selection.world(),
                selection.minX(),
                selection.minY(),
                selection.minZ(),
                selection.maxX(),
                selection.maxY(),
                selection.maxZ());
        if (!saveAreaConfig(
                player,
                candidate -> AfkAreaConfig.write(candidate, area))) {
            return true;
        }
        message(player, "area-created", Map.of("area", id, "world", area.world()));
        return true;
    }

    private boolean deleteArea(CommandSender sender, String[] args) {
        if (args.length != 2) {
            message(sender, "area-usage", Map.of());
            return true;
        }
        String id = normalizeAreaId(args[1]);
        if (!validAreaId(id)) {
            message(sender, "area-invalid-id", Map.of());
            return true;
        }
        if (!config.contains("areas." + id)) {
            message(sender, "area-not-found", Map.of("area", id));
            return true;
        }
        if (!saveAreaConfig(
                sender,
                candidate -> candidate.set("areas." + id, null))) {
            return true;
        }
        message(sender, "area-deleted", Map.of("area", id));
        return true;
    }

    private boolean listAreas(CommandSender sender) {
        if (areas.isEmpty()) {
            message(sender, "area-list-empty", Map.of());
            return true;
        }
        String names = String.join(", ", areas.stream().map(AfkArea::id).toList());
        message(sender, "area-list", Map.of("areas", names, "count", String.valueOf(areas.size())));
        return true;
    }

    private boolean reloadAreas(CommandSender sender) {
        OwnerConfigLoader.ReloadResult<LoadedConfig> result =
                configLoader.reloadValidated(this::decodeConfig);
        if (!result.accepted()) {
            message(sender, "area-save-failed", Map.of());
            return true;
        }
        publishConfig(result.value());
        restartRewardEngine();
        message(sender, "area-reloaded", Map.of("count", String.valueOf(areas.size())));
        return true;
    }

    private void restartRewardEngine() {
        generation++;
        cancelRewardEngine();
        rewardTimer.clear();
        activeAccounts.clear();
        boolean enabled = ready && config.getBoolean("enabled", true)
                && config.getBoolean("rewards.enabled", true);
        plugin.manageTimedKeyRewardsExternally(enabled);
        if (enabled) rewardTask = plugin.getServer().getScheduler()
                .runTaskTimer(plugin, this::runRewardTick, 20L, 20L);
    }

    private void cancelRewardEngine() {
        if (rewardTask != null) {
            rewardTask.cancel();
            rewardTask = null;
        }
    }

    private void runRewardTick() {
        if (!ready) return;
        int interval = config.getInt("rewards.interval-seconds", 60);
        Set<UUID> eligible = new HashSet<>();
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            UUID account = player.getUniqueId();
            RewardMode mode = RewardMode.forPlayer(isInsideAfkArea(player.getLocation()),
                    rankPermissions().stream().anyMatch(player::hasPermission));
            double amount = rewardAmount(mode);
            if (mode == RewardMode.NONE || amount <= 0D) continue;
            eligible.add(account);
            if (pendingPayouts.contains(account)) continue;
            RewardTimer.Tick tick = rewardTimer.advance(account, interval);
            if (mode.afkArea()) player.sendActionBar(component(replace(
                    config.getString("rewards.actionbar-countdown", "&eAFK Reward in &f%seconds%s"),
                    Map.of("seconds", String.valueOf(tick.displayedSeconds())))));
            if (tick.payoutDue()) issuePayout(account, mode, amount);
        }
        for (UUID previous : activeAccounts) {
            if (!eligible.contains(previous)) rewardTimer.remove(previous);
        }
        activeAccounts.clear();
        activeAccounts.addAll(eligible);
    }

    private List<String> rankPermissions() {
        List<String> configured = config.getStringList("rewards.rank-permissions").stream()
                .filter(permission -> !permission.isBlank()).toList();
        return configured.isEmpty() ? List.of("shotzokcore.keyshop.minute-key") : configured;
    }

    private double rewardAmount(RewardMode mode) {
        return switch (mode) {
            case AFK_NORMAL -> config.getDouble("rewards.afk-normal-amount", 1D);
            case PASSIVE_RANKED -> config.getDouble("rewards.passive-ranked-amount", 1D);
            case NONE -> 0D;
        };
    }

    private void issuePayout(UUID account, RewardMode mode, double amount) {
        pendingPayouts.add(account);
        long payoutGeneration = generation;
        // The one Keys currency id; a blank id while Keyshop is down makes the
        // deposit fail (and retry) rather than guess.
        plugin.depositKeys(account, plugin.keyCurrency(), amount).whenComplete((success, failure) -> {
            if (!plugin.isEnabled()) return;
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                pendingPayouts.remove(account);
                if (!ready || generation != payoutGeneration) return;
                Player player = plugin.getServer().getPlayer(account);
                if (failure == null && success == com.shotzok.keyshop.KeyDepositResult.APPLIED) {
                    if (player != null && RewardNotificationPolicy.shouldNotify(mode.afkArea(),
                            plugin.passiveKeyNotificationsEnabled(player))) {
                        player.sendActionBar(component(replace(
                                config.getString("rewards.actionbar-payout", "&a+%amount% %key_word%"),
                                Map.of("amount", formatAmount(amount), "key_word", amount == 1D ? "Key" : "Keys"))));
                    }
                } else if (failure == null && success == com.shotzok.keyshop.KeyDepositResult.UNKNOWN) {
                    // The deposit may have committed; an early retry could pay this
                    // interval twice, so the account simply waits for its next interval.
                    plugin.getLogger().warning("AFK reward deposit outcome unknown for account "
                            + account + "; not retried early.");
                } else {
                    if (player != null && activeAccounts.contains(account)) {
                        rewardTimer.retry(account, config.getInt("rewards.failure-retry-seconds", 10));
                        player.sendActionBar(component(config.getString("rewards.actionbar-failed",
                                "&cReward failed; retrying soon.")));
                    }
                    plugin.getLogger().warning("Could not deposit AFK reward to account " + account + ".");
                }
            });
        });
    }

    private String formatAmount(double amount) {
        return amount == Math.rint(amount) ? String.valueOf((long) amount) : String.valueOf(amount);
    }

    private AreaSelection worldEditSelection(Player player) {
        try {
            return WorldEditSelection.read(player);
        } catch (RuntimeException | LinkageError exception) {
            return null;
        }
    }

    /** Load WorldEdit classes only when an administrator actually creates an area. */
    private static final class WorldEditSelection {
        private static AreaSelection read(Player player) {
        try {
            com.sk89q.worldedit.entity.Player actor = BukkitAdapter.adapt(player);
            LocalSession session = WorldEdit.getInstance().getSessionManager().get(actor);
            Region region = session.getSelection(actor.getWorld());
            BlockVector3 min = region.getMinimumPoint();
            BlockVector3 max = region.getMaximumPoint();
            org.bukkit.World world = BukkitAdapter.adapt(region.getWorld());
            String worldName = world == null ? player.getWorld().getName() : world.getName();
            return new AreaSelection(worldName, min.x(), min.y(), min.z(), max.x(), max.y(), max.z());
        } catch (IncompleteRegionException exception) {
            return null;
        }
        }
    }

    private boolean saveAreaConfig(
            CommandSender sender,
            OwnerConfigLoader.ConfigMutation mutation
    ) {
        try {
            LoadedConfig updated = configLoader.updateTopLevelSectionsValidated(
                    List.of("areas"),
                    mutation,
                    this::decodeConfig);
            publishConfig(updated);
            return true;
        } catch (IOException exception) {
            plugin.getLogger().warning("Could not save AFK areas: " + exception.getMessage());
            message(sender, "area-save-failed", Map.of());
            return false;
        }
    }

    private String normalizeAreaId(String input) {
        return input == null ? "" : input.trim().toLowerCase(Locale.ROOT);
    }

    private boolean validAreaId(String id) {
        return id.matches("[a-z0-9_-]{1,32}");
    }

    private void message(CommandSender sender, String key, Map<String, String> replacements) {
        sender.sendMessage(renderedMessage(key, replacements));
    }

    private Component renderedMessage(String key, Map<String, String> replacements) {
        String raw = config.getString("messages.prefix", "") + config.getString("messages." + key, key);
        return component(replace(raw, replacements));
    }

    String replace(String input, Map<String, String> replacements) {
        String output = input == null ? "" : input;
        for (Map.Entry<String, String> entry : replacements.entrySet()) {
            output = output.replace("%" + entry.getKey() + "%", entry.getValue());
        }
        return output;
    }

    private Component component(String input) {
        return LEGACY.deserialize(input == null ? "" : input).decoration(TextDecoration.ITALIC, false);
    }

    private List<String> startsWith(String input, List<String> values) {
        String prefix = input == null ? "" : input.toLowerCase(Locale.ROOT);
        return values.stream().filter(value -> value.startsWith(prefix)).toList();
    }

    private LoadedConfig decodeConfig(YamlConfiguration candidate) throws IOException {
        com.shotzok.core.StaffSecurityConfigValidation.afkRewards(candidate);
        return new LoadedConfig(candidate, AfkAreaConfig.load(candidate));
    }

    private void publishConfig(LoadedConfig loaded) {
        config = loaded.yaml();
        areas = loaded.areas();
    }

    private record AreaSelection(String world, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) { }
    private record LoadedConfig(YamlConfiguration yaml, List<AfkArea> areas) { }
}
