package com.shotzok.core;

import com.shotzok.economy.bank.ShotzokBankModule;

import com.shotzok.adminpanel.ShotzokAdminPanelPlugin;
import com.shotzok.advancementxp.AdvancementXpPlugin;
import com.shotzok.advancementxp.challenge.ChallengeXpAwardExpectation;
import com.shotzok.advancementxp.challenge.ChallengeXpAwardRequest;
import com.shotzok.advancementxp.challenge.ChallengeXpAwardResult;
import com.shotzok.advancementxp.challenge.ChallengeXpAwardService;
import com.shotzok.afk.ShotzokAfkPlugin;
import com.shotzok.broadcast.ShotzokBroadcastPlugin;
import com.shotzok.core.ui.InventoryGhostSync;
import com.shotzok.challenges.ShotzokChallengesPlugin;
import com.shotzok.challenges.phase3.ChallengePhase3Status;
import com.shotzok.doublejump.ShotzokDoubleJumpPlugin;
import com.shotzok.events.ShotzokEventsPlugin;
import com.shotzok.economy.money.ShotzokMoneyModule;
import com.shotzok.economy.money.MoneyServiceState;
import com.shotzok.economy.money.routing.MoneyRoutingReport;
import com.shotzok.economy.auction.ShotzokAuctionModule;
import com.shotzok.economy.player.ShotzokPlayerMoneyModule;
import com.shotzok.economy.presentation.MoneyPresentationService;
import com.shotzok.economy.sell.SellValueFormatter;
import com.shotzok.economy.operations.EconomyOperationsModule;
import com.shotzok.economy.sell.CompletedSellReceiptService;
import com.shotzok.economy.sell.ReadOnlyCompletedSellReceiptService;
import com.shotzok.economy.sell.ShotzokSellModule;
import com.shotzok.bounty.ShotzokBountyModule;
import com.shotzok.economy.worth.ShotzokWorthModule;
import com.shotzok.economy.shop.ShotzokMoneyShopModule;
import com.shotzok.freekeys.ShotzokFreeKeysPlugin;
import com.shotzok.homes.ShotzokHomesPlugin;
import com.shotzok.keyshop.ShotzokKeyShopPlugin;
import com.shotzok.killrewards.ShotzokKillRewardsPlugin;
import com.shotzok.modpanel.ShotzokModPanelPlugin;
import com.shotzok.core.message.ConfiguredMessage;
import com.shotzok.ranks.ShotzokRanksPlugin;
import com.shotzok.reports.ShotzokReportsPlugin;
import com.shotzok.settings.ShotzokSettingsPlugin;
import com.shotzok.settings.api.ShotzokSettingsApi;
import com.shotzok.tpa.ShotzokTpaPlugin;
import com.shotzok.vanish.ShotzokVanishPlugin;
import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import java.io.File;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.Sound;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

public final class ShotzokCorePlugin extends JavaPlugin implements ShotzokSettingsApi, TabCompleter, Listener {
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();
    private static final String PURCHASE_NOTIFICATION_PERMISSION = "shotzokcore.purchase-notifications";
    /** Derived from {@link CoreCommands}, the one registration source; never list commands here. */
    private static final java.util.Set<String> ROUTED_COMMANDS = CoreCommands.routedRoots();

    private ShotzokSettingsPlugin settingsModule;
    private ShotzokHomesPlugin homesModule;
    private AdvancementXpPlugin advancementXpModule;
    private ShotzokKeyShopPlugin keyShopModule;
    private ShotzokModPanelPlugin modPanelModule;
    private ShotzokSpawnPlugin spawnModule;
    private ShotzokProfilePlugin profileModule;
    private ShotzokRulesPlugin rulesModule;
    private ShotzokMaintenancePlugin maintenanceModule;
    private ShotzokAdminPanelPlugin adminPanelModule;
    private ShotzokLinksPlugin linksModule;
    private ShotzokRtpPortalPlugin rtpPortalModule;
    private final ChunkTicketRegistry chunkTickets = new ChunkTicketRegistry(this);
    private com.shotzok.core.preference.PlayerUiPreferenceStore uiPreferences;
    private ShotzokGuidePlugin guideModule;
    private ShotzokBroadcastPlugin broadcastModule;
    private ShotzokRanksPlugin ranksModule;
    private ShotzokKillRewardsPlugin killRewardsModule;
    private ShotzokChallengesPlugin challengesModule;
    private ShotzokTpaPlugin tpaModule;
    private ShotzokAfkPlugin afkModule;
    private ShotzokFreeKeysPlugin freeKeysModule;
    private ShotzokReportsPlugin reportsModule;
    private ShotzokVanishPlugin vanishModule;
    private ShotzokDoubleJumpPlugin doubleJumpModule;
    private ShotzokEventsPlugin eventsModule;
    private com.shotzok.updatebook.ShotzokUpdateBookPlugin updateBookModule;
    private com.shotzok.analytics.ShotzokAnalyticsModule analyticsModule;
    private ShotzokMoneyModule moneyModule;
    private ShotzokPlayerMoneyModule playerMoneyModule;
    private MoneyPresentationService moneyPresentation;
    private ShotzokSellModule sellModule;
    private ShotzokAuctionModule auctionModule;
    private ShotzokWorthModule worthModule;
    private ShotzokMoneyShopModule moneyShopModule;
    private com.shotzok.economy.bank.ShotzokBankModule bankModule;
    private com.shotzok.discord.ShotzokDiscordModule discordModule;
    private ShotzokBountyModule bountyModule;
    private EconomyOperationsModule economyOperationsModule;
    private AutoCloseable itemWorthProjection;
    private PurchaseNotificationQueue purchaseNotifications;
    private StartupBanner startupBanner;
    private long startupStartedNanos;
    private volatile boolean closing;

