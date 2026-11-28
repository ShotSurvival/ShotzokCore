package com.shotzok.bounty;

import com.shotzok.core.ui.PlayerHeads;
import com.shotzok.core.PlayerAttackers;
import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.preference.PlayerUiPreferenceStore;
import com.shotzok.core.ui.GuiSlot;
import com.shotzok.core.sound.ConfiguredSound;
import com.shotzok.core.text.ConfigText;
import com.shotzok.economy.auction.AuctionAdaptiveSearchInput;
import com.shotzok.economy.auction.AuctionButtonConfig;
import com.shotzok.economy.auction.AuctionMessage;
import com.shotzok.economy.auction.AuctionMessageDelivery;
import com.shotzok.economy.auction.AuctionSearchInputMode;
import com.shotzok.economy.money.CompactMoneyParser;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.MoneyServiceState;
import com.shotzok.economy.money.ShotzokMoneyModule;
import com.shotzok.economy.player.KnownPlayerRegistry;
import com.shotzok.economy.sell.SellValueFormatter;
import com.shotzok.settings.ClientSupport;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * The public Bounty feature: browser, adaptive Add flow, kill attribution and settlement.
 *
 * <p>SQLite stays authoritative for every cent. This module keeps only a bounded RAM read
 * model so rendering, searching and pagination never touch storage, and it revalidates
 * against storage before any Money moves. All Bukkit work runs on the main thread; all
 * storage work runs on the Money database thread and hops back before touching the server.</p>
 */
public final class ShotzokBountyModule implements Listener {
    private static final String CLEAR_MARKER = "%query-clear%";
    private static final String RELOAD_PERMISSION = "shotzokcore.bounty.reload";
    private static final int MAXIMUM_TRACKED_ATTACKERS = 2_000;
    private static final int MAXIMUM_UNRESOLVED_PLACEMENTS = 256;

    /** Shared with Auction; namespaced so the two sorts stay independent. */
    private static final String SORT_PREFERENCE = "bounty-sort";

    private final ShotzokCorePlugin plugin;
    private PlayerUiPreferenceStore preferences;
    private final ShotzokMoneyModule moneyModule;
    private final ClientSupport clients;
    private final KnownPlayerRegistry knownPlayers;
    private final BountyConfigLoader configLoader;
    private final NamespacedKey controlKey;
    private final Map<UUID, Session> sessions = new HashMap<>();
    private final Set<UUID> processing = new HashSet<>();
    private final Set<UUID> settling = new HashSet<>();
    /** Bounded record of placements whose durable outcome is unknown, keyed by contributor. */
    private final Map<UUID, UnresolvedPlacement> unresolved = new HashMap<>();

    private BountyConfig config;
    private BountyIndex index;
    private BountyCombatTracker combat;
    private AuctionAdaptiveSearchInput<BountyBrowseContext> searchInput;
    private BountyAdaptiveAddInput addInput;
    private boolean accepting;
    private boolean indexReady;
    private boolean rebuildingIndex;

    public ShotzokBountyModule(
            ShotzokCorePlugin plugin,
            ShotzokMoneyModule moneyModule,
            ClientSupport clients
    ) {
        this.plugin = plugin;
        this.moneyModule = moneyModule;
        this.clients = clients;
        this.configLoader = new BountyConfigLoader(plugin);
        this.knownPlayers = new KnownPlayerRegistry(plugin.getServer());
        this.controlKey = new NamespacedKey(plugin, "sell_ui_control");
    }

    // -------------------------------------------------------------------------------------
    // Lifecycle
    // -------------------------------------------------------------------------------------

    /** Renders a control unless its slot is GuiSlot.DISABLED. */
    private void setControl(
            Session session,
            int slot,
            java.util.function.Supplier<org.bukkit.inventory.ItemStack> item) {
        if (GuiSlot.enabled(slot)) {
            session.inventory.setItem(slot, item.get());
        }
    }

    /**
     * True only for an enabled control. Without the disabled check a clicked
     * slot could match a hidden button and fire it.
     */
    private static boolean matches(int clickedSlot, int controlSlot) {
        return GuiSlot.enabled(controlSlot) && clickedSlot == controlSlot;
    }

    private BountySort preferredSort(java.util.UUID playerId) {
        return preferences == null
                ? config.defaultSort()
                : preferences.get(SORT_PREFERENCE, playerId, BountySort.class)
                        .orElseGet(config::defaultSort);
    }

    public void onEnable() {
        requireMain();
        try {
            config = configLoader.load(
                    moneyModule.config().orElseThrow(() -> new IOException(
                            "Money configuration is unavailable; Bounties stay disabled.")));
        } catch (IOException | RuntimeException exception) {
            // Fail Bounties closed without taking Money, Auction, Sell or the rest of
            // ShotzokCore down with it.
            plugin.getLogger().log(Level.SEVERE,
                    "Bounties are unavailable because bounties.yml failed validation.", exception);
            config = null;
            return;
        }
        if (!config.enabled()) {
            return;
        }

        knownPlayers.load();
        index = BountyIndex.empty(config.limits().maximumIndexedBounties());
        combat = new BountyCombatTracker(
                config.policy(),
                MAXIMUM_TRACKED_ATTACKERS,
                () -> System.currentTimeMillis());
        searchInput = new AuctionAdaptiveSearchInput<>(
                plugin,
                clients,
                config.searchInput(),
                config.limits().maximumQueryLength(),
                BountyBrowseContext::query,
                result -> {
                    play(result.player(), config.sounds().search());
                    openBrowse(result.player(), result.context().withQuery(result.query()));
                },
                (player, context) -> {
                    play(player, config.sounds().cancel());
                    openBrowse(player, context);
                },
                this::openSearchAnvil);
        addInput = new BountyAdaptiveAddInput(
                plugin,
                clients,
                config.addInput(),
                this::onAddSubmitted,
                (player, back) -> {
                    message(player, BountyMessageKey.ADD_CANCELLED, Map.of());
                    play(player, config.sounds().cancel());
                    openBrowse(player, back);
                },
                this::openAddAnvil);

        accepting = true;
        indexReady = false;
        // Shared with Auction; the plugin owns and loads the one instance.
        preferences = plugin.uiPreferences();
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        rebuildIndex();
        plugin.getLogger().info("Bounties enabled against the authoritative Money escrow ledger.");
    }

