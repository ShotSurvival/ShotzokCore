package com.shotzok.analytics;

import com.shotzok.core.OwnerConfigLoader;
import com.shotzok.core.OwnerConfigProfile;
import com.shotzok.core.PlayerNames;
import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.message.ConfiguredMessageDispatcher;
import com.shotzok.core.text.ConfigText;
import com.shotzok.economy.money.MoneyAnalyticsService;
import com.shotzok.reports.SubmissionCooldown;
import com.shotzok.updatebook.ShotzokUpdateBookPlugin;
import com.shotzok.updatebook.UpdateReview;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.scheduler.BukkitTask;
import java.util.UUID;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import com.shotzok.economy.sell.CompletedSellEvent;

/**
 * Staff-only analytics: records sessions, online counts and feature use into
 * {@code data/analytics/analytics.db} and builds reports for {@code /analytics}
 * and the Discord bot.
 *
 * <p>The main thread only counts and enqueues: joins, quits and one tick per
 * minute are handed to the store's single writer and never wait for it. A
 * failing database disables analytics alone; nothing else in ShotzokCore
 * depends on it.
 */
public final class ShotzokAnalyticsModule implements Listener {
    public static final String VIEW_PERMISSION = "shotzokcore.analytics.view";
    public static final String ADMIN_PERMISSION = "shotzokcore.analytics.admin";
    /** Staff who can vanish also see vanished staff online in a player lookup. */
    static final String VANISH_SEE_PERMISSION = "shotzokcore.vanish.use";
    private static final long TICK_PERIOD = 1_200L;
    private static final long DAY_MILLIS = 86_400_000L;
    private static final int MAX_PENDING_USES = 10_000;
    private static final Duration SUMMARY_TIMEOUT = Duration.ofSeconds(30);
    /** Infrastructure text for when analytics.yml never loaded, so no configured copy exists. */
    private static final Component UNAVAILABLE = Component.text(
            "Analytics is unavailable: analytics.yml failed to load.", NamedTextColor.RED);

    private final ShotzokCorePlugin plugin;
    private final OwnerConfigLoader configLoader;
    private final Supplier<Optional<MoneyAnalyticsService>> money;
    private final Supplier<ShotzokUpdateBookPlugin> updateBook;
    private final Clock clock = Clock.systemUTC();
    private final Map<AnalyticsStore.FeatureHour, Long> pendingUses = new HashMap<>();
    private final SubmissionCooldown cooldown = new SubmissionCooldown();
    private final Set<String> busy = new HashSet<>();
    private volatile AnalyticsSettings settings;
    private volatile boolean active;
    private volatile boolean closing;
    private AnalyticsStore store;
    private AnalyticsReportBuilder builder;
    private BukkitTask tick;
    private LocalDate prunedOn;
    private LocalDate supplyRecordedOn;
    private boolean supplyInFlight;
    private final Map<UUID, Long> lastActivity = new HashMap<>();
    private long lastLagMs;
    private int exits;
    private int lagExits;
    /** Last minute whose p95 ping reached dashboard.high-ping-ms; exits within 2 minutes after it count. */
    private long lastHighPingMs;
    private int pingExits;
    private String recordedEdition;
    private boolean markerInFlight;
    private boolean excludeStaff;
    private AnalyticsMenu menu;
    private final java.util.concurrent.atomic.AtomicLong nextAlertCheck = new java.util.concurrent.atomic.AtomicLong();

    public ShotzokAnalyticsModule(
            ShotzokCorePlugin plugin,
            Supplier<Optional<MoneyAnalyticsService>> money,
            Supplier<ShotzokUpdateBookPlugin> updateBook
    ) {
        this.plugin = plugin;
        this.configLoader = new OwnerConfigLoader(plugin, OwnerConfigProfile.ANALYTICS);
        this.money = money;
        this.updateBook = updateBook;
    }

    public void onEnable() {
        initializeConfig();
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        AnalyticsSettings current = settings;
        if (current == null) {
            return;
        }
        if (!current.enabled()) {
            plugin.getLogger().info("Analytics is disabled in analytics.yml; nothing is recorded.");
            return;
        }
        excludeStaff = current.dashboard().excludeStaff();
        menu = new AnalyticsMenu(plugin, this);
        plugin.getServer().getPluginManager().registerEvents(menu, plugin);
        Path database = plugin.getDataFolder().toPath().resolve("data").resolve("analytics")
                .resolve("analytics.db");
        store = new AnalyticsStore(database, clock, plugin.getLogger(),
                AnalyticsStore.DEFAULT_QUEUE_CAPACITY);
        builder = new AnalyticsReportBuilder(store, money, this::reviews, this::edition, clock);
        store.start().whenComplete((result, failure) -> onMain(() -> started(result, failure)));
    }