    @Override
    public void onEnable() {
        startupStartedNanos = System.nanoTime();
        startupBanner = StartupBanner.load(this);
        this.moneyModule = new ShotzokMoneyModule(this);
        this.moneyModule.onEnable();
        this.settingsModule = new ShotzokSettingsPlugin(this);
        this.homesModule = new ShotzokHomesPlugin(this);
        this.advancementXpModule = new AdvancementXpPlugin(this);
        this.keyShopModule = new ShotzokKeyShopPlugin(this);
        this.modPanelModule = new ShotzokModPanelPlugin(this);
        this.spawnModule = new ShotzokSpawnPlugin(this);
        this.profileModule = new ShotzokProfilePlugin(this);
        this.rulesModule = new ShotzokRulesPlugin(this);
        this.maintenanceModule = new ShotzokMaintenancePlugin(this);
        this.adminPanelModule = new ShotzokAdminPanelPlugin(this);
        this.linksModule = new ShotzokLinksPlugin(this);
        this.rtpPortalModule = new ShotzokRtpPortalPlugin(this);
        this.guideModule = new ShotzokGuidePlugin(this);
        this.broadcastModule = new ShotzokBroadcastPlugin(this);
        this.ranksModule = new ShotzokRanksPlugin(this);
        this.killRewardsModule = new ShotzokKillRewardsPlugin(this);
        this.challengesModule = new ShotzokChallengesPlugin(
                this,
                challengeXpAwardService());
        this.tpaModule = new ShotzokTpaPlugin(this);
        this.afkModule = new ShotzokAfkPlugin(this);
        this.freeKeysModule = new ShotzokFreeKeysPlugin(this);
        this.reportsModule = new ShotzokReportsPlugin(this);
        this.vanishModule = new ShotzokVanishPlugin(this);
        this.doubleJumpModule = new ShotzokDoubleJumpPlugin(this);
        this.eventsModule = new ShotzokEventsPlugin(this);
        this.updateBookModule = new com.shotzok.updatebook.ShotzokUpdateBookPlugin(this);
        this.analyticsModule = new com.shotzok.analytics.ShotzokAnalyticsModule(
                this,
                () -> moneyModule == null ? Optional.empty() : moneyModule.analytics(),
                () -> updateBookModule);
        this.purchaseNotifications = new PurchaseNotificationQueue(
                new File(new File(getDataFolder(), "data"), "purchase-notifications.yml").toPath(),
                getLogger());

        registerCommands();
        getServer().getPluginManager().registerEvents(this, this);
        // Repairs the client's cursor after any cancelled inventory action, in
        // one place instead of in every menu that cancels clicks.
        getServer().getPluginManager().registerEvents(
                new InventoryGhostSync(this), this);

        settingsModule.onEnable();
        this.moneyPresentation = new MoneyPresentationService(
                this,
                moneyModule,
                settingsModule.getConfig().getLong(
                        "money-presentation.cache-ttl-seconds", 30L) * 1_000L,
                settingsModule.getConfig().getInt(
                        "money-presentation.leaderboard-limit", 100));
        moneyPresentation.start(settingsModule.getConfig().getLong(
                "money-presentation.refresh-seconds", 15L) * 20L);
        this.playerMoneyModule = new ShotzokPlayerMoneyModule(this, moneyModule, settingsModule);
        playerMoneyModule.onEnable();
        keyShopModule.onEnable();
        // Event hooks remove spent gear immediately when it is touched. The
        // periodic online sweep also catches a countdown reaching 0s while a
        // player stands still and produces no inventory event.
        com.shotzok.keyshop.expiry.ExpiredGearReaper expiredGearReaper =
                new com.shotzok.keyshop.expiry.ExpiredGearReaper(
                        keyShopModule.provenance().orElse(null),
                        this::notifyGearExpired,
                        player -> hasEconomyInventoryTransfer(player.getUniqueId()),
                        inventory -> sellModule != null && sellModule.chestInventoryBlocked(inventory));
        getServer().getPluginManager().registerEvents(
                expiredGearReaper,
                this);
        // Registered beside the reaper and for the same reason: signed gear
        // stays in circulation even when keyshop.yml failed validation, and
        // an anvil/grindstone/smithing edit would turn timed or budgeted gear
        // into permanent, unverifiable gear the reaper can no longer see.
        getServer().getPluginManager().registerEvents(
                new com.shotzok.keyshop.KeyShopTamperGuard(),
                this);
        // Every online player once a second, spread over the second's ticks.
        getServer().getScheduler().runTaskTimer(
                this,
                new com.shotzok.keyshop.expiry.OnlineGearSweep(
                        getServer()::getOnlinePlayers,
                        expiredGearReaper::sweepOnlinePlayer),
                1L,
                1L);
        homesModule.onEnable();
        advancementXpModule.onEnable();
        auctionModule = new ShotzokAuctionModule(
                this,
                moneyModule,
                keyShopModule.provenance().orElse(null),
                settingsModule.clientSupport(),
                () -> sellModule != null && sellModule.isCatalogueReady()
                        ? java.util.Optional.of(sellModule.priceSnapshot())
                        : java.util.Optional.empty());
        auctionModule.onEnable();
        sellModule = new ShotzokSellModule(
                this,
                moneyModule,
                keyShopModule.provenance().orElse(null));
        sellModule.onEnable();
        worthModule = new ShotzokWorthModule(
                this, sellModule, settingsModule.clientSupport());
        worthModule.onEnable();
        moneyShopModule = new ShotzokMoneyShopModule(this, moneyModule);
        moneyShopModule.onEnable();
        bankModule = new com.shotzok.economy.bank.ShotzokBankModule(this, moneyModule);
        bankModule.primeTaxPeriod();
        bountyModule = new ShotzokBountyModule(
                this, moneyModule, settingsModule.clientSupport());
        economyOperationsModule = new EconomyOperationsModule(
                this, moneyModule, auctionModule);
        economyOperationsModule.onEnable();
        enableItemWorthProjection();
        modPanelModule.onEnable();
        spawnModule.onEnable();
        profileModule.onEnable();
        rulesModule.onEnable();
        maintenanceModule.onEnable();
        adminPanelModule.onEnable();
        linksModule.onEnable();
        rtpPortalModule.onEnable();
        guideModule.onEnable();
        broadcastModule.onEnable();
        ranksModule.onEnable();
        killRewardsModule.onEnable();
        tpaModule.onEnable();
        afkModule.onEnable();
        freeKeysModule.onEnable();
        reportsModule.onEnable();
        vanishModule.onEnable();
        doubleJumpModule.onEnable();
        eventsModule.onEnable();
        updateBookModule.onEnable();
        analyticsModule.onEnable();
        enableMoneyDependentsAfterStartup();
        discordModule = new com.shotzok.discord.ShotzokDiscordModule(this);
        discordModule.onEnable();
    }

    @Override
    public void onDisable() {
        closing = true;
        try {
            disableFeatureModules();
        } finally {
            try {
                chunkTickets.close();
            } finally {
                if (moneyModule != null) {
                    moneyModule.onDisable();
                }
            }
        }
    }

    /**
     * The single store behind {@code data/ui-preferences.yml}. Auction and
     * Bounty share this one instance: each flush rewrites the whole file, so
     * two stores on the same path would silently drop each other's values.
     * Loaded once, on first use.
     */
    public synchronized com.shotzok.core.preference.PlayerUiPreferenceStore uiPreferences() {
        if (uiPreferences == null) {
            uiPreferences = new com.shotzok.core.preference.PlayerUiPreferenceStore(
                    getDataFolder().toPath().resolve("data").resolve("ui-preferences.yml"),
                    getLogger());
            uiPreferences.load();
        }
        return uiPreferences;
    }

    public ChunkTicketRegistry chunkTickets() {
        return chunkTickets;
    }

    private void enableMoneyDependentsAfterStartup() {
        moneyModule.startupResult().whenComplete((startup, failure) -> {
            Runnable continuation = () -> {
                if (closing || !isEnabled()) {
                    return;
                }
                if (failure != null || startup == null) {
                    challengesModule.onDependencyUnavailable(
                            "MONEY_STARTUP_UNAVAILABLE");
                    return;
                }
                if (startup.state() != MoneyServiceState.READY
                        || !startup.storageHealthy()) {
                    String code = startup.failureCode().isBlank()
                            ? startup.state().name()
                            : startup.failureCode();
                    challengesModule.onDependencyUnavailable(code);
                    return;
                }
                bountyModule.onEnable();
                bankModule.onEnable();
                challengesModule.onEnable();
                showStartupBanner();
            };
            if (Bukkit.isPrimaryThread()) {
                continuation.run();
                return;
            }
            try {
                getServer().getScheduler().runTask(this, continuation);
            } catch (RuntimeException exception) {
                if (!closing) {
                    getLogger().log(
                            java.util.logging.Level.SEVERE,
                            "Could not marshal Money-dependent feature startup to the "
                                    + "Paper main thread.",
                            exception);
                }
            }
        });
    }

    private void showStartupBanner() {
        if (startupBanner == null || moneyModule == null
                || !moneyModule.routingReport().safe()) {
            return;
        }
        long elapsedNanos = Math.max(0L, System.nanoTime() - startupStartedNanos);
        startupBanner.show(java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(
                elapsedNanos));
    }

