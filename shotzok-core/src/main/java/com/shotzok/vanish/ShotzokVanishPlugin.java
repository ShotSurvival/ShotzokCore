package com.shotzok.vanish;

import com.destroystokyo.paper.event.server.AsyncTabCompleteEvent;
import com.shotzok.core.AtomicConfigWriter;
import com.shotzok.core.OwnerConfigLoader;
import com.shotzok.core.OwnerConfigProfile;
import com.shotzok.core.PlayerAttackers;
import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.StaffSecurityConfigValidation;
import com.shotzok.core.text.ConfigText;
import io.papermc.paper.block.TileStateInventoryHolder;
import io.papermc.paper.event.player.PlayerFlowerPotManipulateEvent;
import io.papermc.paper.event.player.PlayerInsertLecternBookEvent;
import io.papermc.paper.event.player.PlayerItemFrameChangeEvent;
import io.papermc.paper.event.player.PlayerTrackEntityEvent;
import java.io.File;
import java.io.IOException;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.block.BlockState;
import org.bukkit.block.Container;
import org.bukkit.block.DoubleChest;
import org.bukkit.block.Lectern;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.damage.DamageSource;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.TNTPrimeEvent;
import org.bukkit.event.entity.AreaEffectCloudApplyEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.entity.PotionSplashEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.hanging.HangingPlaceEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerAdvancementDoneEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTakeLecternBookEvent;
import org.bukkit.event.server.TabCompleteEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.metadata.FixedMetadataValue;

public final class ShotzokVanishPlugin implements Listener {
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();
    static final String USE_PERMISSION = "shotzokcore.vanish.use";
    /** The de-facto standard key TAB, PlaceholderAPI expansions and other plugins read. */
    static final String VANISHED_METADATA = "vanished";
    /**
     * Code defaults for blocked-action feedback. {@code break-blocked}, {@code place-blocked}
     * and {@code items-blocked} are not in the shipped vanish.yml; without a default the raw
     * key itself was shown. The rest equal the shipped text.
     */
    static final Map<String, String> FEEDBACK_DEFAULTS = Map.of(
            "combat-blocked", "&cYou cannot attack while vanished.",
            "break-blocked", "&cYou cannot break blocks while vanished.",
            "place-blocked", "&cYou cannot place blocks while vanished.",
            "items-blocked", "&cYou cannot move items while vanished.",
            "drop-blocked", "&cYou cannot drop items while vanished.",
            "pickup-blocked", "&cYou cannot pick up items while vanished.",
            "container-read-only", "&eContainers are read-only while vanished.");

    private final ShotzokCorePlugin plugin;
    private final File dataFile;
    private final OwnerConfigLoader configLoader;
    private final Set<UUID> vanished = ConcurrentHashMap.newKeySet();
    private final Set<UUID> reconnectDisabled = ConcurrentHashMap.newKeySet();
    private final Set<String> hiddenNames = ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<UUID, Long> feedbackCooldowns = new ConcurrentHashMap<>();
    private final VanishAbilityState abilities = new VanishAbilityState();
    private YamlConfiguration config;
    private VanishHeads heads;
    private org.bukkit.scheduler.BukkitTask headTask;
    /**
     * Whether {@code data/vanish.yml} was read successfully. Until it is, the in-memory sets
     * are not the saved state, so nothing may be written over the file. Paper calls
     * {@code onDisable} even when core startup failed before this module loaded, and an
     * unguarded save would then replace every persisted vanish, reconnect choice and ability
     * toggle with an empty file.
     */
    private volatile boolean dataLoaded;

    public ShotzokVanishPlugin(ShotzokCorePlugin plugin) {
        this.plugin = plugin;
        this.dataFile = new File(new File(plugin.getDataFolder(), "data"), "vanish.yml");
        this.configLoader = new OwnerConfigLoader(
                plugin,
                OwnerConfigProfile.VANISH);
    }