    public void onDisable() {
        requireMain();
        if (preferences != null) {
            preferences.flush();
        }
        accepting = false;
        indexReady = false;
        rebuildingIndex = false;
        if (searchInput != null) {
            searchInput.close();
            searchInput = null;
        }
        if (addInput != null) {
            addInput.close();
            addInput = null;
        }
        sessions.clear();
        processing.clear();
        settling.clear();
        if (combat != null) {
            combat.clearAll();
        }
        HandlerList.unregisterAll(this);
    }

    /** Rebuilds the RAM read model from authoritative storage. */
    private void rebuildIndex() {
        requireMain();
        if (!accepting || rebuildingIndex) {
            return;
        }
        BountyPersistenceService bounties = persistence();
        if (bounties == null) {
            return;
        }
        rebuildingIndex = true;
        int limit = config.limits().maximumIndexedBounties();
        // Read one row beyond the bound so an overflow is detectable. Without it the index
        // would look complete while silently omitting bounties, and their deaths would never
        // be settled.
        int probe = Math.min(BountyLimits.HARD_INDEX_CEILING, limit + 1);
        bounties.activeBounties(probe).whenComplete((active, failure) -> onMain(() -> {
            rebuildingIndex = false;
            if (failure != null || active == null) {
                // Leave the index explicitly incomplete so settlement keeps consulting
                // storage instead of trusting a lookup miss.
                index = BountyIndex.empty(limit);
                indexReady = false;
                plugin.getLogger().log(Level.WARNING,
                        "The bounty index could not be rebuilt; settlement will consult "
                                + "storage directly until it recovers.", failure);
                return;
            }
            List<BountyIndexEntry> entries = new ArrayList<>(active.size());
            for (BountyAggregateSnapshot aggregate : active) {
                entries.add(new BountyIndexEntry(
                        aggregate.targetId(),
                        displayName(aggregate.targetId()),
                        aggregate.total(),
                        aggregate.updatedAtMillis()));
            }
            index = BountyIndex.rebuild(entries, limit);
            indexReady = true;
            if (!index.complete()) {
                plugin.getLogger().warning("More than " + limit
                        + " players carry an active bounty. The browser shows the largest;"
                        + " storage still holds every bounty and every death is settled"
                        + " against storage. Raise limits.maximum-indexed-bounties to index"
                        + " them all.");
            }
            plugin.getLogger().info("Bounty index READY with " + index.size()
                    + " active bounties.");
        }));
    }

    // -------------------------------------------------------------------------------------
    // Commands
    // -------------------------------------------------------------------------------------