    private void disableFeatureModules() {
        if (discordModule != null) discordModule.onDisable();
        if (analyticsModule != null) analyticsModule.onDisable();
        if (bankModule != null) bankModule.onDisable();
        if (moneyShopModule != null) {
            moneyShopModule.onDisable();
        }
        if (moneyPresentation != null) {
            moneyPresentation.close();
        }
        if (challengesModule != null) {
            challengesModule.onDisable();
        }
        disableItemWorthProjection();
        // Bounty stops accepting before Money closes, so any accepted placement or payout
        // drains through the still-open database thread rather than being abandoned.
        if (bountyModule != null) {
            bountyModule.onDisable();
        }
        if (sellModule != null) {
            if (worthModule != null) {
                worthModule.onDisable();
            }
            sellModule.onDisable();
        }
        if (economyOperationsModule != null) {
            economyOperationsModule.onDisable();
        }
        if (auctionModule != null) {
            auctionModule.onDisable();
        }
        if (homesModule != null) {
            homesModule.onDisable();
        }
        if (advancementXpModule != null) {
            advancementXpModule.onDisable();
        }
        if (keyShopModule != null) {
            keyShopModule.onDisable();
        }
        if (modPanelModule != null) {
            modPanelModule.onDisable();
        }
        if (spawnModule != null) {
            spawnModule.onDisable();
        }
        if (rtpPortalModule != null) {
            rtpPortalModule.onDisable();
        }
        if (adminPanelModule != null) {
            adminPanelModule.onDisable();
        }
        if (settingsModule != null) {
            if (playerMoneyModule != null) {
                playerMoneyModule.onDisable();
            }
            settingsModule.onDisable();
        }
        if (profileModule != null) {
            profileModule.onDisable();
        }
        if (rulesModule != null) {
            rulesModule.onDisable();
        }
        if (maintenanceModule != null) {
            maintenanceModule.onDisable();
        }
        if (linksModule != null) {
            linksModule.onDisable();
        }
        if (guideModule != null) {
            guideModule.onDisable();
        }
        if (broadcastModule != null) {
            broadcastModule.onDisable();
        }
        if (ranksModule != null) {
            ranksModule.onDisable();
        }
        if (killRewardsModule != null) {
            killRewardsModule.onDisable();
        }
        if (tpaModule != null) {
            tpaModule.onDisable();
        }
        if (freeKeysModule != null) {
            freeKeysModule.onDisable();
        }
        if (afkModule != null) {
            afkModule.onDisable();
        }
        if (reportsModule != null) {
            reportsModule.onDisable();
        }
        if (vanishModule != null) {
            vanishModule.onDisable();
        }
        if (doubleJumpModule != null) {
            doubleJumpModule.onDisable();
        }
        if (updateBookModule != null) {
            updateBookModule.onDisable();
        }
        if (eventsModule != null) {
            eventsModule.onDisable();
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String commandName = command.getName().toLowerCase(Locale.ROOT);
        if (commandName.equals("discord") && args.length > 0
                && Set.of("link", "unlink", "bot").contains(args[0].toLowerCase(Locale.ROOT))) {
            return discordModule != null && discordModule.command(sender, args);
        }
        if (ShotzokBankModule.handlesCommand(commandName)) {
            return bankModule != null && bankModule.onCommand(sender, commandName, args);
        }
        if (commandName.equals("home")) {
            return homesModule.onCommand(sender, command, label, args);
        }
        if (commandName.equals("leaderboards")) {
            return advancementXpModule.onCommand(sender, command, label, args);
        }
        if (commandName.equals("invsee")
                || commandName.equals("ecsee")
                || commandName.equals("ecclear")
                || commandName.equals("invclear")) {
            return modPanelModule.onStaffInventoryCommand(sender, commandName, args);
        }
        if (commandName.equals("helperpanel")) return modPanelModule.onHelperCommand(sender, args);
        if (commandName.equals("modpanel")) {
            return modPanelModule.onCommand(sender, command, label, args);
        }
        if (commandName.equals("keyshop")) {
            return keyShopModule.onCommand(sender, command, label, args);
        }
        if (commandName.equals("shop") || commandName.equals("moneyshop")) {
            return moneyShopModule != null && moneyShopModule.onCommand(sender, commandName, args);
        }
        if (commandName.equals("spawn")) {
            return spawnModule.onCommand(sender, command, label, args);
        }
        if (commandName.equals("profile")) {
            return profileModule.onCommand(sender, command, label, args);
        }
        if (commandName.equals("rules")) {
            return rulesModule.onCommand(sender, command, label, args);
        }
        if (commandName.equals("store")
                || commandName.equals("discord")
                || commandName.equals("website")) {
            return linksModule.onCommand(sender, command, label, args);
        }
        if (commandName.equals("guide")) {
            return guideModule.onCommand(sender, command, label, args);
        }
        if (commandName.equals("whatsnew")) {
            return updateBookModule.onCommand(sender, args);
        }
        if (commandName.equals("analytics")) {
            return analyticsModule.onCommand(sender, args);
        }
        if (commandName.equals("ranks") || commandName.equals("rank")
                || commandName.equals("checkrank")) {
            return ranksModule.onCommand(sender, command, label, args);
        }
        if (commandName.equals("creator")) {
            return ranksModule.onCommand(sender, command, label, args);
        }
        if (commandName.equals("challenges")) {
            return challengesModule.onCommand(sender, command, label, args);
        }
        if (commandName.equals("maintenance")) {
            return maintenanceModule.onCommand(sender, command, label, args);
        }
        if (commandName.equals("adminpanel")) {
            return adminPanelModule.onCommand(sender, command, label, args);
        }
        if (commandName.equals("adminwipe")) {
            return adminPanelModule.onCommand(sender, command, label, args);
        }
        if (commandName.equals("broadcast") || commandName.equals("bcast")) {
            return broadcastModule.onCommand(sender, command, label, args);
        }
        if (commandName.equals("rankpurchased") || commandName.equals("keyspurchased")) {
            return purchaseNotificationCommand(sender, commandName, args);
        }
        if (commandName.equals("rtpportal")) {
            return rtpPortalModule.onCommand(sender, command, label, args);
        }
        if (commandName.equals("rtp")) {
            return rtpPortalModule.onRtpCommand(sender, args);
        }
        if (commandName.equals("tpa")
                || commandName.equals("tpahere")
                || commandName.equals("tpaccept")
                || commandName.equals("tpdeny")
                || commandName.equals("tpacancel")) {
            return tpaModule.onCommand(sender, commandName, args);
        }
        if (commandName.equals("afkarea")) {
            return afkModule.onAreaCommand(sender, args);
        }
        if (commandName.equals("freekeys")) {
            return freeKeysModule.onCommand(sender, args);
        }
        if (commandName.equals("report")
                || commandName.equals("bug")
                || commandName.equals("reports")) {
            return reportsModule.onCommand(sender, commandName, args);
        }
        if (commandName.equals("vanish")) {
            return vanishModule.onCommand(sender, args);
        }
        if (commandName.equals("doublejump")) {
            return doubleJumpModule.onCommand(sender, args);
        }
        if (commandName.equals("event")) {
            return eventsModule.onCommand(sender, args);
        }
        if (commandName.equals("sell")) {
            return sellModule != null && sellModule.onCommand(sender, args);
        }
        if (commandName.equals("worth")) {
            return worthModule != null && worthModule.onCommand(sender, args);
        }
        if (commandName.equals("bounty")
                || commandName.equals("bounties")
                || commandName.equals("bountis")) {
            return bountyModule != null && bountyModule.onCommand(sender, args);
        }
        if (commandName.equals("ah")) {
            if (economyOperationsModule != null
                    && economyOperationsModule.handlesAuction(sender, args)) {
                return true;
            }
            return auctionModule != null && auctionModule.onCommand(sender, args);
        }
        if (commandName.equals("balance")
                || commandName.equals("money")
                || commandName.equals("pay")
                || commandName.equals("paytoggle")) {
            if (commandName.equals("money")
                    && economyOperationsModule != null
                    && economyOperationsModule.handlesMoney(sender, args)) {
                return true;
            }
            return playerMoneyModule != null
                    && playerMoneyModule.onCommand(sender, commandName, args);
        }
        if (commandName.equals("settings")
                || commandName.equals("menu")
                || commandName.equals("ignore")
                || commandName.equals("unignore")
                || commandName.equals("nightvision")) {
            return settingsModule.onCommand(sender, command, label, args);
        }
        getLogger().warning("Command /" + command.getName() + " is registered but not routed to a module. Add it to ShotzokCorePlugin.onCommand.");
        return false;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        if (command.getName().equalsIgnoreCase("discord")) {
            if (args.length == 1) {
                List<String> options = new ArrayList<>(List.of("link", "unlink"));
                if (sender.hasPermission("shotzokcore.discord.admin")) options.add("bot");
                options.addAll(linksModule.onTabComplete(sender, args));
                return options.stream().filter(value -> value.startsWith(args[0].toLowerCase(Locale.ROOT))).distinct().toList();
            }
            if (args.length == 2 && args[0].equalsIgnoreCase("bot") && sender.hasPermission("shotzokcore.discord.admin"))
                return List.of("status", "restarting", "normal").stream().filter(value -> value.startsWith(args[1].toLowerCase(Locale.ROOT))).toList();
        }
        if (ShotzokBankModule.handlesCommand(command.getName())) {
            return bankModule == null ? List.of() : bankModule.tabComplete(sender, command.getName(), args);
        }
        if (command.getName().equalsIgnoreCase("ignore")
                || command.getName().equalsIgnoreCase("unignore")) {
            return settingsModule.onTabComplete(sender, command.getName(), args);
        }
        if (command.getName().equalsIgnoreCase("home")) {
            return homesModule.onTabComplete(sender, command, label, args);
        }
        if (command.getName().equalsIgnoreCase("leaderboards")) {
            return advancementXpModule.onTabComplete(sender, command, label, args);
        }
        if (command.getName().equalsIgnoreCase("helperpanel")) {
            return sender instanceof Player player && modPanelModule.canOpenHelper(player) && args.length <= 1
                    ? onlinePlayerSuggestions(sender, args) : List.of();
        }
        if (command.getName().equalsIgnoreCase("modpanel")) {
            return modPanelModule.onTabComplete(sender, command, label, args);
        }
        if (command.getName().equalsIgnoreCase("invsee")
                || command.getName().equalsIgnoreCase("ecsee")
                || command.getName().equalsIgnoreCase("ecclear")
                || command.getName().equalsIgnoreCase("invclear")) {
            return args.length <= 1 ? onlinePlayerSuggestions(sender, args) : List.of();
        }
        if (command.getName().equalsIgnoreCase("keyshop")) {
            return keyShopModule.onTabComplete(sender, command, label, args);
        }
        if (command.getName().equalsIgnoreCase("spawn")) {
            return spawnModule.onTabComplete(sender, command, label, args);
        }
        if (command.getName().equalsIgnoreCase("profile")) {
            return profileModule.onTabComplete(sender, command, label, args);
        }
        if (command.getName().equalsIgnoreCase("rules")) {
            return rulesModule.onTabComplete(sender, args);
        }
        if (command.getName().equalsIgnoreCase("store")
                || command.getName().equalsIgnoreCase("discord")
                || command.getName().equalsIgnoreCase("website")) {
            return linksModule.onTabComplete(sender, args);
        }
        if (command.getName().equalsIgnoreCase("guide")) {
            return guideModule.onTabComplete(sender, args);
        }
        if (command.getName().equalsIgnoreCase("whatsnew")) {
            return updateBookModule.onTabComplete(sender, args);
        }
        if (command.getName().equalsIgnoreCase("analytics")) {
            return analyticsModule.onTabComplete(sender, args);
        }
        if (command.getName().equalsIgnoreCase("ranks") || command.getName().equalsIgnoreCase("rank")) {
            return ranksModule.onTabComplete(sender, args);
        }
        if (command.getName().equalsIgnoreCase("creator")) {
            return ranksModule.onTabComplete(sender, args);
        }
        if (command.getName().equalsIgnoreCase("checkrank")) {
            return List.of();
        }
        if (command.getName().equalsIgnoreCase("challenges")) {
            return challengesModule.onTabComplete(sender, args);
        }
        if (command.getName().equalsIgnoreCase("report")
                || command.getName().equalsIgnoreCase("bug")
                || command.getName().equalsIgnoreCase("reports")) {
            return reportsModule.onTabComplete(sender, command.getName(), args);
        }
        if (command.getName().equalsIgnoreCase("maintenance")) {
            return maintenanceModule.onTabComplete(sender, args);
        }
        if (command.getName().equalsIgnoreCase("adminpanel")) {
            return adminPanelModule.onTabComplete(sender, command, label, args);
        }
        if (command.getName().equalsIgnoreCase("adminwipe")) {
            return adminPanelModule.onTabComplete(sender, command, label, args);
        }
        if (command.getName().equalsIgnoreCase("broadcast") || command.getName().equalsIgnoreCase("bcast")) {
            return broadcastModule.onTabComplete(sender, args);
        }
        if (command.getName().equalsIgnoreCase("rtpportal")) {
            return rtpPortalModule.onTabComplete(sender, command, label, args);
        }
        if (command.getName().equalsIgnoreCase("afkarea")) {
            return afkModule.onAreaTabComplete(sender, args);
        }
        if (command.getName().equalsIgnoreCase("tpa")
                || command.getName().equalsIgnoreCase("tpahere")
                || command.getName().equalsIgnoreCase("tpaccept")
                || command.getName().equalsIgnoreCase("tpdeny")
                || command.getName().equalsIgnoreCase("tpacancel")) {
            return tpaModule.onTabComplete(sender, command.getName(), args);
        }
        if (command.getName().equalsIgnoreCase("vanish")) {
            return vanishModule.onTabComplete(sender, args);
        }
        if (command.getName().equalsIgnoreCase("doublejump")) {
            return doubleJumpModule.onTabComplete(sender, args);
        }
        if (command.getName().equalsIgnoreCase("event")) {
            return eventsModule.onTabComplete(sender, args);
        }
        if (command.getName().equalsIgnoreCase("balance")
                || command.getName().equalsIgnoreCase("money")
                || command.getName().equalsIgnoreCase("pay")
                || command.getName().equalsIgnoreCase("paytoggle")) {
            List<String> ordinary = playerMoneyModule == null
                    ? List.of()
                    : playerMoneyModule.onTabComplete(sender, command.getName(), args);
            if (command.getName().equalsIgnoreCase("money")
                    && economyOperationsModule != null && args.length > 0) {
                List<String> operator =
                        economyOperationsModule.tabCompleteMoney(sender, args);
                return java.util.stream.Stream.concat(ordinary.stream(), operator.stream())
                        .distinct()
                        .sorted(String.CASE_INSENSITIVE_ORDER)
                        .toList();
            }
            return ordinary;
        }
        if (command.getName().equalsIgnoreCase("ah")) {
            List<String> ordinary = auctionModule == null
                    ? List.of()
                    : auctionModule.onTabComplete(sender, args);
            if (economyOperationsModule != null && args.length > 0) {
                List<String> operator =
                        economyOperationsModule.tabCompleteAuction(sender, args);
                return java.util.stream.Stream.concat(ordinary.stream(), operator.stream())
                        .distinct()
                        .sorted(String.CASE_INSENSITIVE_ORDER)
                        .toList();
            }
            return ordinary;
        }
        if (command.getName().equalsIgnoreCase("sell")) {
            return sellModule == null
                    ? List.of()
                    : sellModule.onTabComplete(sender, args);
        }
        if (command.getName().equalsIgnoreCase("moneyshop")) {
            return moneyShopModule == null ? List.of() : moneyShopModule.onTabComplete(sender, args);
        }
        if (command.getName().equalsIgnoreCase("shop")) {
            return List.of();
        }
        if (command.getName().equalsIgnoreCase("worth")) {
            return worthModule == null
                    ? List.of()
                    : worthModule.onTabComplete(sender, args);
        }
        if (command.getName().equalsIgnoreCase("bounty")
                || command.getName().equalsIgnoreCase("bounties")
                || command.getName().equalsIgnoreCase("bountis")) {
            return bountyModule == null
                    ? List.of()
                    : bountyModule.onTabComplete(sender, args);
        }
        // The settings module has no tab completion; /settings and /menu fall through here.
        return List.of();
    }

    @Override
    public boolean advancementFeedbackEnabled(UUID uuid) {
        return settingsModule == null || settingsModule.advancementFeedbackEnabled(uuid);
    }

    @Override
    public boolean challengeAutoClaimEnabled(UUID uuid) {
        return settingsModule != null && settingsModule.challengeAutoClaimEnabled(uuid);
    }

    @Override
    public boolean challengeAutoClaimAvailable(Player player) {
        return settingsModule != null && settingsModule.challengeAutoClaimAvailable(player);
    }

    @Override
    public boolean passiveKeyNotificationsEnabled(Player player) {
        return settingsModule == null || settingsModule.passiveKeyNotificationsEnabled(player);
    }

    @Override
    public boolean outgoingTpaConfirmationEnabled(UUID uuid) {
        return settingsModule == null || settingsModule.outgoingTpaConfirmationEnabled(uuid);
    }

    @Override
    public boolean tpaAutoAcceptEnabled(UUID uuid) {
        return settingsModule != null && settingsModule.tpaAutoAcceptEnabled(uuid);
    }

    @Override
    public boolean tpaChatMessagesEnabled(UUID uuid) {
        return settingsModule == null || settingsModule.tpaChatMessagesEnabled(uuid);
    }

    @Override
    public boolean incomingTpaConfirmationEnabled(UUID uuid) {
        return settingsModule == null || settingsModule.incomingTpaConfirmationEnabled(uuid);
    }

    @Override
    public boolean receiveTpaRequests(UUID uuid) {
        return settingsModule == null || settingsModule.receiveTpaRequests(uuid);
    }

    @Override
    public boolean receiveTpaHereRequests(UUID uuid) {
        return settingsModule == null || settingsModule.receiveTpaHereRequests(uuid);
    }

    public boolean isIgnoring(UUID owner, UUID actor) {
        return settingsModule != null && settingsModule.isIgnoring(owner, actor);
    }

    public boolean auctionPurchaseConfirmation(UUID uuid) {
        return settingsModule == null
                || settingsModule.auctionPurchaseConfirmation(uuid);
    }

    public boolean auctionSounds(UUID uuid) {
        return settingsModule == null || settingsModule.auctionSounds(uuid);
    }

    public boolean auctionSoldNotifications(UUID uuid) {
        return settingsModule == null
                || settingsModule.auctionSoldNotifications(uuid);
    }

    public boolean vanishBlocksMobSpawning(Player player) {
        return vanishModule != null && vanishModule.blocksMobSpawning(player);
    }

    public boolean isVanished(Player player) {
        return vanishModule != null && vanishModule.isVanished(player);
    }


    public boolean adminPanelAccessVerified(Player player) {
        return adminPanelModule != null && adminPanelModule.canUsePanel(player);
    }

    public void openAdminPanel(Player player) {
        if (adminPanelModule != null) {
            adminPanelModule.open(player);
        }
    }

    public void openFreeKeysAdmin(Player player) {
        if (freeKeysModule != null) {
            freeKeysModule.openAdmin(player);
        }
    }

    public void auditAdminAction(CommandSender sender, String action, String detail) {
        if (adminPanelModule != null) {
            adminPanelModule.logAudit(sender, action, detail);
        }
    }

    public boolean isEventWorld(String worldName) {
        return eventsModule != null && eventsModule.isEventWorld(worldName);
    }

    public boolean hasEventInventory(UUID playerId) {
        return eventsModule != null && eventsModule.ownsInventory(playerId);
    }

    /** True when the player's current flight is the Double Jump module's temporary grant. */
    public boolean doubleJumpGrantedFlight(UUID playerId) {
        return doubleJumpModule != null && doubleJumpModule.isGrantedFlight(playerId);
    }

    public boolean hasEconomyInventoryTransfer(UUID playerId) {
        return hasBankInventoryTransfer(playerId) || hasShopInventoryTransfer(playerId) || hasSellInventoryTransfer(playerId)
                || hasAuctionInventoryTransfer(playerId);
    }

    public boolean hasBankInventoryTransfer(UUID playerId) {
        return bankModule != null && bankModule.blocked(playerId);
    }
    public boolean sellCashPayoutEnabled(UUID playerId) {
        return settingsModule != null && settingsModule.sellCashPayout(playerId);
    }
    public java.util.concurrent.CompletableFuture<Boolean> paySellCash(
            com.shotzok.economy.sell.CompletedSellReceipt receipt) {
        return bankModule == null ? java.util.concurrent.CompletableFuture.completedFuture(false)
                : bankModule.paySellCash(receipt);
    }
    public boolean bankDialogs(Player player) {
        return settingsModule != null && settingsModule.clientSupport().shouldUseDialog(player);
    }
    public java.util.concurrent.CompletableFuture<Boolean> prepareCashCheckout(com.shotzok.economy.bank.CashCheckout checkout) {
        return bankModule == null ? java.util.concurrent.CompletableFuture.completedFuture(true) : bankModule.checkout(checkout);
    }

    public int paymentTaxBasisPoints() { return bankModule == null ? 0 : bankModule.paymentTaxBasisPoints(); }
    public void bankPaymentFeedback(Player player, com.shotzok.economy.bank.PaymentTax payment, String recipient) {
        if (bankModule != null) bankModule.paymentFeedback(player, payment, recipient);
    }

    public boolean hasShopInventoryTransfer(UUID playerId) {
        return moneyShopModule != null && moneyShopModule.inventoryBlocked(playerId);
    }

    public boolean hasShopPurchaseView(UUID playerId) {
        return moneyShopModule != null && moneyShopModule.isPurchaseView(playerId);
    }

    public boolean hasSellInventoryTransfer(UUID playerId) {
        return sellModule != null && sellModule.inventoryBlocked(playerId);
    }

    public boolean hasAuctionInventoryTransfer(UUID playerId) {
        return auctionModule != null && auctionModule.inventoryBlocked(playerId);
    }

    public void openMainMenu(org.bukkit.entity.Player player) {
        if (settingsModule != null) {
            settingsModule.openMainMenu(player);
        }
    }

    public void openShopHub(Player player) {
        if (moneyShopModule != null) {
            moneyShopModule.onCommand(player, "shop", new String[0]);
        }
    }

    public void openKeyShopFromShop(Player player) {
        if (keyShopModule != null) {
            keyShopModule.openFromShop(player);
        }
    }

    public boolean shouldUseDialog(Player player) {
        return settingsModule != null && settingsModule.shouldUseDialog(player);
    }

    /**
     * The shared Bedrock rule: Floodgate/Geyser plus the owner's configured
     * Bedrock name prefixes in settings.yml. Features that need a Bedrock
     * fallback ask here instead of probing on their own.
     */
    public boolean isBedrockClient(Player player) {
        return settingsModule != null
                ? settingsModule.isBedrock(player)
                : BedrockClients.isBedrock(player.getUniqueId());
    }

    public String scoreboardLine(Player player, String key, String value) {
        return settingsModule == null ? "" : settingsModule.scoreboardLine(player, key, value);
    }

    public String pinnedChallengeScoreboardLine(Player player) {
        return challengesModule == null ? "" : challengesModule.pinnedScoreboardLine(player);
    }

    public void openSellFromAuction(
            org.bukkit.entity.Player player,
            Runnable returnToAuction
    ) {
        if (sellModule != null) {
            sellModule.openFromAuction(player, returnToAuction);
        }
    }

    public boolean moneyReady() {
        return moneyModule != null
                && moneyModule.service()
                .map(service -> service.state() == MoneyServiceState.READY)
                .orElse(false);
    }

    public boolean discordOwnsDelivery(String type) { return discordModule != null && discordModule.ownsDelivery(type); }
    public boolean discordMaintenance() { return maintenanceModule != null && maintenanceModule.enabled(); }
    public void discordStatusChanged() { if (discordModule != null) discordModule.refreshStatus(); }
    public ShotzokReportsPlugin discordReports() { return reportsModule; }
    public com.shotzok.updatebook.ShotzokUpdateBookPlugin discordUpdateBook() { return updateBookModule; }
    /** The Mod Panel module (LiteBans bridge), or null before it is constructed. */
    public ShotzokModPanelPlugin modPanel() { return modPanelModule; }
    public com.shotzok.analytics.ShotzokAnalyticsModule discordAnalytics() { return analyticsModule; }
    /** Observational only: analytics must never turn a completed gameplay action into a failure. */
    public void analyticsAction(Player player, String action) {
        if (analyticsModule == null) return;
        try { analyticsModule.recordAction(player, action); }
        catch (RuntimeException failure) { getLogger().fine("Analytics action was not recorded: " + action); }
    }
    public ShotzokBankModule discordBank() { return bankModule; }
    public CompletableFuture<com.shotzok.economy.auction.AuctionPublicPage> discordAuctions(String query, int page, int size) {
        return auctionModule == null ? CompletableFuture.failedFuture(new IllegalStateException("unavailable"))
                : auctionModule.publicPage(query, page, size);
    }
    public boolean discordPlayerVisible(UUID id) {
        Player player = getServer().getPlayer(id);
        return player != null && (vanishModule == null || !vanishModule.isVanished(player));
    }
    public List<String> discordOnlineNames() {
        return getServer().getOnlinePlayers().stream().filter(player -> discordPlayerVisible(player.getUniqueId()))
                .map(Player::getName).sorted(String.CASE_INSENSITIVE_ORDER).toList();
    }
    public CompletableFuture<Map<String, String>> discordProfile(UUID id, java.util.concurrent.Executor io) {
        return profileModule.publicSnapshot(id, io);
    }
    public List<com.shotzok.advancementxp.gui.LeaderboardEntry> discordTop(String id) {
        return advancementXpModule.publicLeaderboard(id);
    }
    public Map<String, String> discordEvent() {
        return Map.of("event", eventsModule.activeEventName(), "phase", eventsModule.discordPhase(),
                "participants", Integer.toString(eventsModule.activeParticipantCount()));
    }

    public Optional<MoneyPresentationService> moneyPresentation() {
        return Optional.ofNullable(moneyPresentation);
    }

    /** RAM-only PlaceholderAPI path; never waits for or opens storage. */
    public String scoreboardMoneyLine(Player player) {
        if (player == null || moneyPresentation == null) {
            return "";
        }
        return moneyPresentation.cachedBalance(player.getUniqueId())
                .map(amount -> scoreboardLine(
                        player,
                        com.shotzok.settings.SettingsKeys.SCOREBOARD_MONEY,
                        SellValueFormatter.compact(amount, "$")))
                .orElse("");
    }

    public void refreshMoneyPresentation(UUID... players) {
        if (moneyPresentation == null) {
            return;
        }
        for (UUID player : players) {
            if (player != null) {
                moneyPresentation.refreshBalanceAfterMutation(player);
            }
        }
        moneyPresentation.refreshTopAfterMutation();
    }

    public Optional<MoneyRoutingReport> moneyRoutingReport() {
        return moneyModule == null ? Optional.empty() : Optional.of(moneyModule.routingReport());
    }

    /**
     * Durable, read-only completed-sell contract consumed only by the Phase 3
     * Challenge module. Generic Money mutations are deliberately absent.
     */
    public Optional<CompletedSellReceiptService> completedSellReceipts() {
        return moneyModule == null
                ? Optional.empty()
                : moneyModule.sellPersistence()
                .map(ReadOnlyCompletedSellReceiptService::new);
    }

    public String sellCurrencySymbol() {
        return sellModule == null ? "$" : sellModule.currencySymbol();
    }

    /**
     * The one Keys currency id: {@code keyshop.yml}'s {@code currency}, which is
     * the only id {@link #depositKeys} accepts. Reward paths paying "Keys"
     * read it here instead of hard-coding {@code "keys"}, so an owner who
     * renames the currency does not silently break every payout. Empty while
     * Keyshop is not loaded, which makes a deposit fail rather than guess.
     */
    public String keyCurrency() {
        return keyShopModule == null ? "" : keyShopModule.currency();
    }

    public boolean depositKeys(Player player, String currency, double amount) {
        return keyShopModule != null && keyShopModule.depositCurrency(player, currency, amount);
    }

    public void keyRewardFeedback(
            Player player,
            ConfiguredMessage message,
            java.util.Map<String, String> replacements
    ) {
        if (player == null || !player.isOnline()
                || !advancementFeedbackEnabled(player.getUniqueId())
                || message == null
                || !message.sendsPacket()) {
            return;
        }
        net.kyori.adventure.text.Component rendered =
                message.render(replacements);
        switch (message.delivery()) {
            case ACTION_BAR -> player.sendActionBar(rendered);
            case CHAT -> player.sendMessage(rendered);
            case DISABLED -> {
                // sendsPacket() already returns false for this case.
            }
        }
    }

    public long effectiveChallengeXp(Player player, long xp) {
        return xp;
    }

    public double advancementXpMultiplier(Player player) {
        return 1D;
    }

    private ChallengeXpAwardService challengeXpAwardService() {
        AdvancementXpPlugin awards = advancementXpModule;
        return new ChallengeXpAwardService() {
            @Override
            public long effectiveXp(Player player, long baseXp) {
                return awards.effectiveChallengeXp(player, baseXp);
            }

            @Override
            public CompletableFuture<ChallengeXpAwardResult> apply(
                    Player player,
                    ChallengeXpAwardRequest request
            ) {
                return awards.applyChallengeAward(player, request);
            }

            @Override
            public boolean matchesDurableProof(
                    Player player,
                    Optional<ChallengeXpAwardExpectation> expectation
            ) {
                return awards.matchesChallengeAwardProof(
                        player,
                        expectation);
            }

            @Override
            public CompletableFuture<Boolean> resetProgression(
                    UUID resetId,
                    UUID playerId
            ) {
                return awards.resetChallengeProgression(resetId, playerId);
            }

            @Override
            public void sendFeedback(
                    Player player,
                    ChallengeXpAwardResult result
            ) {
                awards.sendChallengeAwardFeedback(player, result);
            }
        };
    }

    /**
     * Asynchronous Keys deposit. {@link com.shotzok.keyshop.KeyDepositResult#UNKNOWN}
     * means the Keys may already be paid; callers must not retry it blindly.
     */
    public CompletableFuture<com.shotzok.keyshop.KeyDepositResult> depositKeys(
            UUID account, String currency, double amount) {
        return keyShopModule == null
                ? CompletableFuture.completedFuture(com.shotzok.keyshop.KeyDepositResult.REJECTED)
                : keyShopModule.depositCurrency(account, currency, amount);
    }

    public void manageTimedKeyRewardsExternally(boolean managedExternally) {
        if (keyShopModule != null) {
            keyShopModule.setTimedKeyRewardManagedExternally(managedExternally);
        }
    }

    public boolean withdrawKeys(Player player, String currency, double amount) {
        return keyShopModule != null && keyShopModule.withdrawCurrency(player, currency, amount);
    }

    public double keyBalance(Player player, String currency) {
        return keyShopModule == null ? 0D : keyShopModule.currencyBalance(player, currency);
    }

    public boolean keyCurrencyAvailable(String currency) {
        return keyShopModule != null && keyShopModule.currencyAvailable(currency);
    }

    public CompletableFuture<Void> resetPlayerData(
            UUID uuid,
            String scope
    ) {
        java.util.Objects.requireNonNull(uuid, "uuid");
        String normalized = scope == null ? "" : scope.toLowerCase(java.util.Locale.ROOT);
        boolean full = normalized.equals("all");
        CompletableFuture<Void> durableProgressionReset;
        if (full) {
            if (challengesModule == null) {
                return CompletableFuture.failedFuture(
                        new IllegalStateException(
                                "Challenge reset service is unavailable."));
            }
            if (challengesModule.disabledByConfig()) {
                /*
                 * A module the owner switched off must not veto the whole wipe.
                 * Its store is never opened while disabled, so there are no
                 * Challenge rows this call could reset even if it tried - the
                 * refusal was blocking homes, settings, vanish and the
                 * AdvancementXP reset for no reachable benefit. The one leg
                 * that still applies is run directly, and the skip is logged
                 * rather than passed off as a complete wipe.
                 */
                getLogger().warning(
                        "Full wipe for " + uuid + " is skipping the Challenge "
                                + "leg because Sell Challenges are disabled in "
                                + "challenges.yml. Challenge rows for this "
                                + "player are NOT cleared; re-run the wipe "
                                + "after enabling Challenges if that matters.");
                return resetAdvancementProgressionOnMain(uuid)
                        .thenCompose(ignored -> runPlayerResetOnMain(
                                uuid,
                                normalized));
            }
            durableProgressionReset =
                    challengesModule.resetPlayerAndProgression(uuid)
                            .thenCompose(challengeResult ->
                                    challengeResult != null
                                            && (challengeResult.status()
                                            == ChallengePhase3Status.APPLIED
                                            || challengeResult.status()
                                            == ChallengePhase3Status
                                            .ALREADY_APPLIED)
                                            ? CompletableFuture
                                            .completedFuture(null)
                                            : CompletableFuture.failedFuture(
                                            new IllegalStateException(
                                                    "Challenge/AdvancementXP "
                                                            + "reset was "
                                                            + "retained ["
                                                            + (challengeResult
                                                            == null
                                                            ? "NO_RESULT"
                                                            : challengeResult
                                                            .failureCode())
                                                            + "].")));
        } else if (normalized.equals("levels")) {
            durableProgressionReset =
                    resetAdvancementProgressionOnMain(uuid);
        } else {
            durableProgressionReset = CompletableFuture.completedFuture(null);
        }

        return durableProgressionReset
                .thenCompose(ignored -> runPlayerResetOnMain(
                        uuid,
                        normalized));
    }

    private CompletableFuture<Void> resetAdvancementProgressionOnMain(
            UUID uuid
    ) {
        CompletableFuture<Void> result = new CompletableFuture<>();
        Runnable reset = () -> advancementXpModule.resetProgression(uuid)
                .whenComplete((saved, failure) -> {
                    if (failure != null) {
                        result.completeExceptionally(failure);
                    } else if (!Boolean.TRUE.equals(saved)) {
                        result.completeExceptionally(new IOException(
                                "AdvancementXP reset did not become durable."));
                    } else {
                        result.complete(null);
                    }
                });
        if (Bukkit.isPrimaryThread()) {
            reset.run();
        } else {
            getServer().getScheduler().runTask(this, reset);
        }
        return result;
    }

    private CompletableFuture<Void> runPlayerResetOnMain(
            UUID uuid,
            String normalized
    ) {
        CompletableFuture<Void> result = new CompletableFuture<>();
        Runnable reset = () -> {
            try {
                if (normalized.equals("all")
                        || normalized.equals("homes")) {
                    homesModule.resetPlayerData(uuid);
                }
                if (normalized.equals("all")
                        || normalized.equals("settings")) {
                    settingsModule.resetPlayerData(uuid);
                }
                if (normalized.equals("all") && vanishModule != null) {
                    vanishModule.reset(uuid);
                }
                result.complete(null);
            } catch (Throwable failure) {
                result.completeExceptionally(failure);
            }
        };
        if (Bukkit.isPrimaryThread()) {
            reset.run();
        } else {
            getServer().getScheduler().runTask(this, reset);
        }
        return result;
    }

    private void registerCommands() {
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> {
            for (CoreCommands.Spec spec : CoreCommands.all()) {
                event.registrar().register(
                        spec.name(),
                        spec.description(),
                        spec.aliases(),
                        new CoreBasicCommand(spec.route()));
            }
        });
        getLifecycleManager().registerEventHandler(
                LifecycleEvents.COMMANDS.newHandler(event -> {
                    if (moneyModule != null) {
                        moneyModule.onCommandsRegistered(event.registrar());
                    }
                }).monitor());
    }