    public void onEnable() {
        initializeConfig();
        loadData();
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (isVanished(player) && !revokeIfUnauthorized(player)) {
                applyVanishedState(player);
            } else {
                hideVanishedPlayersFrom(player);
            }
        }
        heads = new VanishHeads(plugin, this::isVanished,
                () -> config.getBoolean("staff-heads.enabled", true));
        headTask = Bukkit.getScheduler().runTaskTimer(plugin, this::refreshHeads, 1L, 1L);
        refreshHeads();
    }

    public void onDisable() {
        if (headTask != null) headTask.cancel();
        if (heads != null) { heads.close(); heads = null; }
        if (dataLoaded) {
            saveData();
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (isVanished(player)) {
                restoreRuntimeState(player);
            }
        }
        hiddenNames.clear();
        feedbackCooldowns.clear();
    }

    public boolean onCommand(CommandSender sender, String[] args) {
        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            if (!sender.hasPermission("shotzokcore.vanish.reload")) {
                message(sender, "no-permission");
                return true;
            }
            if (!reloadConfigSafely()) {
                return true;
            }
            message(sender, "reloaded");
            return true;
        }
        if (!sender.hasPermission(USE_PERMISSION)) {
            if (sender instanceof Player player) {
                revokeIfUnauthorized(player);
            }
            message(sender, "no-permission");
            return true;
        }
        if (!(sender instanceof Player player)) {
            message(sender, "player-only");
            return true;
        }
        refreshPickup(player);
        if (args.length == 0) {
            openMenu(player);
            return true;
        }
        var ability = VanishAbility.byId(args[0]);
        if (ability.isPresent()) {
            return abilityCommand(player, ability.get(), args);
        }
        String mode = args[0].toLowerCase(Locale.ROOT);
        if (!Set.of("toggle", "on", "off").contains(mode) || args.length > 1) {
            feedback(player, "usage");
            return true;
        }
        boolean targetState = mode.equals("on") || (mode.equals("toggle") && !isVanished(player));
        if (targetState == isVanished(player)) {
            feedback(player, targetState ? "already-enabled" : "already-disabled");
            return true;
        }
        setVanished(player, targetState, true);
        return true;
    }

    public List<String> onTabComplete(CommandSender sender, String[] args) {
        if (args.length != 1) {
            return List.of();
        }
        String prefix = args[0].toLowerCase(Locale.ROOT);
        List<String> options = new java.util.ArrayList<>(List.of("on", "off", "toggle"));
        for (VanishAbility ability : VanishAbility.values()) {
            if (sender.hasPermission(ability.permission())) {
                options.add(ability.id());
            }
        }
        if (sender.hasPermission("shotzokcore.vanish.reload")) {
            options.add("reload");
        }
        return options.stream().filter(option -> option.startsWith(prefix)).toList();
    }

    /** {@code /vanish <combat|build|items> [on|off|toggle]}. */
    private boolean abilityCommand(Player player, VanishAbility ability, String[] args) {
        if (!player.hasPermission(ability.permission())) {
            feedback(player, "no-permission");
            return true;
        }
        String mode = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "toggle";
        if (args.length > 2 || !Set.of("toggle", "on", "off").contains(mode)) {
            feedback(player, "usage");
            return true;
        }
        boolean current = abilities.enabled(player.getUniqueId(), ability);
        setAbility(player, ability, mode.equals("toggle") ? !current : mode.equals("on"));
        return true;
    }

    /** True while the player's own toggle is on and they still hold that ability's permission. */
    private boolean abilityAllowed(Player player, VanishAbility ability) {
        return player != null
                && abilities.allowed(player.getUniqueId(), ability, player.hasPermission(ability.permission()));
    }

    private void setAbility(Player player, VanishAbility ability, boolean on) {
        abilities.set(player.getUniqueId(), ability, on);
        if (ability == VanishAbility.ITEMS && isVanished(player)) {
            player.setCanPickupItems(abilityAllowed(player, VanishAbility.ITEMS));
        }
        String label = abilityLabel(ability);
        feedback(player, on ? "ability-enabled" : "ability-disabled",
                on ? "&a%ability% is now allowed while vanished." : "&c%ability% is blocked while vanished again.",
                Map.of("ability", label));
        play(player, "sounds.menu-toggle");
        saveData();
    }

    private String abilityLabel(VanishAbility ability) {
        String fallback = switch (ability) {
            case COMBAT -> "Hitting entities";
            case BUILD -> "Building";
            case ITEMS -> "Item pickup and drop";
        };
        return config.getString("menu.ability-labels." + ability.id(), fallback);
    }

    public Collection<String> filterSuggestions(Collection<String> suggestions) {
        return VanishSuggestionFilter.filter(suggestions, Set.copyOf(hiddenNames));
    }

    public boolean isVanished(Player player) {
        return player != null && vanished.contains(player.getUniqueId());
    }

    public boolean blocksMobSpawning(Player player) {
        return config != null
                && config.getBoolean("mob-spawning.disable-while-vanished", true)
                && isVanished(player);
    }

    public void reset(UUID uuid) {
        vanished.remove(uuid);
        reconnectDisabled.remove(uuid);
        abilities.clear(uuid);
        Player online = Bukkit.getPlayer(uuid);
        if (online != null) {
            hiddenNames.remove(online.getName().toLowerCase(Locale.ROOT));
            restoreRuntimeState(online);
        }
        saveData();
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void suppressJoinBeforeSettings(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if (!isVanished(player) || revokeIfUnauthorized(player)) {
            return;
        }
        event.joinMessage(null);
        player.setMetadata(VANISHED_METADATA, new FixedMetadataValue(plugin, true));
    }

    /**
     * Persisted vanish must not outlive the permission that granted it. A
     * demoted staff member would otherwise rejoin invisible with no way to turn
     * it off, because {@code /vanish} itself requires the permission.
     *
     * @return whether vanish was revoked
     */
    private boolean revokeIfUnauthorized(Player player) {
        if (!VanishPersistencePolicy.mustRevoke(isVanished(player), player.hasPermission(USE_PERMISSION))) {
            return false;
        }
        vanished.remove(player.getUniqueId());
        hiddenNames.remove(player.getName().toLowerCase(Locale.ROOT));
        restoreRuntimeState(player);
        saveData();
        plugin.getLogger().warning("[Vanish] Removed persisted vanish from " + player.getName()
                + " (" + player.getUniqueId() + ") because they no longer have " + USE_PERMISSION + ".");
        return true;
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void suppressQuitBeforeSettings(PlayerQuitEvent event) {
        if (isVanished(event.getPlayer())) {
            event.quitMessage(null);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if (heads != null) heads.removePlayer(player.getUniqueId());
        if (isVanished(player)) {
            event.joinMessage(null);
            applyVanishedState(player);
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (player.isOnline() && isVanished(player)) {
                    applyVanishedState(player);
                    feedback(player, "restored");
                }
            });
            return;
        }
        /*
         * Vanish can end while its owner is offline (quit with reconnect disabled, or a
         * player-data reset). Nobody called showPlayer for the viewers who stayed online, so
         * the rejoining player could still be hidden from them. Showing is idempotent and
         * only lifts this plugin's own hide.
         */
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            if (!viewer.getUniqueId().equals(player.getUniqueId())) {
                viewer.showPlayer(plugin, player);
            }
        }
        hideVanishedPlayersFrom(player);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        if (heads != null) heads.removePlayer(player.getUniqueId());
        if (isVanished(player)) {
            event.quitMessage(null);
            hiddenNames.remove(player.getName().toLowerCase(Locale.ROOT));
            if (!reconnectEnabled(player)) {
                vanished.remove(player.getUniqueId());
                saveData();
            }
        }
        // Bukkit keeps player metadata across reconnects; join re-applies it.
        player.removeMetadata(VANISHED_METADATA, plugin);
        feedbackCooldowns.remove(player.getUniqueId());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onMobTarget(EntityTargetLivingEntityEvent event) {
        if (event.getTarget() instanceof Player target && isVanished(target)) {
            event.setCancelled(true);
        }
    }

    /** Pressure plates, tripwire, farmland and turtle eggs would reveal an invisible player. */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPhysicalInteract(PlayerInteractEvent event) {
        if (event.getAction() == Action.PHYSICAL && isVanished(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    /**
     * Runs before Settings' HIGHEST handler, which rebroadcasts only a non-null
     * message to players who enabled it. Clearing it here suppresses the
     * broadcast entirely rather than relying on Settings to know about vanish.
     *
     * <p>A death caused by a vanished player (Combat ability on) is suppressed as well:
     * "Victim was slain by StaffName" would otherwise reveal the hidden staff member.
     * Suppressing is the simple safe choice; rewriting the killer's name would still
     * reveal that someone invisible did it.</p>
     */
    @EventHandler(priority = EventPriority.HIGH)
    public void suppressDeathMessage(PlayerDeathEvent event) {
        if (isVanished(event.getPlayer()) || killedByVanished(event)) {
            event.deathMessage(null);
        }
    }

    /** Vanilla's credited killer, or the player behind the fatal damage by the shared attacker rule. */
    private boolean killedByVanished(PlayerDeathEvent event) {
        if (isVanished(event.getPlayer().getKiller())) {
            return true;
        }
        DamageSource source = event.getDamageSource();
        return source != null
                && (isVanished(PlayerAttackers.player(source.getDirectEntity()))
                || isVanished(PlayerAttackers.player(source.getCausingEntity())));
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void suppressAdvancementMessage(PlayerAdvancementDoneEvent event) {
        if (isVanished(event.getPlayer())) {
            event.message(null);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onTrack(PlayerTrackEntityEvent event) {
        if (event.getEntity() instanceof Player target && isVanished(target)
                || heads != null && heads.blocksTracking(event.getPlayer(), event.getEntity())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        if (isVanished(event.getPlayer()) && !abilityAllowed(event.getPlayer(), VanishAbility.ITEMS)) {
            event.setCancelled(true);
            blockedFeedback(event.getPlayer(), "drop-blocked");
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        if (isVanished(event.getPlayer()) && !abilityAllowed(event.getPlayer(), VanishAbility.BUILD)) {
            event.setCancelled(true);
            blockedFeedback(event.getPlayer(), "break-blocked");
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        if (isVanished(event.getPlayer()) && !abilityAllowed(event.getPlayer(), VanishAbility.BUILD)) {
            event.setCancelled(true);
            blockedFeedback(event.getPlayer(), "place-blocked");
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent event) {
        blockIf(event, event.getPlayer(), VanishAbility.BUILD, "place-blocked");
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent event) {
        blockIf(event, event.getPlayer(), VanishAbility.BUILD, "break-blocked");
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onHangingPlace(HangingPlaceEvent event) {
        blockIf(event, event.getPlayer(), VanishAbility.BUILD, "place-blocked");
    }

    /** Paintings and item frames; an arrow's remover resolves to its shooter. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onHangingBreak(HangingBreakByEntityEvent event) {
        blockIf(event, PlayerAttackers.player(event.getRemover()), VanishAbility.BUILD, "break-blocked");
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onIgnite(BlockIgniteEvent event) {
        blockIf(event, event.getPlayer(), VanishAbility.BUILD, "place-blocked");
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onTntPrime(TNTPrimeEvent event) {
        blockIf(event, PlayerAttackers.player(event.getPrimingEntity()), VanishAbility.BUILD, "place-blocked");
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onArmorStandManipulate(PlayerArmorStandManipulateEvent event) {
        blockIf(event, event.getPlayer(), VanishAbility.ITEMS, "items-blocked");
    }

    /** Placing, rotating or removing an item frame's item. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onItemFrameChange(PlayerItemFrameChangeEvent event) {
        blockIf(event, event.getPlayer(), VanishAbility.ITEMS, "items-blocked");
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onLecternTake(PlayerTakeLecternBookEvent event) {
        blockIf(event, event.getPlayer(), VanishAbility.ITEMS, "items-blocked");
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onLecternInsert(PlayerInsertLecternBookEvent event) {
        blockIf(event, event.getPlayer(), VanishAbility.ITEMS, "items-blocked");
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onFlowerPot(PlayerFlowerPotManipulateEvent event) {
        blockIf(event, event.getPlayer(), VanishAbility.ITEMS, "items-blocked");
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        Player attacker = PlayerAttackers.player(event.getDamager());
        if (blocked(attacker, VanishAbility.COMBAT)) {
            event.setCancelled(true);
            blockedFeedback(attacker, "combat-blocked");
            return;
        }
        // Punching an item out of a frame is an item action, not only a hit.
        if (event.getEntity() instanceof ItemFrame frame
                && !frame.getItem().getType().isAir()
                && blocked(attacker, VanishAbility.ITEMS)) {
            event.setCancelled(true);
            blockedFeedback(attacker, "items-blocked");
        }
    }

    /**
     * A splash potion thrown without Combat affects nobody but the thrower. Effects such as
     * slowness, blindness or levitation never reach the damage event, so they are stripped
     * here rather than relying on {@link #onDamage}.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPotionSplash(PotionSplashEvent event) {
        Player thrower = PlayerAttackers.player(event.getPotion());
        if (!blocked(thrower, VanishAbility.COMBAT)) {
            return;
        }
        boolean strippedAny = false;
        for (LivingEntity entity : event.getAffectedEntities()) {
            if (!entity.getUniqueId().equals(thrower.getUniqueId())) {
                event.setIntensity(entity, 0D);
                strippedAny = true;
            }
        }
        if (strippedAny) {
            blockedFeedback(thrower, "combat-blocked");
        }
    }

    /** Lingering clouds re-apply every few ticks, so this strips silently. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCloudApply(AreaEffectCloudApplyEvent event) {
        Player source = PlayerAttackers.player(event.getEntity());
        if (blocked(source, VanishAbility.COMBAT)) {
            event.getAffectedEntities().removeIf(entity -> !entity.getUniqueId().equals(source.getUniqueId()));
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        if (event.getEntity() instanceof Player player && isVanished(player)) {
            // Re-derive the pickup flag here too, so a revoked Items permission stops
            // pickups at the source instead of only cancelling each attempt.
            refreshPickup(player);
            if (!abilityAllowed(player, VanishAbility.ITEMS)) {
                event.setCancelled(true);
                blockedFeedback(player, "pickup-blocked");
            }
        }
    }

    /** True while {@code player} is vanished and may not use {@code ability}. */
    boolean blocked(Player player, VanishAbility ability) {
        return isVanished(player) && !abilityAllowed(player, ability);
    }

    private void blockIf(Cancellable event, Player player, VanishAbility ability, String feedbackKey) {
        if (blocked(player, ability)) {
            event.setCancelled(true);
            blockedFeedback(player, feedbackKey);
        }
    }

    /** Pickup is only possible while the Items ability is currently allowed. */
    private void refreshPickup(Player player) {
        if (isVanished(player)) {
            player.setCanPickupItems(abilityAllowed(player, VanishAbility.ITEMS));
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onContainerInteract(PlayerInteractEvent event) {
        Player player = event.getPlayer();
        if (!isVanished(player)
                || !event.getAction().isRightClick()
                || event.getClickedBlock() == null) {
            return;
        }
        // Both hands are cancelled; only the main hand opens the snapshot, once.
        boolean mainHand = event.getHand() == EquipmentSlot.HAND;
        BlockState state = event.getClickedBlock().getState();
        if (state instanceof Container container) {
            event.setCancelled(true);
            if (mainHand) {
                Bukkit.getScheduler().runTask(plugin, () -> openContainerSnapshot(player, container));
            }
            return;
        }
        if (event.getClickedBlock().getType() == Material.ENDER_CHEST) {
            event.setCancelled(true);
            if (mainHand) {
                Bukkit.getScheduler().runTask(plugin, () -> openDetachedCopy(player, player.getEnderChest()));
            }
            return;
        }
        /*
         * Chiseled bookshelves, decorated pots, jukeboxes and shelves take or give items on a
         * plain right-click, with no inventory view to make read-only. Lecterns stay readable;
         * taking or inserting their book is blocked by the lectern events instead.
         */
        if (state instanceof TileStateInventoryHolder
                && !(state instanceof Lectern)
                && blocked(player, VanishAbility.ITEMS)) {
            event.setCancelled(true);
            blockedFeedback(player, "items-blocked");
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onContainerClick(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player player
                && isVanished(player)
                && isContainerView(event.getView().getTopInventory())) {
            event.setCancelled(true);
            blockedFeedback(player, "container-read-only");
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onMenuClick(InventoryClickEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (!(top.getHolder() instanceof VanishMenuHolder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!player.hasPermission(USE_PERMISSION)) {
            player.closeInventory();
            revokeIfUnauthorized(player);
            feedback(player, "no-permission");
            return;
        }
        int slot = event.getRawSlot();
        if (slot < 0 || slot >= top.getSize()) {
            return;
        }
        if (slot == config.getInt("menu.vanish-toggle.slot", 11)) {
            setVanished(player, !isVanished(player), true);
            renderMenu(top, player);
        } else if (slot == config.getInt("menu.reconnect-toggle.slot", 15)) {
            setReconnectEnabled(player, !reconnectEnabled(player));
            renderMenu(top, player);
        } else {
            for (VanishAbility ability : VanishAbility.values()) {
                if (slot == abilitySlot(ability) && player.hasPermission(ability.permission())) {
                    setAbility(player, ability, !abilities.enabled(player.getUniqueId(), ability));
                    renderMenu(top, player);
                    return;
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onContainerDrag(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player player
                && isVanished(player)
                && isContainerView(event.getView().getTopInventory())) {
            event.setCancelled(true);
            blockedFeedback(player, "container-read-only");
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onMenuDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof VanishMenuHolder) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onAsyncTabComplete(AsyncTabCompleteEvent event) {
        if (hiddenNames.isEmpty()) {
            return;
        }
        Set<String> names = Set.copyOf(hiddenNames);
        event.completions(event.completions().stream()
                .filter(completion -> VanishSuggestionFilter.visible(completion.suggestion(), names))
                .toList());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onTabComplete(TabCompleteEvent event) {
        event.setCompletions(VanishSuggestionFilter.filter(event.getCompletions(), Set.copyOf(hiddenNames)));
    }

    private void setVanished(Player player, boolean enabled, boolean persist) {
        if (enabled) {
            vanished.add(player.getUniqueId());
            applyVanishedState(player);
            feedback(player, "enabled");
            play(player, "sounds.enabled");
        } else {
            vanished.remove(player.getUniqueId());
            hiddenNames.remove(player.getName().toLowerCase(Locale.ROOT));
            restoreRuntimeState(player);
            feedback(player, "disabled");
            play(player, "sounds.disabled");
        }
        if (persist) {
            saveData();
        }
        refreshHeads();
    }

    private void setReconnectEnabled(Player player, boolean enabled) {
        if (enabled) {
            reconnectDisabled.remove(player.getUniqueId());
            feedback(player, "reconnect-enabled");
        } else {
            reconnectDisabled.add(player.getUniqueId());
            feedback(player, "reconnect-disabled");
        }
        saveData();
        play(player, "sounds.menu-toggle");
    }

    private boolean reconnectEnabled(Player player) {
        return !reconnectDisabled.contains(player.getUniqueId());
    }

    private void applyVanishedState(Player target) {
        hiddenNames.add(target.getName().toLowerCase(Locale.ROOT));
        target.setMetadata(VANISHED_METADATA, new FixedMetadataValue(plugin, true));
        target.setCanPickupItems(abilityAllowed(target, VanishAbility.ITEMS));
        target.setCollidable(false);
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            if (!viewer.getUniqueId().equals(target.getUniqueId())) {
                viewer.hidePlayer(plugin, target);
            }
        }
        hideVanishedPlayersFrom(target);
    }

    private void restoreRuntimeState(Player target) {
        if (heads != null) heads.removePlayer(target.getUniqueId());
        target.removeMetadata(VANISHED_METADATA, plugin);
        target.setCanPickupItems(true);
        target.setCollidable(true);
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            if (!viewer.getUniqueId().equals(target.getUniqueId())) {
                viewer.showPlayer(plugin, target);
            }
        }
    }

    private void hideVanishedPlayersFrom(Player viewer) {
        for (Player target : Bukkit.getOnlinePlayers()) {
            if (!viewer.getUniqueId().equals(target.getUniqueId()) && isVanished(target)) {
                viewer.hidePlayer(plugin, target);
            }
        }
    }

    private void refreshHeads() {
        if (heads == null) return;
        try {
            if (vanished.isEmpty()) heads.close();
            else heads.refresh(Bukkit.getOnlinePlayers());
        } catch (RuntimeException failure) {
            // A visual failure must never reveal the real player or leave stale staff grants.
            heads.close();
            heads = null;
            if (headTask != null) headTask.cancel();
            plugin.getLogger().log(java.util.logging.Level.SEVERE,
                    "[Vanish] Staff head displays stopped; real players remain hidden.", failure);
        }
    }

    private void openMenu(Player player) {
        int size = menuSize();
        VanishMenuHolder holder = new VanishMenuHolder();
        Inventory inventory = Bukkit.createInventory(holder, size,
                component(config.getString("menu.title", "&8Vanish")));
        holder.attach(inventory);
        renderMenu(inventory, player);
        player.openInventory(inventory);
        play(player, "sounds.menu-open");
    }

    private void renderMenu(Inventory inventory, Player player) {
        inventory.clear();
        boolean vanishedNow = isVanished(player);
        boolean reconnects = reconnectEnabled(player);
        String vanishStatus = status(vanishedNow);
        String reconnectStatus = status(reconnects);
        if (config.getBoolean("menu.filler.enabled", true)) {
            ItemStack filler = menuItem("menu.filler", Map.of(), Material.GRAY_STAINED_GLASS_PANE);
            for (int slot = 0; slot < inventory.getSize(); slot++) {
                inventory.setItem(slot, filler.clone());
            }
        }
        setToggle(inventory, "menu.vanish-toggle", vanishedNow, vanishStatus, 11);
        setToggle(inventory, "menu.reconnect-toggle", reconnects, reconnectStatus, 15);
        for (VanishAbility ability : VanishAbility.values()) {
            // Staff without the ability's permission never see its toggle.
            if (player.hasPermission(ability.permission())) {
                setAbilityToggle(inventory, player, ability);
            }
        }
    }

    private int abilitySlot(VanishAbility ability) {
        return config.getInt(ability.menuPath() + ".slot", ability.defaultSlot());
    }

    private void setAbilityToggle(Inventory inventory, Player player, VanishAbility ability) {
        boolean on = abilities.enabled(player.getUniqueId(), ability);
        String path = ability.menuPath();
        Material icon = material(config.getString(on ? path + ".enabled-material" : path + ".disabled-material",
                on ? ability.defaultMaterial() : "GRAY_DYE"), on ? Material.LIME_DYE : Material.GRAY_DYE);
        int slot = abilitySlot(ability);
        if (slot < 0 || slot >= inventory.getSize()) {
            return;
        }
        Map<String, String> replacements = Map.of("status", status(on), "ability", abilityLabel(ability));
        ItemStack item = menuItem(path, replacements, icon);
        item.setType(icon);
        if (!config.contains(path + ".lore")) {
            ItemMeta meta = item.getItemMeta();
            meta.lore(List.of(
                    component("&7While vanished, allows " + ability.defaultDescription() + "."),
                    component("&eClick to toggle")));
            item.setItemMeta(meta);
        }
        inventory.setItem(slot, item);
    }

    private void setToggle(Inventory inventory, String path, boolean enabled, String status, int defaultSlot) {
        String toggleMaterial = config.getString(
                enabled ? path + ".enabled-material" : path + ".disabled-material",
                enabled ? "LIME_DYE" : "RED_DYE");
        setMenuItem(inventory, config.getInt(path + ".slot", defaultSlot), path, Map.of("status", status),
                material(toggleMaterial, enabled ? Material.LIME_DYE : Material.RED_DYE));
    }

    private String status(boolean enabled) {
        return config.getString(enabled ? "menu.status.enabled" : "menu.status.disabled",
                enabled ? "&aON" : "&cOFF");
    }

    private void setMenuItem(
            Inventory inventory,
            int slot,
            String path,
            Map<String, String> replacements,
            Material fallback) {
        if (slot >= 0 && slot < inventory.getSize()) {
            inventory.setItem(slot, menuItem(path, replacements, fallback));
        }
    }

    private ItemStack menuItem(String path, Map<String, String> replacements, Material fallback) {
        Material itemMaterial = material(config.getString(path + ".material", fallback.name()), fallback);
        ItemStack item = new ItemStack(itemMaterial);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(component(replace(config.getString(path + ".name", defaultMenuName(path)), replacements)));
        List<Component> lore = config.getStringList(path + ".lore").stream()
                .map(line -> component(replace(line, replacements)))
                .toList();
        meta.lore(lore);
        item.setItemMeta(meta);
        return item;
    }

    private String defaultMenuName(String path) {
        for (VanishAbility ability : VanishAbility.values()) {
            if (ability.menuPath().equals(path)) {
                return ability.defaultName();
            }
        }
        return switch (path) {
            case "menu.vanish-toggle" -> "&fVanish: %status%";
            case "menu.reconnect-toggle" -> "&fReconnect: %status%";
            default -> " ";
        };
    }

    private int menuSize() {
        int requested = config.getInt("menu.size", 27);
        return requested >= 9 && requested <= 54 && requested % 9 == 0 ? requested : 27;
    }

    private Material material(String value, Material fallback) {
        Material parsed = value == null ? null : Material.matchMaterial(value);
        return parsed == null ? fallback : parsed;
    }

    private String replace(String value, Map<String, String> replacements) {
        String result = value == null ? "" : value;
        for (Map.Entry<String, String> entry : replacements.entrySet()) {
            result = result.replace("%" + entry.getKey() + "%", entry.getValue());
        }
        return result;
    }

    private void openContainerSnapshot(Player player, Container container) {
        if (!player.isOnline() || !isVanished(player)) {
            return;
        }
        openDetachedCopy(player, container.getInventory());
    }

    private void openDetachedCopy(Player player, Inventory source) {
        int size = Math.max(9, Math.min(54, ((source.getSize() + 8) / 9) * 9));
        VanishContainerHolder holder = new VanishContainerHolder();
        Inventory snapshot = Bukkit.createInventory(holder, size, component(config.getString(
                "container-view.title", "&8Container")));
        holder.attach(snapshot);
        ItemStack[] contents = new ItemStack[size];
        ItemStack[] sourceContents = source.getContents();
        for (int slot = 0; slot < sourceContents.length && slot < contents.length; slot++) {
            contents[slot] = sourceContents[slot] == null ? null : sourceContents[slot].clone();
        }
        snapshot.setContents(contents);
        player.openInventory(snapshot);
    }

    private boolean isContainerView(Inventory top) {
        InventoryHolder holder = top.getHolder();
        return holder instanceof Container
                || holder instanceof DoubleChest
                || holder instanceof VanishContainerHolder
                || top.getType() == org.bukkit.event.inventory.InventoryType.ENDER_CHEST;
    }

    private void blockedFeedback(Player player, String key) {
        long now = System.currentTimeMillis();
        long delay = Math.max(0L, config.getLong("feedback.cooldown-millis", 750L));
        Long previous = feedbackCooldowns.put(player.getUniqueId(), now);
        if (previous != null && now - previous < delay) {
            return;
        }
        feedback(player, key);
        play(player, "sounds.blocked");
    }

    private void feedback(Player player, String key) {
        String raw = config.getString("messages." + key, FEEDBACK_DEFAULTS.getOrDefault(key, key));
        if (raw == null || raw.isBlank()) {
            return;
        }
        if (config.getBoolean("feedback.use-actionbar", true)) {
            player.sendActionBar(component(raw));
        } else {
            player.sendMessage(component(config.getString("messages.prefix", "") + raw));
        }
    }

    /** Feedback for keys that may be absent from an owner's vanish.yml; {@code fallback} is the code default. */
    private void feedback(Player player, String key, String fallback, Map<String, String> replacements) {
        String raw = replace(config.getString("messages." + key, fallback), replacements);
        if (raw.isBlank()) {
            return;
        }
        if (config.getBoolean("feedback.use-actionbar", true)) {
            player.sendActionBar(component(raw));
        } else {
            player.sendMessage(component(config.getString("messages.prefix", "") + raw));
        }
    }

    private void message(CommandSender sender, String key) {
        String raw = config.getString("messages." + key, key);
        if (raw != null && !raw.isBlank()) {
            sender.sendMessage(component(config.getString("messages.prefix", "") + raw));
        }
    }

    private void play(Player player, String path) {
        if (!config.getBoolean(path + ".enabled", true)) {
            return;
        }
        try {
            Sound sound = com.shotzok.core.sound.ConfiguredSoundAdapter.byName(config.getString(path + ".sound", "UI_BUTTON_CLICK"));
            player.playSound(player.getLocation(), sound,
                    (float) config.getDouble(path + ".volume", 0.8D),
                    (float) config.getDouble(path + ".pitch", 1D));
        } catch (IllegalArgumentException exception) {
            plugin.getLogger().warning("Invalid vanish sound at " + path + ".sound.");
        }
    }

    private void initializeConfig() {
        try {
            this.config = configLoader.loadInitialValidated(
                    StaffSecurityConfigValidation::vanish);
            logConfigMutation();
        } catch (IOException exception) {
            plugin.getLogger().severe(
                    "Could not initialize vanish.yml: "
                            + exception.getMessage());
            throw new IllegalStateException(
                    "Could not initialize vanish.yml.",
                    exception);
        }
    }

    private boolean reloadConfigSafely() {
        OwnerConfigLoader.ReloadResult<YamlConfiguration> result =
                configLoader.reloadValidated(
                        StaffSecurityConfigValidation::vanish);
        if (!result.accepted()) {
            return false;
        }
        this.config = result.value();
        logConfigMutation();
        refreshHeads();
        return true;
    }

    private void logConfigMutation() {
        if (configLoader.lastLoadMutated()) {
            plugin.getLogger().info(
                    "Updated vanish.yml with missing default options.");
        }
    }

    private void loadData() {
        dataLoaded = false;
        vanished.clear();
        reconnectDisabled.clear();
        YamlConfiguration data = new YamlConfiguration();
        if (dataFile.exists()) {
            try {
                data.load(dataFile);
            } catch (IOException | InvalidConfigurationException exception) {
                // Fail closed: keep the unreadable file for the owner instead of replacing it.
                plugin.getLogger().severe("Could not read data/vanish.yml (" + exception.getMessage()
                        + "). Vanish changes will not be saved until the file is repaired or removed"
                        + " and the server restarts, so the existing file is never overwritten.");
                return;
            }
        }
        for (String value : data.getStringList("vanished")) {
            try {
                vanished.add(UUID.fromString(value));
            } catch (IllegalArgumentException exception) {
                plugin.getLogger().warning("Ignoring invalid vanished player UUID: " + value);
            }
        }
        for (String value : data.getStringList("reconnect-disabled")) {
            try {
                reconnectDisabled.add(UUID.fromString(value));
            } catch (IllegalArgumentException exception) {
                plugin.getLogger().warning("Ignoring invalid vanish reconnect UUID: " + value);
            }
        }
        vanished.removeAll(reconnectDisabled);
        abilities.load(data, value -> plugin.getLogger().warning("Ignoring invalid vanish ability UUID: " + value));
        dataLoaded = true;
    }

    private void saveData() {
        if (!dataLoaded) {
            plugin.getLogger().warning("Not saving vanish state: data/vanish.yml was never loaded"
                    + " successfully, so saving would overwrite it.");
            return;
        }
        YamlConfiguration data = new YamlConfiguration();
        data.set("vanished", VanishPersistencePolicy.persistedVanished(vanished, reconnectDisabled));
        data.set("reconnect-disabled", reconnectDisabled.stream().map(UUID::toString).sorted().toList());
        abilities.save(data);
        try {
            File parent = dataFile.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                plugin.getLogger().warning("Could not create the vanish data folder.");
                return;
            }
            AtomicConfigWriter.writeUtf8(dataFile.toPath(), data.saveToString());
        } catch (IOException exception) {
            plugin.getLogger().severe("Could not save vanish state: " + exception.getMessage());
        }
    }

    private Component component(String input) {
        return LEGACY.deserialize(input == null ? "" : input);
    }
}