    public boolean onCommand(CommandSender sender, String[] args) {
        requireMain();
        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            reloadConfig(sender);
            return true;
        }
        if (!(sender instanceof Player player)) {
            message(sender, BountyMessageKey.PLAYER_ONLY, Map.of());
            return true;
        }
        if (!ready()) {
            message(player, BountyMessageKey.UNAVAILABLE, Map.of());
            return true;
        }
        if (!player.hasPermission(config.usePermission())) {
            message(player, BountyMessageKey.NO_PERMISSION, Map.of());
            return true;
        }
        if (args.length == 0) {
            openBrowse(player, BountyBrowseContext.initial(
                    preferredSort(player.getUniqueId())));
            openSound(player);
            return true;
        }
        if (!args[0].equalsIgnoreCase("add")) {
            message(player, BountyMessageKey.USAGE, Map.of());
            return true;
        }
        if (!player.hasPermission(config.addPermission())) {
            message(player, BountyMessageKey.NO_PERMISSION, Map.of());
            return true;
        }
        BountyBrowseContext back = BountyBrowseContext.initial(
                preferredSort(player.getUniqueId()));
        if (args.length == 1) {
            openAdd(player, BountyAddDraft.empty(back));
            return true;
        }
        if (args.length != 3) {
            message(player, BountyMessageKey.USAGE, Map.of());
            return true;
        }
        // A direct command submission is already an explicit instruction, so it needs no
        // extra confirmation screen.
        submitPlacement(player, args[1], args[2], back, null);
        return true;
    }

    public List<String> onTabComplete(CommandSender sender, String[] args) {
        if (args.length == 1) {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            List<String> suggestions = new ArrayList<>();
            if (sender.hasPermission(RELOAD_PERMISSION) && "reload".startsWith(prefix)) {
                suggestions.add("reload");
            }
            if (sender instanceof Player player && ready()
                    && player.hasPermission(config.usePermission())
                    && "add".startsWith(prefix)) {
                suggestions.add("add");
            }
            return List.copyOf(suggestions);
        }
        if (!(sender instanceof Player player) || !ready()
                || !player.hasPermission(config.usePermission())) {
            return List.of();
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("add")
                && player.hasPermission(config.addPermission())) {
            return knownPlayers.knownSuggestions(args[1], 30);
        }
        return List.of();
    }

    private void reloadConfig(CommandSender sender) {
        if (!sender.hasPermission(RELOAD_PERMISSION)) {
            sender.sendMessage(ConfigText.parse("&cYou do not have permission."));
            return;
        }
        if (config == null || !accepting) {
            sender.sendMessage(ConfigText.parse(
                    "&cBounties are not active; fix bounties.yml and restart the server."));
            return;
        }
        if (!processing.isEmpty() || !settling.isEmpty() || !unresolved.isEmpty()
                || rebuildingIndex) {
            sender.sendMessage(ConfigText.parse(
                    "&eBounties are processing Money data. Try the reload again shortly."));
            return;
        }

        BountyConfig candidate;
        AuctionAdaptiveSearchInput<BountyBrowseContext> replacementSearch;
        BountyAdaptiveAddInput replacementAdd;
        try {
            candidate = configLoader.load(
                    moneyModule.config().orElseThrow(() -> new IOException(
                            "Money configuration is unavailable.")));
            if (candidate.enabled() != config.enabled()) {
                sender.sendMessage(ConfigText.parse(
                        "&eChanging Bounties enabled state requires a full restart."));
                return;
            }
            replacementSearch = new AuctionAdaptiveSearchInput<>(
                    plugin,
                    clients,
                    candidate.searchInput(),
                    candidate.limits().maximumQueryLength(),
                    BountyBrowseContext::query,
                    result -> {
                        play(result.player(), candidate.sounds().search());
                        openBrowse(result.player(), result.context().withQuery(result.query()));
                    },
                    (player, context) -> {
                        play(player, candidate.sounds().cancel());
                        openBrowse(player, context);
                    },
                    this::openSearchAnvil);
            replacementAdd = new BountyAdaptiveAddInput(
                    plugin,
                    clients,
                    candidate.addInput(),
                    this::onAddSubmitted,
                    (player, back) -> {
                        message(player, BountyMessageKey.ADD_CANCELLED, Map.of());
                        openBrowse(player, back);
                    },
                    this::openAddAnvil);
        } catch (IOException | RuntimeException exception) {
            plugin.getLogger().log(Level.SEVERE,
                    "Bounty reload rejected; the previous immutable config remains active.",
                    exception);
            sender.sendMessage(ConfigText.parse(
                    "&cBounty reload failed. The old config is still active; check console."));
            return;
        }

        closeOpenViews();
        AuctionAdaptiveSearchInput<BountyBrowseContext> previousSearch = searchInput;
        BountyAdaptiveAddInput previousAdd = addInput;
        BountyPolicy previousPolicy = config.policy();
        config = candidate;
        searchInput = replacementSearch;
        addInput = replacementAdd;
        if (!candidate.policy().equals(previousPolicy)) {
            combat = new BountyCombatTracker(
                    candidate.policy(),
                    MAXIMUM_TRACKED_ATTACKERS,
                    () -> System.currentTimeMillis());
        }
        index = BountyIndex.empty(candidate.limits().maximumIndexedBounties());
        indexReady = false;
        if (previousSearch != null) {
            previousSearch.close();
        }
        if (previousAdd != null) {
            previousAdd.close();
        }
        rebuildIndex();
        sender.sendMessage(ConfigText.parse(
                "&aBounty config reloaded safely; the index is rebuilding."));
        plugin.getLogger().info("Bounty config reloaded; rebuilding its bounded RAM index.");
    }

    private void closeOpenViews() {
        for (Map.Entry<UUID, Session> entry : List.copyOf(sessions.entrySet())) {
            Player player = Bukkit.getPlayer(entry.getKey());
            if (player != null && player.isOnline()
                    && player.getOpenInventory().getTopInventory()
                    == entry.getValue().inventory) {
                player.closeInventory();
            }
        }
        sessions.clear();
    }

    // -------------------------------------------------------------------------------------
    // Placement
    // -------------------------------------------------------------------------------------

    private void submitPlacement(Player player, BountyAddDraft draft) {
        submitPlacement(
                player,
                draft.targetName(),
                draft.amountText(),
                draft.back(),
                draft.capturedTargetId().orElse(null));
    }

    /** Validates raw text, then charges exactly once through authoritative storage. */
    private void submitPlacement(
            Player player,
            String targetName,
            String amountText,
            BountyBrowseContext back,
            UUID capturedTargetId
    ) {
        requireMain();
        if (!ready()) {
            message(player, BountyMessageKey.UNAVAILABLE, Map.of());
            return;
        }
        KnownPlayerRegistry.Identity target;
        if (capturedTargetId != null) {
            // The flow began on a rendered head, so the exact player it represented is the
            // target even if that display name has since moved to another account.
            target = new KnownPlayerRegistry.Identity(
                    capturedTargetId, displayName(capturedTargetId));
        } else {
            KnownPlayerRegistry.Resolution resolution =
                    knownPlayers.resolve(targetName.strip());
            if (resolution.status() == KnownPlayerRegistry.Status.AMBIGUOUS) {
                message(player, BountyMessageKey.AMBIGUOUS_PLAYER, Map.of());
                failure(player);
                return;
            }
            if (resolution.status() != KnownPlayerRegistry.Status.EXACT) {
                message(player, BountyMessageKey.UNKNOWN_PLAYER,
                        Map.of("%player%", targetName.strip()));
                failure(player);
                return;
            }
            target = resolution.identity();
        }

        MoneyAmount amount;
        try {
            amount = CompactMoneyParser.parsePositive(amountText.strip());
        } catch (IllegalArgumentException exception) {
            message(player, BountyMessageKey.INVALID_AMOUNT, Map.of());
            failure(player);
            return;
        }

        BountyLimits limits = config.limits();
        if (amount.compareTo(limits.minimumContribution()) < 0) {
            message(player, BountyMessageKey.BELOW_MINIMUM,
                    Map.of("%minimum%", money(limits.minimumContribution())));
            failure(player);
            return;
        }
        if (amount.compareTo(limits.maximumContribution()) > 0) {
            message(player, BountyMessageKey.ABOVE_MAXIMUM,
                    Map.of("%maximum%", money(limits.maximumContribution())));
            failure(player);
            return;
        }

        if (!processing.add(player.getUniqueId())) {
            message(player, BountyMessageKey.BUSY, Map.of());
            return;
        }
        place(player, target, amount, back);
    }

    private void place(
            Player player,
            KnownPlayerRegistry.Identity target,
            MoneyAmount amount,
            BountyBrowseContext back
    ) {
        BountyPersistenceService bounties = persistence();
        if (bounties == null) {
            processing.remove(player.getUniqueId());
            message(player, BountyMessageKey.UNAVAILABLE, Map.of());
            return;
        }
        UUID contributorId = player.getUniqueId();
        // If this contributor's last identical placement ended with an unknown durable
        // outcome, reuse its operation UUID so the retry recovers that same operation
        // through ledger idempotency instead of risking a second debit.
        UnresolvedPlacement pending = unresolved.get(contributorId);
        UUID contributionId = pending != null && pending.matches(target.uuid(), amount)
                ? pending.contributionId()
                : UUID.randomUUID();
        bounties.place(
                        contributionId,
                        target.uuid(),
                        contributorId,
                        amount,
                        config.limits().maximumAggregate())
                .whenComplete((result, failure) -> onMain(() -> {
                    processing.remove(contributorId);
                    if (failure != null || result == null) {
                        plugin.getLogger().log(Level.WARNING,
                                "A bounty placement failed unexpectedly; no Money was exposed "
                                        + "as settled.", failure);
                        messageIfOnline(contributorId,
                                BountyMessageKey.STORAGE_UNAVAILABLE, Map.of());
                        return;
                    }
                    onPlacementSettled(contributorId, target, amount, result, back);
                }));
    }

    private void onPlacementSettled(
            UUID contributorId,
            KnownPlayerRegistry.Identity target,
            MoneyAmount amount,
            BountyPlacementResult result,
            BountyBrowseContext back
    ) {
        requireMain();
        Player contributor = Bukkit.getPlayer(contributorId);
        if (!result.status().settled()) {
            if (result.status() == BountyStorageStatus.COMMIT_OUTCOME_UNKNOWN) {
                // Remember the exact operation so an identical retry recovers it rather
                // than creating a second debit.
                rememberUnresolved(contributorId, result.contributionId(), target.uuid(), amount);
            } else {
                unresolved.remove(contributorId);
            }
            reportPlacementFailure(contributor, target, result);
            return;
        }
        unresolved.remove(contributorId);

        BountyAggregateSnapshot aggregate = result.aggregate().orElseThrow();
        index = index.with(new BountyIndexEntry(
                aggregate.targetId(),
                displayName(aggregate.targetId()),
                aggregate.total(),
                aggregate.updatedAtMillis()));
        plugin.refreshMoneyPresentation(contributorId);

        Map<String, String> tokens = Map.of(
                "%player%", target.name(),
                "%bounty%", money(amount),
                "%total%", money(aggregate.total()));
        if (contributor != null) {
            message(contributor, BountyMessageKey.ADDED, tokens);
            success(contributor);
            openBrowse(contributor, back);
        }
        if (config.notifyTarget()) {
            Player targetPlayer = Bukkit.getPlayer(target.uuid());
            if (targetPlayer != null && !target.uuid().equals(contributorId)) {
                message(targetPlayer, BountyMessageKey.TARGET_NOTIFIED, Map.of(
                        "%player%", contributor == null ? "" : contributor.getName(),
                        "%bounty%", money(amount),
                        "%total%", money(aggregate.total())));
            }
        }
        if (config.broadcastPlacements()) {
            broadcast(BountyMessageKey.BROADCAST, tokens);
        }
    }

    private void reportPlacementFailure(
            Player contributor,
            KnownPlayerRegistry.Identity target,
            BountyPlacementResult result
    ) {
        if (contributor == null) {
            return;
        }
        BountyMessageKey key = switch (result.status()) {
            case LIMIT_EXCEEDED -> BountyMessageKey.AGGREGATE_LIMIT;
            case MONEY_REJECTED -> "INSUFFICIENT_FUNDS".equals(result.failureCode())
                    ? BountyMessageKey.INSUFFICIENT_FUNDS
                    : BountyMessageKey.STORAGE_UNAVAILABLE;
            case COMMIT_OUTCOME_UNKNOWN -> BountyMessageKey.OUTCOME_UNKNOWN;
            default -> BountyMessageKey.STORAGE_UNAVAILABLE;
        };
        message(contributor, key, Map.of(
                "%player%", target.name(),
                "%maximum%", money(config.limits().maximumAggregate()),
                "%bounty%", money(config.limits().minimumContribution())));
        failure(contributor);
    }

    // -------------------------------------------------------------------------------------
    // Kill attribution and settlement
    // -------------------------------------------------------------------------------------

    /** Remembers the attacker so a later knockback or void death still credits them. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        if (!accepting || combat == null || !(event.getEntity() instanceof Player victim)) {
            return;
        }
        attacker(event.getDamager()).ifPresent(attribution ->
                combat.record(victim.getUniqueId(), attribution.attackerId(), attribution.kind()));
    }

    /** The shared {@link PlayerAttackers} rule, so Vanish's Combat gate blocks what this credits. */
    private Optional<Attribution> attacker(Entity damager) {
        return PlayerAttackers.resolve(damager).map(attacker -> new Attribution(
                attacker.player().getUniqueId(), attackKind(attacker.kind())));
    }

    static BountyAttackKind attackKind(PlayerAttackers.Kind kind) {
        return switch (kind) {
            case DIRECT -> BountyAttackKind.DIRECT;
            case PROJECTILE -> BountyAttackKind.PROJECTILE;
            case INDIRECT -> BountyAttackKind.INDIRECT;
        };
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent event) {
        if (!accepting || combat == null || config == null) {
            return;
        }
        Player victim = event.getEntity();
        UUID victimId = victim.getUniqueId();
        Optional<UUID> attackerId = combat.attacker(victimId);
        combat.clear(victimId);
        if (com.shotzok.killrewards.DeathRewardPolicy.excluded(plugin, victim)) {
            return; // Managed event deaths pay neither kill rewards nor bounties.
        }

        // A vanished killer is never paid or named: settling would broadcast the staff
        // member's name. The bounty stays on the victim for a later death.
        boolean attackerVanished = attackerId
                .filter(id -> !id.equals(victimId))
                .map(Bukkit::getPlayer)
                .map(plugin::isVanished)
                .orElse(false);
        BountyPayoutDecision decision = BountyPayoutResolver.resolve(
                victimId, attackerId, false, attackerVanished, config.policy());
        if (!decision.pays()) {
            if (decision.cause() == BountyPayoutCause.VANISHED_KILLER) {
                plugin.getLogger().info("Bounty on " + displayName(victimId)
                        + " was not settled because the killer was vanished; it remains active.");
            }
            return;
        }
        // Skip storage only when the read model is known to list every active bounty. If it
        // is incomplete for any reason, a miss proves nothing and storage decides.
        if (index != null && index.complete() && index.find(victimId) == null) {
            return;
        }
        settle(victimId, decision.recipientId().orElseThrow(), decision.cause());
    }

    private void settle(UUID victimId, UUID recipientId, BountyPayoutCause cause) {
        BountyPersistenceService bounties = persistence();
        if (bounties == null || !settling.add(victimId)) {
            return;
        }
        bounties.payout(victimId, recipientId, cause.name())
                .whenComplete((result, failure) -> onMain(() -> {
                    settling.remove(victimId);
                    if (failure != null || result == null) {
                        plugin.getLogger().log(Level.WARNING,
                                "A bounty payout failed unexpectedly; the bounty remains held "
                                        + "in escrow.", failure);
                        return;
                    }
                    onPayoutSettled(victimId, recipientId, cause, result);
                }));
    }

    private void onPayoutSettled(
            UUID victimId,
            UUID recipientId,
            BountyPayoutCause cause,
            BountyPayoutResult result
    ) {
        requireMain();
        if (result.status() == BountyStorageStatus.NO_BOUNTY) {
            // No bounty existed, so no Money moved and no payout message is sent.
            index = index.without(victimId);
            return;
        }
        if (result.status() != BountyStorageStatus.APPLIED) {
            // Never silent: an unpaid bounty is an operational event the owner must see.
            if (result.status() == BountyStorageStatus.COMMIT_OUTCOME_UNKNOWN) {
                plugin.getLogger().severe("Bounty payout for " + victimId
                        + " has an unknown durable outcome; retrying the identical"
                        + " settlement resolves it without paying twice.");
            } else {
                plugin.getLogger().warning("Bounty payout for " + victimId
                        + " did not settle [" + result.status() + "/" + result.failureCode()
                        + "]; the bounty remains held in escrow.");
            }
            return;
        }

        index = index.without(victimId);
        plugin.refreshMoneyPresentation(recipientId);
        String victimName = displayName(victimId);
        String recipientName = displayName(recipientId);
        Map<String, String> tokens = Map.of(
                "%player%", recipientName,
                "%target%", victimName,
                "%bounty%", money(result.amount()));

        Player recipient = Bukkit.getPlayer(recipientId);
        if (recipient != null) {
            boolean own = recipientId.equals(victimId);
            message(recipient, own ? BountyMessageKey.CLAIMED_OWN : BountyMessageKey.CLAIMED,
                    Map.of("%player%", victimName, "%bounty%", money(result.amount())));
            payoutSound(recipient);
        }
        if (config.notifyVictim() && !recipientId.equals(victimId)) {
            Player victim = Bukkit.getPlayer(victimId);
            if (victim != null) {
                message(victim, BountyMessageKey.VICTIM_NOTIFIED, Map.of(
                        "%player%", recipientName,
                        "%bounty%", money(result.amount())));
            }
        }
        if (config.broadcastPayouts()) {
            broadcast(BountyMessageKey.PAYOUT_BROADCAST, tokens);
        }
        plugin.getLogger().info("Bounty settled: " + victimName + " -> " + recipientName
                + " (" + cause.name() + ", " + money(result.amount()) + ").");
    }

    private record Attribution(UUID attackerId, BountyAttackKind kind) {
    }

    /** A placement whose durable outcome is unknown and which must be retried by identity. */
    private record UnresolvedPlacement(UUID contributionId, UUID targetId, MoneyAmount amount) {
        boolean matches(UUID candidateTarget, MoneyAmount candidateAmount) {
            return targetId.equals(candidateTarget) && amount.equals(candidateAmount);
        }
    }

    private void rememberUnresolved(
            UUID contributorId,
            UUID contributionId,
            UUID targetId,
            MoneyAmount amount
    ) {
        if (unresolved.size() >= MAXIMUM_UNRESOLVED_PLACEMENTS
                && !unresolved.containsKey(contributorId)) {
            unresolved.clear();
        }
        unresolved.put(contributorId,
                new UnresolvedPlacement(contributionId, targetId, amount));
    }

    // -------------------------------------------------------------------------------------
    // Browser GUI
    // -------------------------------------------------------------------------------------

    private void openBrowse(Player player, BountyBrowseContext requested) {
        requireMain();
        if (!ready()) {
            message(player, BountyMessageKey.UNAVAILABLE, Map.of());
            return;
        }
        if (requested.query().length() > config.limits().maximumQueryLength()) {
            message(player, BountyMessageKey.INVALID_SEARCH, Map.of());
            return;
        }
        if (searchInput != null) {
            searchInput.cancelPlayer(player, false);
        }

        List<BountyIndexEntry> view = index.view(requested.query(), requested.sort());
        int pages = Math.max(1, (view.size() + BountyGuiConfig.PAGE_SIZE - 1)
                / BountyGuiConfig.PAGE_SIZE);
        BountyBrowseContext context = requested.withPage(Math.min(requested.page(), pages - 1));

        UUID sessionId = UUID.randomUUID();
        BountyGuiHolder holder = new BountyGuiHolder(sessionId, BountyGuiType.BROWSE);
        Inventory inventory = Bukkit.createInventory(
                holder, 54,
                ConfigText.parse(config.gui().title(), pageTokens(context.page(), pages)));
        holder.attach(inventory);
        Session session = new Session(sessionId, BountyGuiType.BROWSE, inventory, context, pages);
        session.rows.addAll(view);
        sessions.put(player.getUniqueId(), session);
        renderBrowse(session);
        player.openInventory(inventory);
    }

    private void renderBrowse(Session session) {
        BountyGuiConfig gui = config.gui();
        for (int slot = 0; slot < 54; slot++) {
            session.inventory.setItem(slot, null);
        }
        int start = session.context.page() * BountyGuiConfig.PAGE_SIZE;
        session.displayed.clear();
        for (int offset = 0; offset < BountyGuiConfig.PAGE_SIZE
                && start + offset < session.rows.size(); offset++) {
            BountyIndexEntry entry = session.rows.get(start + offset);
            session.displayed.add(entry);
            session.inventory.setItem(offset, head(entry));
        }

        Map<String, String> page = pageTokens(session.context.page(), session.pages);
        for (int slot = 45; slot < 54; slot++) {
            session.inventory.setItem(
                    slot, gui.fillerEnabled() ? button(gui.filler(), page, false) : null);
        }

        boolean queryActive = !session.context.query().isBlank();
        Map<String, String> searchTokens = new HashMap<>(page);
        searchTokens.put("%query%", queryActive ? session.context.query() : gui.searchNone());
        // A control whose slot is GuiSlot.DISABLED is not rendered at all.
        setControl(session, gui.searchSlot(),
                () -> button(gui.search(), searchTokens, !queryActive));
        setControl(session, gui.filterSlot(),
                () -> filterButton(session.context, page));
        // Previous and Next always render; they are simply inert when unavailable.
        setControl(session, gui.previousSlot(),
                () -> button(gui.previous(), page, false));
        setControl(session, gui.refreshSlot(),
                () -> button(gui.refresh(), page, false));
        setControl(session, gui.nextSlot(),
                () -> button(gui.next(), page, false));
        setControl(session, gui.addSlot(),
                () -> button(gui.add(), page, false));
    }

    /** A normal player head with a simple name and a single bounty line. */
    private ItemStack head(BountyIndexEntry entry) {
        BountyGuiConfig gui = config.gui();
        ItemStack item = new ItemStack(gui.headMaterial());
        ItemMeta meta = item.getItemMeta();
        Map<String, String> tokens = Map.of(
                "%player%", entry.name(),
                "%bounty%", money(entry.total()));
        meta.customName(ConfigText.item(gui.headName(), tokens));
        meta.lore(gui.headLore().stream()
                .map(line -> ConfigText.item(line, tokens))
                .toList());
        markControl(meta);
        item.setItemMeta(meta);
        // Skins come only from already-available local profiles; rendering never blocks on a
        // network lookup, and a missing skin simply shows a plain head.
        if (meta instanceof SkullMeta && item.getItemMeta() instanceof SkullMeta skull) {
            OfflinePlayer owner = Bukkit.getOfflinePlayer(entry.targetId());
            PlayerHeads.applyCachedSkin(skull, owner);
            item.setItemMeta(skull);
        }
        return item;
    }

    private ItemStack filterButton(BountyBrowseContext context, Map<String, String> page) {
        Map<String, Component> marks = new HashMap<>();
        for (BountySort sort : BountySort.values()) {
            marks.put(sort.token(), ConfigText.parse(sort == context.sort()
                    ? config.gui().selectedMarker()
                    : config.gui().unselectedMarker()));
        }
        return button(config.gui().filter(), page, marks, false);
    }

    private ItemStack button(
            AuctionButtonConfig configured,
            Map<String, String> tokens,
            boolean hideClearLine
    ) {
        return button(configured, tokens, Map.of(), hideClearLine);
    }

    private ItemStack button(
            AuctionButtonConfig configured,
            Map<String, String> tokens,
            Map<String, Component> components,
            boolean hideClearLine
    ) {
        ItemStack item = new ItemStack(configured.material());
        ItemMeta meta = item.getItemMeta();
        meta.customName(ConfigText.item(configured.name(), tokens, components));
        meta.lore(configured.lore().stream()
                .filter(line -> !hideClearLine || !line.contains(CLEAR_MARKER))
                .map(line -> ConfigText.item(
                        line.replace(CLEAR_MARKER, ""), tokens, components))
                .toList());
        markControl(meta);
        item.setItemMeta(meta);
        return item;
    }

    private void markControl(ItemMeta meta) {
        meta.getPersistentDataContainer().set(controlKey, PersistentDataType.BYTE, (byte) 1);
    }

    // -------------------------------------------------------------------------------------
    // Add flow
    // -------------------------------------------------------------------------------------

    private void openAdd(Player player, BountyAddDraft draft) {
        requireMain();
        if (!ready() || addInput == null) {
            message(player, BountyMessageKey.UNAVAILABLE, Map.of());
            return;
        }
        if (processing.contains(player.getUniqueId())) {
            message(player, BountyMessageKey.BUSY, Map.of());
            return;
        }
        sessions.remove(player.getUniqueId());
        player.closeInventory();
        addInput.open(player, draft);
    }

    private void onAddSubmitted(BountyAdaptiveAddInput.AddResult result) {
        requireMain();
        Player player = result.player();
        BountyAddDraft draft = result.draft();
        if (!draft.complete()) {
            message(player, BountyMessageKey.USAGE, Map.of());
            openBrowse(player, draft.back());
            return;
        }
        if (result.requiresConfirmation()) {
            openConfirm(player, draft);
            return;
        }
        submitPlacement(player, draft);
    }

    /** Sequential anvil fallback: collect the target, then the amount, then confirm. */
    private void openAddAnvil(Player player, BountyAddDraft draft) {
        requireMain();
        boolean needsTarget = draft.targetName().isBlank();
        BountyAddInputConfig input = config.addInput();
        UUID sessionId = UUID.randomUUID();
        BountyGuiHolder holder = new BountyGuiHolder(sessionId, BountyGuiType.ANVIL);
        Inventory inventory = Bukkit.createInventory(
                holder,
                InventoryType.ANVIL,
                ConfigText.parse(needsTarget
                        ? input.anvilPlayerTitle()
                        : input.anvilAmountTitle()));
        holder.attach(inventory);

        ItemStack seed = new ItemStack(Material.PAPER);
        ItemMeta meta = seed.getItemMeta();
        String initial = needsTarget ? draft.targetName() : draft.amountText();
        meta.customName(Component.text(initial.isBlank()
                ? (needsTarget ? input.signPlayerPrompt() : input.signAmountPrompt())
                : initial));
        markControl(meta);
        seed.setItemMeta(meta);
        inventory.setItem(0, seed);

        Session session = new Session(
                sessionId, BountyGuiType.ANVIL, inventory, draft.back(), 1);
        session.draft = draft;
        session.awaitingTarget = needsTarget;
        sessions.put(player.getUniqueId(), session);
        player.openInventory(inventory);
    }

    private void openSearchAnvil(Player player, BountyBrowseContext context) {
        requireMain();
        UUID sessionId = UUID.randomUUID();
        BountyGuiHolder holder = new BountyGuiHolder(sessionId, BountyGuiType.ANVIL);
        Inventory inventory = Bukkit.createInventory(
                holder,
                InventoryType.ANVIL,
                ConfigText.parse(config.searchInput().dialogTitle()));
        holder.attach(inventory);

        ItemStack seed = new ItemStack(Material.PAPER);
        ItemMeta meta = seed.getItemMeta();
        meta.customName(Component.text(context.query().isBlank()
                ? config.searchInput().signPrompt()
                : context.query()));
        markControl(meta);
        seed.setItemMeta(meta);
        inventory.setItem(0, seed);

        Session session = new Session(sessionId, BountyGuiType.ANVIL, inventory, context, 1);
        session.searching = true;
        sessions.put(player.getUniqueId(), session);
        player.openInventory(inventory);
    }

    /** The legacy-client confirmation. Nothing is charged until Confirm is clicked. */
    private void openConfirm(Player player, BountyAddDraft draft) {
        requireMain();
        BountyAddInputConfig input = config.addInput();
        UUID sessionId = UUID.randomUUID();
        BountyGuiHolder holder = new BountyGuiHolder(sessionId, BountyGuiType.CONFIRM);
        Inventory inventory = Bukkit.createInventory(
                holder,
                BountyAddInputConfig.confirmSize(),
                ConfigText.parse(input.confirmTitle()));
        holder.attach(inventory);

        Map<String, String> tokens = Map.of(
                "%player%", draft.targetName(),
                "%bounty%", draft.amountText());
        inventory.setItem(input.summarySlot(), button(input.confirmSummary(), tokens, false));
        inventory.setItem(input.confirmSlot(), button(input.confirmButton(), tokens, false));
        inventory.setItem(input.cancelSlot(), button(input.cancelButton(), tokens, false));

        Session session = new Session(
                sessionId, BountyGuiType.CONFIRM, inventory, draft.back(), 1);
        session.draft = draft;
        sessions.put(player.getUniqueId(), session);
        player.openInventory(inventory);
    }

    // -------------------------------------------------------------------------------------
    // Events
    // -------------------------------------------------------------------------------------

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)
                || !(event.getView().getTopInventory().getHolder() instanceof BountyGuiHolder holder)) {
            return;
        }
        event.setCancelled(true);
        Session session = sessions.get(player.getUniqueId());
        if (session == null || !session.id.equals(holder.sessionId())
                || session.inventory != event.getView().getTopInventory()) {
            return;
        }
        switch (session.type) {
            case ANVIL -> anvilClick(event, player, session);
            case CONFIRM -> confirmClick(event, player, session);
            case BROWSE -> {
                if (event.getClickedInventory() == session.inventory) {
                    browseClick(event, player, session);
                }
            }
        }
    }

    private void browseClick(InventoryClickEvent event, Player player, Session session) {
        BountyGuiConfig gui = config.gui();
        int slot = event.getSlot();
        if (slot < BountyGuiConfig.PAGE_SIZE) {
            if (!config.headOpensAddFlow() || slot >= session.displayed.size()) {
                return;
            }
            if (!player.hasPermission(config.addPermission())) {
                message(player, BountyMessageKey.NO_PERMISSION, Map.of());
                return;
            }
            BountyIndexEntry entry = session.displayed.get(slot);
            play(player, config.sounds().select());
            openAdd(player, BountyAddDraft.forTarget(
                    entry.targetId(), entry.name(), session.context));
            return;
        }
        if (matches(slot, gui.searchSlot())) {
            if (event.isRightClick()) {
                if (!session.context.query().isBlank()) {
                    play(player, config.sounds().search());
                    openBrowse(player, session.context.withQuery(""));
                }
            } else if (event.isLeftClick() && searchInput != null) {
                play(player, config.sounds().search());
                sessions.remove(player.getUniqueId(), session);
                player.closeInventory();
                searchInput.open(player, session.context);
            }
        } else if (matches(slot, gui.filterSlot())) {
            play(player, config.sounds().filter());
            BountySort selected = session.context.sort().next();
            preferences.set(SORT_PREFERENCE, player.getUniqueId(), selected);
            openBrowse(player, session.context.withSort(selected));
        } else if (matches(slot, gui.previousSlot())) {
            if (session.context.page() > 0) {
                play(player, config.sounds().pagePrevious());
                openBrowse(player, session.context.withPage(session.context.page() - 1));
            }
        } else if (matches(slot, gui.nextSlot())) {
            if (session.context.page() + 1 < session.pages) {
                play(player, config.sounds().pageNext());
                openBrowse(player, session.context.withPage(session.context.page() + 1));
            }
        } else if (matches(slot, gui.refreshSlot())) {
            play(player, config.sounds().refresh());
            rebuildIndex();
            openBrowse(player, session.context);
        } else if (matches(slot, gui.addSlot())) {
            if (!player.hasPermission(config.addPermission())) {
                message(player, BountyMessageKey.NO_PERMISSION, Map.of());
                return;
            }
            play(player, config.sounds().select());
            openAdd(player, BountyAddDraft.empty(session.context));
        }
    }

    private void anvilClick(InventoryClickEvent event, Player player, Session session) {
        if (event.getRawSlot() != 2
                || !(event.getView() instanceof org.bukkit.inventory.view.AnvilView anvil)) {
            return;
        }
        String typed = Optional.ofNullable(anvil.getRenameText()).orElse("").strip();
        sessions.remove(player.getUniqueId(), session);
        if (session.searching) {
            play(player, config.sounds().search());
            openBrowse(player, session.context.withQuery(typed));
            return;
        }
        BountyAddDraft draft = session.draft == null
                ? BountyAddDraft.empty(session.context)
                : session.draft;
        if (session.awaitingTarget) {
            if (typed.isBlank()) {
                message(player, BountyMessageKey.ADD_CANCELLED, Map.of());
                play(player, config.sounds().cancel());
                openBrowse(player, session.context);
                return;
            }
            openAddAnvil(player, draft.withTargetName(
                    BountyAdaptiveAddInput.trimmed(typed, 16)));
            return;
        }
        if (typed.isBlank()) {
            message(player, BountyMessageKey.ADD_CANCELLED, Map.of());
            play(player, config.sounds().cancel());
            openBrowse(player, session.context);
            return;
        }
        openConfirm(player, draft.withAmountText(BountyAdaptiveAddInput.trimmed(typed, 32)));
    }

    private void confirmClick(InventoryClickEvent event, Player player, Session session) {
        BountyAddInputConfig input = config.addInput();
        int slot = event.getSlot();
        BountyAddDraft draft = session.draft;
        if (slot == input.cancelSlot()) {
            sessions.remove(player.getUniqueId(), session);
            message(player, BountyMessageKey.ADD_CANCELLED, Map.of());
            play(player, config.sounds().cancel());
            openBrowse(player, session.context);
        } else if (slot == input.confirmSlot() && draft != null) {
            sessions.remove(player.getUniqueId(), session);
            play(player, config.sounds().confirm());
            player.closeInventory();
            submitPlacement(player, draft);
        }
    }

    @EventHandler
    public void onPrepareAnvil(PrepareAnvilEvent event) {
        if (!(event.getView().getPlayer() instanceof Player player)) {
            return;
        }
        Session session = sessions.get(player.getUniqueId());
        if (session == null || session.type != BountyGuiType.ANVIL
                || event.getView().getTopInventory() != session.inventory) {
            return;
        }
        ItemStack source = session.inventory.getItem(0);
        if (source != null) {
            event.setResult(source.clone());
            event.getView().setRepairCost(0);
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof BountyGuiHolder
                && event.getRawSlots().stream()
                .anyMatch(slot -> slot < event.getView().getTopInventory().getSize())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        knownPlayers.remember(event.getPlayer().getUniqueId(), event.getPlayer().getName());
        if (index != null) {
            index = index.withNames(this::displayName);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        cancelInputs(event.getPlayer());
        sessions.remove(event.getPlayer().getUniqueId());
        processing.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onTeleport(PlayerTeleportEvent event) {
        cancelInputs(event.getPlayer());
    }

    @EventHandler
    public void onMove(PlayerMoveEvent event) {
        if (!event.hasChangedBlock()) {
            return;
        }
        if (searchInput != null
                && searchInput.isUsing(event.getPlayer(), AuctionSearchInputMode.SIGN)) {
            searchInput.cancelPlayer(event.getPlayer(), false);
        }
        if (addInput != null
                && addInput.isUsing(event.getPlayer(), AuctionSearchInputMode.SIGN)) {
            addInput.cancelPlayer(event.getPlayer(), false);
        }
    }

    private void cancelInputs(Player player) {
        if (searchInput != null) {
            searchInput.cancelPlayer(player, false);
        }
        if (addInput != null) {
            addInput.cancelPlayer(player, false);
        }
    }

    // -------------------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------------------

    private boolean ready() {
        return accepting
                && config != null
                && config.enabled()
                && index != null
                && indexReady
                && persistence() != null;
    }

    /** Fails closed unless Money routing authority is exactly safe and the service is READY. */
    private BountyPersistenceService persistence() {
        if (!moneyModule.routingReport().safe()) {
            return null;
        }
        if (moneyModule.service().map(service -> service.state()).orElse(MoneyServiceState.NEW)
                != MoneyServiceState.READY) {
            return null;
        }
        return moneyModule.bountyPersistence().orElse(null);
    }

    private String displayName(UUID playerId) {
        KnownPlayerRegistry.Resolution resolution = knownPlayers.resolve(playerId.toString());
        if (resolution.status() == KnownPlayerRegistry.Status.EXACT) {
            return resolution.identity().name();
        }
        Player online = Bukkit.getPlayer(playerId);
        if (online != null) {
            return online.getName();
        }
        return playerId.toString().substring(0, 8);
    }

    private String money(MoneyAmount amount) {
        return SellValueFormatter.compact(amount, config.currencySymbol());
    }

    private static Map<String, String> pageTokens(int page, int pages) {
        return Map.of(
                "%page%", String.valueOf(page + 1),
                "%pages%", String.valueOf(pages));
    }

    private void messageIfOnline(UUID playerId, BountyMessageKey key, Map<String, String> tokens) {
        Player player = Bukkit.getPlayer(playerId);
        if (player != null) {
            message(player, key, tokens);
        }
    }

    private void broadcast(BountyMessageKey key, Map<String, String> tokens) {
        AuctionMessage configured = config.message(key);
        if (configured.delivery() == AuctionMessageDelivery.DISABLED) {
            return;
        }
        Component component = ConfigText.parse(configured.text(), tokens);
        for (Player online : plugin.getServer().getOnlinePlayers()) {
            if (configured.delivery() == AuctionMessageDelivery.ACTION_BAR) {
                online.sendActionBar(component);
            } else {
                online.sendMessage(component);
            }
        }
    }

    private void message(CommandSender sender, BountyMessageKey key, Map<String, String> tokens) {
        AuctionMessage configured = config == null
                ? new AuctionMessage("<red>Bounties are unavailable.", AuctionMessageDelivery.CHAT)
                : config.message(key);
        if (configured.delivery() == AuctionMessageDelivery.DISABLED) {
            return;
        }
        // Dynamic values are inserted as literal Components, so a player name can never
        // inject MiniMessage formatting or a click action.
        Component component = ConfigText.parse(configured.text(), tokens);
        if (configured.delivery() == AuctionMessageDelivery.ACTION_BAR
                && sender instanceof Player player) {
            player.sendActionBar(component);
        } else {
            sender.sendMessage(component);
        }
    }

    private void openSound(Player player) {
        play(player, config.sounds().open());
    }

    private void success(Player player) {
        play(player, config.sounds().success());
    }

    private void failure(Player player) {
        play(player, config.sounds().failure());
    }

    private void payoutSound(Player player) {
        play(player, config.sounds().payout());
    }

    private void play(Player player, ConfiguredSound configured) {
        if (config == null) {
            return;
        }
        configured.play(player);
    }

    private void onMain(Runnable task) {
        if (!plugin.isEnabled()) {
            return;
        }
        if (Bukkit.isPrimaryThread()) {
            task.run();
        } else {
            plugin.getServer().getScheduler().runTask(plugin, task);
        }
    }

    private static void requireMain() {
        if (!Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("Bounty work must run on the Paper main thread.");
        }
    }

    private static final class Session {
        private final UUID id;
        private final BountyGuiType type;
        private final Inventory inventory;
        private final BountyBrowseContext context;
        private final int pages;
        private final List<BountyIndexEntry> rows = new ArrayList<>();
        private final List<BountyIndexEntry> displayed = new ArrayList<>();
        private BountyAddDraft draft;
        private boolean awaitingTarget;
        private boolean searching;

        private Session(
                UUID id,
                BountyGuiType type,
                Inventory inventory,
                BountyBrowseContext context,
                int pages
        ) {
            this.id = id;
            this.type = type;
            this.inventory = inventory;
            this.context = context;
            this.pages = pages;
        }
    }
}