    private void enableItemWorthProjection() {
        com.shotzok.keyshop.expiry.KeyShopExpiryLineConfig expiryLine = expiryLineConfig();
        /*
         * Sell readiness gates only the worth line. The timed-gear countdown
         * has no dependency on the Sell catalogue or on Money - it just happens
         * to share this one PacketEvents listener - and gating it on them let
         * gear run out with no visible warning whenever /sell was down, while
         * destruction carried on regardless.
         */
        boolean sellReady = sellModule != null && sellModule.isCatalogueReady();
        boolean sellWorthWanted = sellReady && sellModule.worthProjection().enabled();
        /*
         * Only the outbound projection is optional. The same listener carries
         * the inbound creative-inventory security check, which must stay
         * registered whenever PacketEvents is present - including when the
         * owner has switched off both the worth line and the countdown.
         */
        boolean projectOutbound = sellWorthWanted || expiryLine.enabled();
        if (!getServer().getPluginManager().isPluginEnabled("packetevents")) {
            getLogger().warning(
                    "PacketEvents is unavailable; the Sell worth line and the timed-gear "
                            + "countdown cannot be drawn. Timed gear still expires and is "
                            + "still destroyed, so players will lose it without seeing a "
                            + "countdown. Server ItemStacks remain untouched.");
            return;
        }
        if (!projectOutbound) {
            getLogger().info(
                    "Packet-only item worth projection is disabled in sell.yml, and the "
                            + "timed-gear countdown is disabled in keyshop.yml; only the "
                            + "creative-inventory security check is registered.");
        } else if (!sellReady && expiryLine.enabled()) {
            getLogger().info(
                    "Sell is unavailable; packet projection is running for the timed-gear "
                            + "countdown only, and no worth lines will be drawn.");
        }
        try {
            Class<?> adapter = Class.forName(
                    "com.shotzok.economy.sell.projection.PacketItemWorthModule",
                    true,
                    getClassLoader());
            Object instance = adapter.getConstructor(
                            ShotzokCorePlugin.class,
                            ShotzokSellModule.class,
                            com.shotzok.economy.sell.SellPriceSnapshot.class,
                            String.class,
                            com.shotzok.keyshop.expiry.KeyShopExpiryLineConfig.class,
                            boolean.class)
                    .newInstance(
                            this,
                            sellReady ? sellModule : null,
                            sellReady ? sellModule.priceSnapshot() : null,
                            sellReady ? sellModule.currencySymbol() : "",
                            expiryLine,
                            projectOutbound);
            if (!(instance instanceof AutoCloseable closeable)) {
                throw new IllegalStateException("Packet worth adapter is not closeable.");
            }
            itemWorthProjection = closeable;
            getLogger().info(
                    "Packet-only global item worth projection enabled through PacketEvents.");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            getLogger().log(
                    java.util.logging.Level.SEVERE,
                    "Packet-only item worth projection failed closed; no server ItemStack was modified.",
                    exception);
        }
    }