    public void onDisable() {
        closing = true;
        if (tick != null) {
            tick.cancel();
            tick = null;
        }
        boolean wasActive = active;
        active = false;
        if (store == null) {
            return;
        }
        if (wasActive) {
            long now = clock.millis();
            if (!pendingUses.isEmpty()) {
                store.minuteTick(now, null, pendingUses);
                pendingUses.clear();
            }
            store.closeAllOpen(now);
        }
        store.close(Duration.ofSeconds(5));
        busy.clear();
        cooldown.clear();
        lastActivity.clear();
        if (menu != null) menu.closeAll();
    }

    private void started(AnalyticsStore.StartResult result, Throwable failure) {
        if (closing) {
            return;
        }
        if (failure != null) {
            Throwable cause = failure.getCause() != null ? failure.getCause() : failure;
            plugin.getLogger().log(Level.SEVERE, "Analytics storage could not start; analytics is "
                    + "disabled until the next restart. The rest of ShotzokCore is unaffected: "
                    + cause.getMessage(), cause);
            return;
        }
        active = true;
        if (result.backup() != null) {
            plugin.getLogger().info("Backed up analytics.db before its schema upgrade: "
                    + result.backup().getFileName());
        }
        if (result.recoveredSessions() > 0) {
            plugin.getLogger().info("Closed " + result.recoveredSessions() + " analytics session(s) "
                    + "left open by an unclean stop at the last heartbeat.");
        }
        long now = clock.millis();
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            store.sessionOpened(player.getUniqueId(), player.getName(), now, false, staff(player));
            lastActivity.put(player.getUniqueId(), now);
        }
        tick = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, TICK_PERIOD, TICK_PERIOD);
        housekeeping(now);
    }

    // ------------------------------------------------------------------ events

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        if (!active) {
            return;
        }
        Player player = event.getPlayer();
        store.sessionOpened(player.getUniqueId(), player.getName(), clock.millis(),
                !player.hasPlayedBefore(), staff(player));
        lastActivity.put(player.getUniqueId(), clock.millis());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        if (active) {
            store.sessionClosed(event.getPlayer().getUniqueId(), clock.millis());
            if (!excludeStaff || !staff(event.getPlayer())) {
                exits++;
                if (clock.millis() - lastLagMs <= 120_000L) lagExits++;
                if (clock.millis() - lastHighPingMs <= 120_000L) pingExits++;
            }
        }
        lastActivity.remove(event.getPlayer().getUniqueId());
    }

    /**
     * Counts a feature use after every other plugin decided. A command another
     * plugin cancelled (CommandWhitelist, a freeze, an event restriction) is
     * deliberately not counted: it was attempted, not used.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        touch(event.getPlayer());
        AnalyticsSettings current = settings;
        if (!active || current == null || !current.featureUsageEnabled() || event.isCancelled()) {
            return;
        }
        current.features().featureFor(event.getMessage()).ifPresent(feature -> {
            recordAction(event.getPlayer(), feature + "-command");
            if (pendingUses.size() >= MAX_PENDING_USES) {
                return;
            }
            pendingUses.merge(new AnalyticsStore.FeatureHour(
                    AnalyticsStore.hourStart(clock.millis()), feature), 1L, Long::sum);
        });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (event.hasChangedPosition() || event.hasChangedOrientation()) touch(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onInteract(PlayerInteractEvent event) { touch(event.getPlayer()); }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onInventoryClick(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player player) touch(player);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventoryOpen(InventoryOpenEvent event) {
        if (!(event.getPlayer() instanceof Player player)) return;
        var holder = event.getInventory().getHolder(false);
        if (holder instanceof com.shotzok.economy.sell.SellInventoryHolder) recordAction(player, "sell-opened");
        else if (holder instanceof com.shotzok.homes.HomeMenuHolder) recordAction(player, "homes-opened");
        else if (holder instanceof com.shotzok.keyshop.KeyShopHolder) recordAction(player, "keyshop-opened");
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onSell(CompletedSellEvent event) {
        if (!available()) return;
        var receipt = event.receipt();
        Player player = plugin.getServer().getPlayer(receipt.playerId());
        store.action(receipt.playerId(), "sell-completed", "sell:" + receipt.receiptId(),
                receipt.completedAt().toEpochMilli(), player != null && staff(player));
    }

    /** Called only after a module confirms the named action; unavailable analytics never blocks gameplay. */
    public void recordAction(Player player, String action) {
        if (!available()) return;
        store.action(player.getUniqueId(), action, UUID.randomUUID().toString(), clock.millis(), staff(player));
    }

    private void touch(Player player) {
        if (active) lastActivity.put(player.getUniqueId(), clock.millis());
    }

    private boolean staff(Player player) {
        return player.isOp() || (settings != null && player.hasPermission(settings.dashboard().staffPermission()));
    }

    private void tick() {
        AnalyticsSettings current = settings;
        if (!active || current == null) {
            return;
        }
        long now = clock.millis();
        int online = 0;
        int activePlayers = 0, idlePlayers = 0, staffPlayers = 0, fresh = 0, returning = 0;
        long today = Instant.ofEpochMilli(now).atZone(current.zone()).toLocalDate().atStartOfDay(current.zone()).toInstant().toEpochMilli();
        var players = plugin.getServer().getOnlinePlayers();
        int[] pings = new int[players.size()];
        int pinged = 0;
        for (Player player : players) {
            if (!current.excludeVanishedFromOnline() || !plugin.isVanished(player)) {
                boolean isStaff = staff(player);
                if (isStaff) staffPlayers++;
                online++; // Legacy hourly samples always keep the all-player population.
                if (excludeStaff && isStaff) continue;
                if (now - lastActivity.getOrDefault(player.getUniqueId(), now) >= current.dashboard().idleSeconds() * 1000L) idlePlayers++;
                else activePlayers++;
                if (!player.hasPlayedBefore() || player.getFirstPlayed() >= today) fresh++; else returning++;
                // Same population as active/idle; invalid values are filtered in PingSample.
                if (pinged < pings.length) pings[pinged++] = player.getPing();
            }
        }
        double mspt = plugin.getServer().getAverageTickTime();
        boolean lag = mspt >= current.dashboard().lagMspt();
        if (lag) lastLagMs = now;
        PingSample ping = PingSample.of(java.util.Arrays.copyOf(pings, pinged), current.dashboard().highPingMs());
        if (ping.high()) lastHighPingMs = now;
        if (store.sample(now, activePlayers, idlePlayers, staffPlayers, fresh, returning, mspt, lag, exits, lagExits, excludeStaff,
                ping, pingExits)) {
            exits = 0; lagExits = 0; pingExits = 0;
        }
        String edition = edition();
        if (edition != null && !edition.isBlank() && !edition.equals(recordedEdition) && !markerInFlight) {
            markerInFlight = true;
            String label = edition.substring(0, Math.min(80, edition.length()));
            String markerKey = "edition:" + UUID.nameUUIDFromBytes(edition.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            store.marker(markerKey, label, now).whenComplete((ignored, failure) -> onMain(() -> {
                markerInFlight = false;
                if (failure == null) recordedEdition = edition;
            }));
        }
        Map<AnalyticsStore.FeatureHour, Long> uses = Map.copyOf(pendingUses);
        pendingUses.clear();
        if (!store.minuteTick(now, online, uses)) {
            // Queue full: keep the counts for the next minute rather than losing them.
            uses.forEach((key, count) -> pendingUses.merge(key, count, Long::sum));
        }
        housekeeping(now);
    }

    /** Once per local day: prune old rows and capture the day's Money supply. */
    private void housekeeping(long now) {
        AnalyticsSettings current = settings;
        LocalDate today = Instant.ofEpochMilli(now).atZone(current.zone()).toLocalDate();
        if (!today.equals(prunedOn)) {
            prunedOn = today;
            store.prune(now - current.sessionsRetentionDays() * DAY_MILLIS,
                            now - current.aggregatesRetentionDays() * DAY_MILLIS)
                    .whenComplete((removed, failure) -> {
                        if (failure != null) {
                            plugin.getLogger().warning("Analytics could not delete old data: "
                                    + failure.getMessage());
                        }
                    });
        }
        if (today.equals(supplyRecordedOn) || supplyInFlight) {
            return;
        }
        Optional<MoneyAnalyticsService> ledger = money.get();
        if (ledger.isEmpty()) {
            return;
        }
        supplyInFlight = true;
        ledger.get().playerMoneySupplyCents()
                .thenCompose(cents -> store.recordMoneySupply(today, now, cents))
                .whenComplete((ignored, failure) -> onMain(() -> {
                    supplyInFlight = false;
                    if (failure == null) {
                        supplyRecordedOn = today;
                    }
                }));
    }

    // ---------------------------------------------------------------- commands

    public boolean onCommand(CommandSender sender, String[] args) {
        String sub = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("reload")) {
            return reload(sender);
        }
        AnalyticsSettings current = settings;
        if (current == null) {
            sender.sendMessage(UNAVAILABLE);
            return true;
        }
        if (!sender.hasPermission(VIEW_PERMISSION)) {
            message(sender, current, "no-permission", Map.of());
            return true;
        }
        if (sub.equals("player")) {
            return playerCommand(sender, current, args);
        }
        if (sub.equals("mark")) return mark(sender, current, args);
        boolean chat = sub.equals("chat");
        String choice = chat ? (args.length > 1 ? args[1] : AnalyticsPeriod.DEFAULT_CHOICE)
                : sub.isEmpty() ? AnalyticsPeriod.DEFAULT_CHOICE : sub;
        String page = !chat && args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "overview";
        Optional<AnalyticsPeriod> period = args.length > 2 || !AnalyticsDashboardSettings.PAGES.contains(page) ? Optional.empty()
                : AnalyticsPeriod.forChoice(choice,
                        clock.instant(), current.zone());
        if (period.isEmpty()) {
            sender.sendMessage(ConfigText.parse(current.dashboard().text("usage")));
            return true;
        }
        if (!current.enabled()) {
            message(sender, current, "disabled", Map.of());
            return true;
        }
        if (!available()) {
            message(sender, current, "unavailable", Map.of());
            return true;
        }
        String key = sender instanceof Player player ? player.getUniqueId().toString() : sender.getName();
        if (sender instanceof Player player) {
            long remaining = cooldown.remainingSeconds(player.getUniqueId(), clock.millis());
            if (remaining > 0L) {
                message(sender, current, "cooldown", Map.of("seconds", Long.toString(remaining)));
                return true;
            }
        }
        if (!busy.add(key)) {
            message(sender, current, "cooldown", Map.of("seconds", "1"));
            return true;
        }
        if (sender instanceof Player player) {
            cooldown.start(player.getUniqueId(), clock.millis(), current.commandCooldownSeconds());
        }
        message(sender, current, "loading", Map.of());
        var origin = sender instanceof Player player ? player.getOpenInventory().getTopInventory() : null;
        builder.build(period.get(), current)
                .orTimeout(SUMMARY_TIMEOUT.toSeconds(), TimeUnit.SECONDS)
                .whenComplete((report, failure) -> onMain(() -> {
                    busy.remove(key);
                    if (sender instanceof Player player && !player.isOnline()) {
                        return;
                    }
                    AnalyticsSettings latest = settings == null ? current : settings;
                    if (!sender.hasPermission(VIEW_PERMISSION) || !available()) return;
                    if (failure != null) {
                        plugin.getLogger().log(Level.WARNING, "Could not build the analytics summary.",
                                failure);
                        message(sender, latest, "failed", Map.of());
                        return;
                    }
                    if (!chat && latest.dashboard().enabled()) {
                        if (sender instanceof Player player) {
                            if (origin != null && origin.getHolder(false) instanceof AnalyticsMenu.Holder
                                    && player.getOpenInventory().getTopInventory() != origin) return;
                            menu.show(player, report, page);
                        } else {
                            var values = AnalyticsDashboardFormat.values(report, latest);
                            for (var field : latest.dashboard().pages().get(page).fields()) {
                                sender.sendMessage(Component.text(AnalyticsFormat.fill(field.name(), values)));
                                sender.sendMessage(Component.text(AnalyticsFormat.fill(field.value(), values)));
                            }
                        }
                    } else {
                        for (Component line : summary(report, latest)) sender.sendMessage(line);
                    }
                }));
        return true;
    }

    private boolean mark(CommandSender sender, AnalyticsSettings current, String[] args) {
        if (!sender.hasPermission(ADMIN_PERMISSION)) { message(sender, current, "no-permission", Map.of()); return true; }
        String label = String.join(" ", java.util.Arrays.copyOfRange(args, Math.min(1, args.length), args.length)).strip();
        if (label.isEmpty() || label.length() > 80 || label.chars().anyMatch(Character::isISOControl)) {
            sender.sendMessage(ConfigText.parse(current.dashboard().text("marker-usage"))); return true;
        }
        if (!available()) { message(sender, current, "unavailable", Map.of()); return true; }
        store.marker("manual:" + UUID.randomUUID(), label, clock.millis()).whenComplete((ignored, failure) -> onMain(() -> {
            if (failure != null) message(sender, current, "failed", Map.of());
            else sender.sendMessage(ConfigText.parse(current.dashboard().text("marker-saved"), Map.of("label", label)));
        }));
        return true;
    }

    /** {@code /analytics player <name>}: same checks, cooldown and busy guard as a summary. */
    private boolean playerCommand(CommandSender sender, AnalyticsSettings current, String[] args) {
        if (args.length != 2) {
            message(sender, current, "usage", Map.of());
            return true;
        }
        if (!current.enabled()) {
            message(sender, current, "disabled", Map.of());
            return true;
        }
        if (!available()) {
            message(sender, current, "unavailable", Map.of());
            return true;
        }
        String key = sender instanceof Player player ? player.getUniqueId().toString() : sender.getName();
        if (sender instanceof Player player) {
            long remaining = cooldown.remainingSeconds(player.getUniqueId(), clock.millis());
            if (remaining > 0L) {
                message(sender, current, "cooldown", Map.of("seconds", Long.toString(remaining)));
                return true;
            }
            cooldown.start(player.getUniqueId(), clock.millis(), current.commandCooldownSeconds());
        }
        if (!busy.add(key)) {
            message(sender, current, "cooldown", Map.of("seconds", "1"));
            return true;
        }
        boolean seesVanished = sender.hasPermission(ADMIN_PERMISSION) || sender.hasPermission(VANISH_SEE_PERMISSION);
        playerLookup(args[1], seesVanished)
                .orTimeout(SUMMARY_TIMEOUT.toSeconds(), TimeUnit.SECONDS)
                .whenComplete((summary, failure) -> onMain(() -> {
                    busy.remove(key);
                    if (sender instanceof Player player && !player.isOnline()) {
                        return;
                    }
                    AnalyticsSettings latest = settings == null ? current : settings;
                    if (failure != null) {
                        plugin.getLogger().log(Level.WARNING, "Could not look up player analytics.", failure);
                        message(sender, latest, "failed", Map.of());
                    } else if (summary.isEmpty()) {
                        message(sender, latest, "player-not-found", Map.of());
                    } else {
                        Map<String, String> values = AnalyticsFormat.playerValues(summary.get(), latest, latest.zone());
                        for (String line : latest.playerLookup().chatLines()) {
                            if (!line.isBlank()) {
                                sender.sendMessage(ConfigText.parse(line, values));
                            }
                        }
                    }
                }));
        return true;
    }

    /**
     * One player's kept activity. The name must pass {@link PlayerNames#valid};
     * the server's cached name-to-UUID lookup is tried first (never a Mojang
     * request), then the last known name in the analytics database. When
     * {@code seesVanished} is false, a vanished player is not shown online and
     * their current session is left out.
     */
    public CompletableFuture<Optional<PlayerSummary>> playerLookup(String name, boolean seesVanished) {
        if (!available()) {
            return CompletableFuture.failedFuture(new IllegalStateException("unavailable"));
        }
        if (name == null || !PlayerNames.valid(name)) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        return onMainFuture(() -> {
            OfflinePlayer cached = plugin.getServer().getOfflinePlayerIfCached(name);
            return cached == null ? null : cached.getUniqueId();
        }).thenCompose(known -> store.playerStats(known, name, clock.millis()))
                .thenCompose(stats -> stats.isEmpty()
                        ? CompletableFuture.completedFuture(Optional.<PlayerSummary>empty())
                        : onMainFuture(() -> Optional.of(summarize(stats.get(), seesVanished, clock.millis()))));
    }

    /** Main thread: applies the vanish rule to the stored activity. */
    private PlayerSummary summarize(AnalyticsStore.PlayerStats stats, boolean seesVanished, long now) {
        Player online = plugin.getServer().getPlayer(stats.player());
        boolean visible = online != null && (seesVanished || !plugin.isVanished(online));
        return PlayerSummary.of(stats, visible, now);
    }

    public List<String> onTabComplete(CommandSender sender, String[] args) {
        if (args.length == 2 && AnalyticsPeriod.CHOICES.contains(args[0]) && sender.hasPermission(VIEW_PERMISSION))
            return AnalyticsDashboardSettings.PAGES.stream().filter(p -> p.startsWith(args[1].toLowerCase(Locale.ROOT))).toList();
        if (args.length == 2 && args[0].equalsIgnoreCase("chat") && sender.hasPermission(VIEW_PERMISSION))
            return AnalyticsPeriod.CHOICES.stream().filter(p -> p.startsWith(args[1].toLowerCase(Locale.ROOT))).toList();
        if (args.length == 2 && args[0].equalsIgnoreCase("player") && sender.hasPermission(VIEW_PERMISSION)) {
            String prefix = args[1].toLowerCase(Locale.ROOT);
            return plugin.getServer().getOnlinePlayers().stream()
                    .filter(player -> !plugin.isVanished(player) || sender.hasPermission(ADMIN_PERMISSION)
                            || sender.hasPermission(VANISH_SEE_PERMISSION))
                    .map(Player::getName)
                    .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(prefix))
                    .toList();
        }
        if (args.length != 1) {
            return List.of();
        }
        List<String> options = new ArrayList<>();
        if (sender.hasPermission(VIEW_PERMISSION)) {
            options.addAll(AnalyticsPeriod.CHOICES);
            options.add("player");
            options.add("chat");
        }
        if (sender.hasPermission(ADMIN_PERMISSION)) {
            options.add("reload");
            options.add("mark");
        }
        String prefix = args[0].toLowerCase(Locale.ROOT);
        return options.stream().filter(option -> option.startsWith(prefix)).toList();
    }

    /** The configured chat lines with every placeholder inserted literally; blank lines are skipped. */
    static List<Component> summary(AnalyticsReport report, AnalyticsSettings settings) {
        Map<String, String> values = AnalyticsFormat.values(report, settings);
        List<Component> lines = new ArrayList<>();
        for (String line : settings.chat().lines()) {
            if (!line.isBlank()) {
                lines.add(ConfigText.parse(line, values));
            }
        }
        return lines;
    }

    private boolean reload(CommandSender sender) {
        AnalyticsSettings previous = settings;
        if (!sender.hasPermission(ADMIN_PERMISSION)) {
            if (previous == null) {
                sender.sendMessage(UNAVAILABLE);
            } else {
                message(sender, previous, "no-permission", Map.of());
            }
            return true;
        }
        OwnerConfigLoader.ReloadResult<AnalyticsSettings> result =
                configLoader.reloadValidated(candidate -> {
                    var decoded = AnalyticsSettings.decode(candidate);
                    if (active && decoded.dashboard().excludeStaff() != excludeStaff)
                        throw new IOException("dashboard.exclude-staff changes require a restart");
                    return decoded;
                });
        if (!result.accepted()) {
            if (previous == null) {
                sender.sendMessage(UNAVAILABLE);
            } else {
                message(sender, previous, "reload-failed", Map.of());
            }
            return true;
        }
        settings = result.value();
        if (menu != null) menu.closeAll();
        logConfigMutation();
        if (previous != null && previous.enabled() != settings.enabled()) {
            plugin.getLogger().info("analytics.yml enabled changed; it takes effect after a restart.");
        }
        message(sender, settings, "reloaded", Map.of());
        return true;
    }

    // ------------------------------------------------------------- Discord API

    /** True while recording works and analytics.yml is enabled. */
    public boolean available() {
        AnalyticsSettings current = settings;
        return active && current != null && current.enabled();
    }

    /** The last accepted analytics.yml, or null when it never loaded. */
    public AnalyticsSettings settings() {
        return settings;
    }

    /** Automatic reports that should be posted now. Cheap: no database access. */
    public List<ReportSchedule.Due> dueReports(Instant now) {
        AnalyticsSettings current = settings;
        if (!available() || current == null) {
            return List.of();
        }
        return ReportSchedule.due(current, now, store.lastSentReports(), store.collectingSince());
    }

    public CompletableFuture<AnalyticsReport> report(AnalyticsPeriod period) {
        AnalyticsSettings current = settings;
        if (!available() || current == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("unavailable"));
        }
        return builder.build(period, current);
    }

    /** Only the Discord delivery worker polls this; a saved revision changes after confirmed delivery. */
    public CompletableFuture<List<AnalyticsAlerts.Notice>> dueAlerts(Instant now) {
        AnalyticsSettings current = settings;
        long expected = nextAlertCheck.get();
        if (!available() || current == null || !current.dashboard().alerts().enabled() || now.toEpochMilli() < expected
                || !nextAlertCheck.compareAndSet(expected, now.toEpochMilli() + current.dashboard().alerts().intervalMinutes() * 60_000L))
            return CompletableFuture.completedFuture(List.of());
        var end = now.atZone(current.zone());
        var start = end.minusHours(24);
        var period = new AnalyticsPeriod(AnalyticsPeriod.Kind.TODAY, "alerts", start, end,
                start.minusWeeks(1), end.minusWeeks(1), true);
        return report(period).thenCombine(store.alertStates(), (report, sent) ->
                AnalyticsAlerts.notices(AnalyticsAlerts.evaluate(report, current), sent, now,
                        current.dashboard().alerts().cooldownMinutes() * 60_000L));
    }

    public CompletableFuture<Void> markAlertSent(AnalyticsAlerts.Notice notice) {
        return store.alertSent(notice.key(), notice.active(), notice.revision(), notice.evaluatedAt().toEpochMilli());
    }

    /** A command choice (today, yesterday, 7d, 30d) at {@code now}. */
    public Optional<AnalyticsPeriod> commandPeriod(String choice, Instant now) {
        AnalyticsSettings current = settings;
        return current == null ? Optional.empty() : AnalyticsPeriod.forChoice(choice, now, current.zone());
    }

    /** Called after Discord confirmed the post, so a restart never sends it again. */
    public CompletableFuture<Void> markSent(ReportSchedule.Due due) {
        if (store == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("unavailable"));
        }
        return store.markReportSent(due.kind(), due.key(), clock.millis());
    }

    // ----------------------------------------------------------------- helpers

    private List<UpdateReview> reviews() {
        ShotzokUpdateBookPlugin book = updateBook.get();
        return book == null ? List.of() : book.reviews();
    }

    private String edition() {
        ShotzokUpdateBookPlugin book = updateBook.get();
        return book == null ? null : book.currentEdition();
    }

    private <T> CompletableFuture<T> onMainFuture(Supplier<T> work) {
        CompletableFuture<T> future = new CompletableFuture<>();
        Runnable task = () -> {
            try {
                future.complete(work.get());
            } catch (RuntimeException failure) {
                future.completeExceptionally(failure);
            }
        };
        try {
            if (plugin.getServer().isPrimaryThread()) {
                task.run();
            } else {
                plugin.getServer().getScheduler().runTask(plugin, task);
            }
        } catch (RuntimeException disabled) {
            future.completeExceptionally(new IllegalStateException("unavailable", disabled));
        }
        return future.orTimeout(10, TimeUnit.SECONDS);
    }

    private void onMain(Runnable task) {
        if (closing) {
            return;
        }
        try {
            if (plugin.getServer().isPrimaryThread()) {
                task.run();
            } else {
                plugin.getServer().getScheduler().runTask(plugin, task);
            }
        } catch (RuntimeException disabled) {
            // The plugin is shutting down; the result is no longer needed.
        }
    }

    private static void message(CommandSender sender, AnalyticsSettings current, String key,
                                Map<String, String> values) {
        ConfiguredMessageDispatcher.send(sender, current.message(key), values);
    }

    private void initializeConfig() {
        try {
            settings = configLoader.loadInitialValidated(AnalyticsSettings::decode);
            logConfigMutation();
        } catch (IOException exception) {
            // Optional staff feature: a bad file must never stop the server from starting.
            settings = null;
            plugin.getLogger().severe("analytics.yml is invalid; analytics is disabled until it is "
                    + "fixed and the server restarts: " + exception.getMessage());
        }
    }

    private void logConfigMutation() {
        if (configLoader.lastLoadMutated()) {
            plugin.getLogger().info("Updated analytics.yml with missing default options.");
        }
    }
}