    /**
     * Reports destroyed timed gear through the Keyshop message configuration.
     *
     * <p>Shared by the inventory listener, {@code /sell} and the Auction House
     * so every route a player can lose gear on explains it the same way.
     */
    public void notifyGearExpired(
            org.bukkit.entity.Player player,
            org.bukkit.inventory.ItemStack expired,
            com.shotzok.keyshop.expiry.ExpiredGearNotifier.Reason reason
    ) {
        if (keyShopModule != null) {
            keyShopModule.notifyGearExpired(player, expired, reason);
        }
    }

    /**
     * The configured countdown line, or a disabled one when Keyshop is not up.
     *
     * <p>A format the owner has broken falls back to the shipped default rather
     * than taking packet projection down with it; the substitution is reported
     * here because {@code KeyShopConfig} has no logger of its own.
     */
    private com.shotzok.keyshop.expiry.KeyShopExpiryLineConfig expiryLineConfig() {
        com.shotzok.keyshop.KeyShopConfig keyShopConfig = keyShopModule == null
                ? null
                : keyShopModule.config().orElse(null);
        if (keyShopConfig == null) {
            return com.shotzok.keyshop.expiry.KeyShopExpiryLineConfig.disabled();
        }
        com.shotzok.keyshop.expiry.KeyShopExpiryLineConfig resolved =
                keyShopConfig.expiryLine();
        if (!resolved.format().equals(keyShopConfig.expiryLineFormatConfigured())) {
            getLogger().warning(
                    "keyshop.yml timed-gear.expiry-line.format is invalid and was replaced "
                            + "with the default; it must contain "
                            + com.shotzok.keyshop.expiry.KeyShopExpiryLineConfig.TIME_PLACEHOLDER
                            + " and stay under 128 characters.");
        }
        return resolved;
    }

    private void disableItemWorthProjection() {
        AutoCloseable current = itemWorthProjection;
        itemWorthProjection = null;
        if (current == null) {
            return;
        }
        try {
            current.close();
        } catch (Exception | LinkageError exception) {
            getLogger().log(
                    java.util.logging.Level.SEVERE,
                    "Packet-only item worth projection did not close cleanly.",
                    exception);
        }
    }

    public void refreshSellDependentsAfterConfigReload() {
        if (!Bukkit.isPrimaryThread()) {
            throw new IllegalStateException(
                    "Sell-dependent presentation reload must run on the Paper main thread.");
        }
        if (closing || !isEnabled()) {
            return;
        }
        if (worthModule != null) {
            worthModule.sellCatalogueReloaded();
        }
        refreshItemWorthProjection();
    }

    /**
     * Rebuilds packet projection so a config change it captured at startup
     * actually takes effect.
     *
     * <p>Both the Sell worth line and the timed-gear countdown are read once,
     * when the packet module is constructed. Without this, editing
     * {@code timed-gear.expiry-line.format} and running {@code /keyshop reload}
     * changes nothing visible, which reads as the setting being broken.
     */
    public void refreshItemWorthProjection() {
        if (!Bukkit.isPrimaryThread()) {
            throw new IllegalStateException(
                    "Packet projection reload must run on the Paper main thread.");
        }
        if (closing || !isEnabled()) {
            return;
        }
        disableItemWorthProjection();
        enableItemWorthProjection();
    }

    private boolean purchaseNotificationCommand(CommandSender sender, String commandName, String[] args) {
        if (!sender.hasPermission(PURCHASE_NOTIFICATION_PERMISSION)) {
            sender.sendMessage(LEGACY.deserialize("&cYou do not have permission to use this command."));
            return true;
        }
        String targetName = args.length > 0 ? args[0] : sender instanceof Player player ? player.getName() : "";
        if (!PlayerNames.valid(targetName)) {
            sender.sendMessage(LEGACY.deserialize("&cUsage: /" + commandName.toLowerCase(Locale.ROOT) + " <player>"));
            return true;
        }
        String message = purchaseNotificationMessage(commandName);
        Player target = getServer().getPlayerExact(targetName);
        if (target == null) {
            queuePurchaseNotification(targetName, message);
            sender.sendMessage(LEGACY.deserialize("&aQueued purchase notification for &f" + targetName + "&a."));
            return true;
        }
        sendPurchaseNotification(target, message);
        return true;
    }

    @EventHandler
    public void onPlayerCommandPreprocess(PlayerCommandPreprocessEvent event) {
        String message = event.getMessage();
        if (message == null || message.length() <= 1 || message.charAt(0) != '/') {
            return;
        }
        int end = message.indexOf(' ');
        String root = end < 0 ? message.substring(1) : message.substring(1, end);
        String normalized = root.toLowerCase(Locale.ROOT);
        if (!ROUTED_COMMANDS.contains(normalized) || root.equals(normalized)) {
            return;
        }
        event.setMessage("/" + normalized + (end < 0 ? "" : message.substring(end)));
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        List<String> queued = purchaseNotifications.take(
                event.getPlayer().getUniqueId(), event.getPlayer().getName());
        if (queued.isEmpty()) {
            return;
        }
        Player player = event.getPlayer();
        getServer().getScheduler().runTaskLater(this, () -> {
            for (String message : queued) {
                if (player.isOnline()) {
                    sendPurchaseNotification(player, message);
                } else {
                    // Left within the delay: keep it for the next join.
                    purchaseNotifications.queue(player.getUniqueId(), player.getName(), message,
                            settingsInt("purchase-notifications.maximum-queued-per-player", 10));
                }
            }
        }, 40L);
    }

    private String purchaseNotificationMessage(String commandName) {
        boolean keys = commandName.equalsIgnoreCase("keyspurchased");
        String path = keys ? "purchase-notifications.keys-actionbar" : "purchase-notifications.rank-actionbar";
        String fallback = keys ? "&aKeys received!" : "&aRank received!";
        return settingsString(path, fallback);
    }

    private void sendPurchaseNotification(Player target, String message) {
        target.sendActionBar(LEGACY.deserialize(message));
        playPurchaseNotificationSound(target);
    }

    private void playPurchaseNotificationSound(Player target) {
        if (!settingsBoolean("purchase-notifications.sound.enabled", true)) {
            return;
        }
        String soundName = settingsString("purchase-notifications.sound.sound", "ENTITY_EXPERIENCE_ORB_PICKUP");
        try {
            Sound sound = com.shotzok.core.sound.ConfiguredSoundAdapter.byName(soundName);
            float volume = (float) settingsDouble("purchase-notifications.sound.volume", 0.7D);
            float pitch = (float) settingsDouble("purchase-notifications.sound.pitch", 1.35D);
            target.playSound(target.getLocation(), sound, volume, pitch);
        } catch (IllegalArgumentException ignored) {
        }
    }

    private void queuePurchaseNotification(String playerName, String message) {
        // UUID when the user cache knows the name (never a blocking lookup),
        // otherwise an escaped name key; see PurchaseNotificationQueue.
        org.bukkit.OfflinePlayer cached = getServer().getOfflinePlayerIfCached(playerName);
        purchaseNotifications.queue(
                cached == null ? null : cached.getUniqueId(),
                playerName,
                message,
                settingsInt("purchase-notifications.maximum-queued-per-player", 10));
    }

    private String settingsString(String path, String fallback) {
        File file = new File(getDataFolder(), "settings.yml");
        if (!file.isFile()) {
            return fallback;
        }
        Object value = YamlConfiguration.loadConfiguration(file).get(path);
        return value instanceof String string ? string : fallback;
    }

    private boolean settingsBoolean(String path, boolean fallback) {
        File file = new File(getDataFolder(), "settings.yml");
        if (!file.isFile()) {
            return fallback;
        }
        return YamlConfiguration.loadConfiguration(file).getBoolean(path, fallback);
    }

    private double settingsDouble(String path, double fallback) {
        File file = new File(getDataFolder(), "settings.yml");
        if (!file.isFile()) {
            return fallback;
        }
        return YamlConfiguration.loadConfiguration(file).getDouble(path, fallback);
    }

    private int settingsInt(String path, int fallback) {
        File file = new File(getDataFolder(), "settings.yml");
        if (!file.isFile()) {
            return fallback;
        }
        return YamlConfiguration.loadConfiguration(file).getInt(path, fallback);
    }

    /**
     * Online names only. These staff commands need a live target, and the
     * vanish module filters the result so vanished staff stay hidden.
     */
    private List<String> onlinePlayerSuggestions(CommandSender sender, String[] args) {
        String prefix = args.length == 0
                ? ""
                : args[0].toLowerCase(Locale.ROOT);
        List<String> names = new ArrayList<>();
        for (Player online : getServer().getOnlinePlayers()) {
            if (online.getName().toLowerCase(Locale.ROOT).startsWith(prefix)) {
                names.add(online.getName());
            }
        }
        return names;
    }

    private final class CoreBasicCommand implements BasicCommand {
        private final String name;
        private final Command command;

        private CoreBasicCommand(String name) {
            this.name = name;
            this.command = new RoutedCommand(name);
        }

        @Override
        public void execute(CommandSourceStack source, String[] args) {
            ShotzokCorePlugin.this.onCommand(source.getSender(), command, name, args);
        }

        @Override
        public Collection<String> suggest(CommandSourceStack source, String[] args) {
            Collection<String> suggestions = ShotzokCorePlugin.this.onTabComplete(
                    source.getSender(), command, name, CommandSuggestionArguments.normalize(args));
            return vanishModule == null ? suggestions : vanishModule.filterSuggestions(suggestions);
        }
    }

    private static final class RoutedCommand extends Command {
        private RoutedCommand(String name) {
            super(name);
        }

        @Override
        public boolean execute(CommandSender sender, String commandLabel, String[] args) {
            return true;
        }
    }
}
