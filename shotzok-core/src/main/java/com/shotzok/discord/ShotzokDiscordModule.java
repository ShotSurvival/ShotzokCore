package com.shotzok.discord;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.PlayerNames;
import com.shotzok.core.text.ConfigText;
import com.shotzok.economy.bank.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import net.dv8tion.jda.api.*;
import net.dv8tion.jda.api.entities.*;
import net.dv8tion.jda.api.entities.channel.middleman.StandardGuildMessageChannel;
import net.dv8tion.jda.api.events.session.ReadyEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.requests.ErrorResponse;
import net.dv8tion.jda.api.exceptions.ErrorResponseException;
import net.luckperms.api.LuckPerms;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.server.ServerCommandEvent;
import org.bukkit.event.server.ServerLoadEvent;

/** A single-server module. Discord failures never become failures of the economy or report submission. */
public final class ShotzokDiscordModule implements Listener {
    final ShotzokCorePlugin plugin;
    final DiscordStore store = new DiscordStore();
    final DiscordInteractions interactions = new DiscordInteractions();
    final ThreadPoolExecutor io = new ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(128), task -> { Thread t = new Thread(task, "Shotzok-Discord"); t.setDaemon(true); return t; });
    final Map<UUID, CachedProfile> profiles = new ConcurrentHashMap<>();
    final AtomicBoolean synchronizing = new AtomicBoolean();
    final DiscordRoleSync roleSync = new DiscordRoleSync(this);
    final DiscordAlerts alerts = new DiscordAlerts(this);
    volatile DiscordConfig config;
    volatile DiscordRenderer renderer;
    volatile JDA jda;
    volatile boolean closing, available, loaded, restarting;
    volatile Map<String, String> serverValues = Map.of();
    private volatile long lastWarning;
    private volatile long lastStatusWarning;
    final DiscordStatusAnnouncements statusAnnouncements = new DiscordStatusAnnouncements(this::sendStatus,
            () -> warnStatus("Discord status backlog is full; an intermediate announcement was skipped."));
    private org.bukkit.scheduler.BukkitTask snapshotTask, syncTask;
    private DiscordCommands commands;
    private String presence = "";
    private long dupeScanBefore;
    private long lastRoleSync;

    public ShotzokDiscordModule(ShotzokCorePlugin plugin) { this.plugin = plugin; }
    public void onEnable() {
        try {
            var file = plugin.getDataFolder().toPath().resolve("discord.yml");
            if (!Files.exists(file)) plugin.saveResource("discord.yml", false);
            config = DiscordConfig.load(file); renderer = new DiscordRenderer(config);
            Bukkit.getPluginManager().registerEvents(this, plugin);
            if (!config.enabled()) { plugin.getLogger().info("Discord bot is disabled; existing webhooks remain active."); return; }
            snapshotTask = Bukkit.getScheduler().runTaskTimer(plugin, this::snapshot, 1, 20);
            commands = new DiscordCommands(this);
            String token = config.token(System::getenv);
            if (token.isBlank()) { warn("Discord is enabled but no token is configured in discord.yml or its environment variable. Case delivery waits for setup."); return; }
            store.open(plugin.getDataFolder().toPath().resolve("data/discord")).thenRunAsync(() -> {
                if (closing) return;
                try {
                    JDA connection = JDABuilder.createLight(token).setEnableShutdownHook(false).setAutoReconnect(true)
                            .setStatus(OnlineStatus.IDLE).setActivity(Activity.customStatus(config.text("presence.starting")))
                            .addEventListeners(commands, new ListenerAdapter() {
                                @Override public void onReady(ReadyEvent event) { ready(event.getJDA()); }
                            }).build();
                    jda = connection;
                    if (closing) connection.shutdownNow();
                } catch (RuntimeException failure) { warn("Discord login failed. Check the bot token and connection; no credential was logged."); }
            }, io).exceptionally(failure -> { warn("Discord storage could not start; linking and bot delivery are unavailable."); return null; });
        } catch (Exception failure) { warn("Discord configuration is invalid: " + failure.getClass().getSimpleName() + ". The rest of ShotzokCore continues running."); }
    }
    private void ready(JDA connection) {
        if (closing) { connection.shutdownNow(); return; }
        jda = connection;
        Guild guild = connection.getGuildById(config.guild());
        if (guild == null) { warn("Discord bot is not a member of the configured guild."); return; }
        commands.register(guild);
        available = true;
        main(() -> {
            if (closing) return null;
            if (syncTask == null) syncTask = Bukkit.getScheduler().runTaskTimer(plugin, this::sync, 20, config.number("sync-seconds") * 20L);
            snapshot(); sync(); return null;
        });
        plugin.getLogger().info("Discord bot connected to its configured guild.");
    }
    public boolean ownsDelivery(String type) { return config != null && config.enabled() && !config.channel(type).isBlank(); }
    boolean usable() { return available && !closing && jda != null && jda.getStatus() == JDA.Status.CONNECTED; }
    @EventHandler public void loaded(ServerLoadEvent event) { loaded = true; snapshot(); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void consoleCommand(ServerCommandEvent event) { observeRestart(event.getCommand()); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void playerCommand(PlayerCommandPreprocessEvent event) {
        if (event.getPlayer().hasPermission("bukkit.command.restart")) observeRestart(event.getMessage());
    }
    private void observeRestart(String command) {
        String first = command.replaceFirst("^/", "").split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        if (first.equals("restart") || first.equals("bukkit:restart") || first.equals("spigot:restart")) { restarting = true; snapshot(); sync(); }
    }
    private void snapshot() {
        if (config == null || !config.enabled() || closing) return;
        String state = restarting ? "restarting" : !loaded ? "starting" : plugin.discordMaintenance() ? "maintenance" : "playable";
        boolean stateChanged = !state.equals(serverValues.get("state_key"));
        Map<String, String> values = new HashMap<>();
        values.put("state", config.text("presence." + state)); values.put("state_key", state);
        values.put("address", config.text("server-address")); values.put("id", "Server Status");
        values.put("players", Integer.toString(plugin.discordOnlineNames().size()));
        values.put("max_players", Integer.toString(Bukkit.getMaxPlayers())); values.put("version", Bukkit.getMinecraftVersion());
        serverValues = Map.copyOf(values);
        if (stateChanged && ownsDelivery("status") && statusAnnouncements.observe(state, renderer.statusEmbed(serverValues)) && usable()) flushStatus();
        if (usable()) {
            OnlineStatus status = state.equals("playable") ? OnlineStatus.ONLINE : state.equals("maintenance") ? OnlineStatus.DO_NOT_DISTURB : OnlineStatus.IDLE;
            if (!state.equals(presence)) { presence = state; jda.getPresence().setPresence(status, Activity.customStatus(values.get("state"))); }
            long now = System.currentTimeMillis();
            if (roleSync.requested() || now - lastRoleSync >= config.roleSyncInterval() * 1000L) {
                lastRoleSync = now; roleSync.tick();
            }
            alerts.observeEvent();
        }
    }
    /** Called on the server thread after a maintenance change has been accepted. */
    public void refreshStatus() { snapshot(); }
    public boolean command(CommandSender sender, String[] args) {
        if (config == null || !config.enabled()) { minecraft(sender, "disabled", Map.of()); return true; }
        if (args.length >= 2 && args[0].equalsIgnoreCase("bot")) {
            if (!sender.hasPermission("shotzokcore.discord.admin")) { minecraft(sender, "no-permission", Map.of()); return true; }
            switch (args[1].toLowerCase(Locale.ROOT)) {
                case "restarting" -> { restarting = true; snapshot(); sync(); }
                case "normal" -> { restarting = false; snapshot(); sync(); }
                case "status" -> { }
                default -> { minecraft(sender, "usage", Map.of()); return true; }
            }
            minecraft(sender, "status", Map.of("state", usable() ? "CONNECTED" : "UNAVAILABLE")); return true;
        }
        if (!(sender instanceof Player player)) return true;
        if (!player.hasPermission("shotzokcore.discord.link")) { minecraft(player, "no-permission", Map.of()); return true; }
        if (!usable()) { minecraft(player, "unavailable", Map.of()); return true; }
        String rateKey = "mc:" + player.getUniqueId() + (args.length > 1 ? ":confirm" : ":request");
        if (!interactions.allow(rateKey, 1000)) { minecraft(player, "rate-limited", Map.of()); return true; }
        UUID id = player.getUniqueId();
        if (args.length == 1 && args[0].equalsIgnoreCase("link")) {
            store.begin(id, config.number("link-expiry-seconds")).whenComplete((code, failure) -> main(() -> {
                if (player.isOnline()) {
                    if (failure != null) minecraft(player, errorKey(failure), Map.of());
                    else if (!config.text("messages.minecraft.link-code").isBlank())
                        player.sendMessage(linkCodeMessage(config, code));
                }
                return null;
            }));
        } else if (args.length >= 1 && args[0].equalsIgnoreCase("unlink")) {
            if (args.length == 1) {
                if (!config.text("messages.minecraft.unlink-confirm").isBlank())
                    player.sendMessage(unlinkConfirmationMessage(config, interactions.put(id.toString(), "unlink", 60)));
            } else {
                try {
                    interactions.get(args[1], id.toString(), String.class, true);
                    store.unlink(id, config.number("unlink-cooldown-seconds")).whenComplete((done, failure) -> main(() -> {
                        if (failure == null && Boolean.TRUE.equals(done)) roleSync.request();
                        minecraft(player, failure == null && Boolean.TRUE.equals(done) ? "unlinked" : "invalid-code", Map.of()); return null;
                    }));
                } catch (RuntimeException failure) { minecraft(player, "invalid-code", Map.of()); }
            }
        } else minecraft(player, "usage", Map.of());
        return true;
    }
    void minecraft(CommandSender sender, String key, Map<String, String> values) {
        String text = config == null ? "&cDiscord configuration is unavailable." : config.text("messages.minecraft." + key);
        if (!text.isBlank()) sender.sendMessage(ConfigText.parse(text, values));
    }
    static Component linkCodeMessage(DiscordConfig config, String code) {
        Map<String, String> values = Map.of("code", code, "seconds", Integer.toString(config.number("link-expiry-seconds")));
        Component message = ConfigText.parse(config.text("messages.minecraft.link-code"), values)
                .clickEvent(ClickEvent.copyToClipboard(code));
        String hover = config.text("messages.minecraft.link-code-hover");
        return hover.isBlank() ? message : message.hoverEvent(HoverEvent.showText(ConfigText.parse(hover, values)));
    }
    static Component unlinkConfirmationMessage(DiscordConfig config, String token) {
        Component message = ConfigText.parse(config.text("messages.minecraft.unlink-confirm"), Map.of("code", token))
                .clickEvent(ClickEvent.runCommand("/discord unlink " + token));
        String hover = config.text("messages.minecraft.unlink-confirm-hover");
        return hover.isBlank() ? message : message.hoverEvent(HoverEvent.showText(ConfigText.parse(hover)));
    }
    <T> CompletableFuture<T> main(Supplier<T> work) {
        if (closing) return CompletableFuture.failedFuture(new IllegalStateException("unavailable"));
        var future = new CompletableFuture<T>();
        Runnable task = () -> { if (closing || future.isDone()) return; try { future.complete(work.get()); } catch (Exception failure) { future.completeExceptionally(failure); } };
        try { if (Bukkit.isPrimaryThread()) task.run(); else Bukkit.getScheduler().runTask(plugin, task); }
        catch (RuntimeException failure) { future.completeExceptionally(failure); }
        return future.orTimeout(10, TimeUnit.SECONDS);
    }
    <T> CompletableFuture<T> async(Supplier<T> work) {
        try { return CompletableFuture.supplyAsync(work, io).orTimeout(15, TimeUnit.SECONDS); }
        catch (RejectedExecutionException failure) { return CompletableFuture.failedFuture(new IllegalStateException("unavailable")); }
    }
    CompletableFuture<UUID> resolve(String player, String discord, String self) {
        if (player != null) return main(() -> {
            if (!PlayerNames.valid(player)) throw new IllegalArgumentException("player-not-found");
            var target = Bukkit.getOfflinePlayerIfCached(player);
            if (target == null || !target.hasPlayedBefore() && !target.isOnline()) throw new IllegalArgumentException("player-not-found");
            return target.getUniqueId();
        });
        return store.minecraft(discord == null ? self : discord).thenApply(id -> {
            if (id == null) throw new IllegalStateException("link-required"); return id;
        });
    }
    CompletableFuture<Map<String, String>> profile(UUID id) {
        CachedProfile cached = profiles.get(id);
        if (cached != null && cached.expires > System.currentTimeMillis()) return cached.values.thenCompose(values -> profileStatus(id, values));
        if (profiles.size() > 2048) profiles.entrySet().removeIf(entry -> entry.getValue().expires <= System.currentTimeMillis());
        if (profiles.size() >= 2048) return CompletableFuture.failedFuture(new IllegalStateException("rate-limited"));
        CompletableFuture<Map<String, String>> values = main(() -> plugin.discordProfile(id, io)).thenCompose(f -> f);
        profiles.put(id, new CachedProfile(System.currentTimeMillis() + 30_000, values));
        values.whenComplete((value, failure) -> { if (failure != null) profiles.remove(id); });
        return values.thenCompose(value -> profileStatus(id, value));
    }
    private CompletableFuture<Map<String, String>> profileStatus(UUID id, Map<String, String> source) {
        return main(() -> {
            var values = new HashMap<>(source); values.put("id", values.get("player"));
            values.put("status", config.text("labels." + (plugin.discordPlayerVisible(id) ? "online" : "offline")));
            for (String key : List.of("money", "keys")) if (values.getOrDefault(key, "").isBlank()) values.put(key, config.text("labels.unavailable"));
            if (values.getOrDefault("suffix", "").isBlank()) values.put("suffix", config.text("labels.none"));
            return Map.copyOf(values);
        });
    }
    CompletableFuture<UUID> staffMember(String discord) {
        if (!usable()) return CompletableFuture.failedFuture(new IllegalStateException("unavailable"));
        Guild guild = jda.getGuildById(config.guild());
        if (guild == null) return CompletableFuture.failedFuture(new IllegalStateException("unavailable"));
        return guild.retrieveMemberById(discord).useCache(false).submit().thenCompose(member -> {
            if (member.getRoles().stream().noneMatch(role -> config.roles().contains(role.getId()))) throw new IllegalStateException("no-permission");
            return store.minecraft(discord);
        }).thenApply(uuid -> {
            if (uuid == null) throw new IllegalStateException("link-required");
            return uuid;
        });
    }
    CompletableFuture<Actor> authorize(String discord, String type, boolean resolve) {
        return permitted(discord, () -> {
            if (type.equals("dupe") && plugin.discordBank() == null) throw new IllegalStateException("unavailable");
            String permission = type.equals("dupe") ? plugin.discordBank().discordPermission(resolve) : "shotzokcore.reports.staff";
            String reviewPermission = type.equals("dupe") ? plugin.discordBank().discordPermission(false) : permission;
            return List.of(permission, reviewPermission);
        });
    }
    /** The same staff check as /staff and case actions, for one fixed Minecraft permission. */
    CompletableFuture<Actor> authorizePermission(String discord, String permission) {
        return permitted(discord, () -> List.of(permission));
    }
    /**
     * The one staff rule: a configured staff role in the guild, a linked
     * Minecraft account, and every required LuckPerms permission, all checked
     * fresh on each call.
     */
    private CompletableFuture<Actor> permitted(String discord, Supplier<List<String>> required) {
        return staffMember(discord).thenCompose(uuid -> {
            return main(() -> {
                var service = Bukkit.getServicesManager().getRegistration(LuckPerms.class);
                if (service == null) throw new IllegalStateException("no-permission");
                List<String> needed = required.get();
                return service.getProvider().getUserManager().loadUser(uuid).thenApply(user -> {
                    var options = service.getProvider().getContextManager().getStaticQueryOptions();
                    var permissions = user.getCachedData().getPermissionData(options);
                    if (needed.isEmpty() || needed.stream().anyMatch(permission -> permission == null || permission.isBlank()
                            || !permissions.checkPermission(permission).asBoolean())) throw new IllegalStateException("no-permission");
                    return uuid;
                });
            }).thenCompose(f -> f).thenCompose(id -> main(() -> new Actor(id, discord, Objects.requireNonNullElse(Bukkit.getOfflinePlayer(id).getName(), config.text("labels.unavailable")))));
        });
    }
    /** /analytics: staff-authorized first, then built off the main thread. */
    CompletableFuture<MessageEmbed> analyticsView(String discord, String choice) {
        return authorizePermission(discord, com.shotzok.analytics.ShotzokAnalyticsModule.VIEW_PERMISSION)
                .thenCompose(actor -> main(plugin::discordAnalytics))
                .thenCompose(analytics -> {
                    if (analytics == null || !analytics.available()) throw new IllegalStateException("unavailable");
                    var period = analytics.commandPeriod(choice, java.time.Instant.now())
                            .orElseThrow(() -> new IllegalArgumentException("invalid-action"));
                    return analytics.report(period).thenApply(report ->
                            DiscordAnalyticsRenderer.embed(report, analytics.settings(), "command"));
                });
    }

    record AnalyticsView(com.shotzok.analytics.AnalyticsReport report, com.shotzok.analytics.AnalyticsSettings settings) { }

    CompletableFuture<AnalyticsView> analyticsDashboard(String discord, String choice) {
        return authorizePermission(discord, com.shotzok.analytics.ShotzokAnalyticsModule.VIEW_PERMISSION)
                .thenCompose(actor -> main(plugin::discordAnalytics)).thenCompose(analytics -> {
                    if (analytics == null || !analytics.available()) throw new IllegalStateException("unavailable");
                    var period = analytics.commandPeriod(choice, java.time.Instant.now()).orElseThrow(() -> new IllegalArgumentException("invalid-action"));
                    return analytics.report(period).thenApply(report -> new AnalyticsView(report, analytics.settings()));
                });
    }
    CompletableFuture<List<DiscordCase>> reports(UUID reporter) { return async(() -> plugin.discordReports().discordCases(reporter)); }
    CompletableFuture<StaffCases> staffCases(String discord, String type, int page, long before, int size) {
        if (!Set.of("report", "bug", "dupe").contains(type) || page < 0 || size < 1 || size > 15)
            return CompletableFuture.failedFuture(new IllegalArgumentException("invalid-action"));
        return authorize(discord, type, false).thenCompose(actor -> {
            if (!type.equals("dupe")) return reports(null).thenApply(entries -> {
                List<DiscordCase> open = entries.stream().filter(entry -> entry.type().equals(type) && !entry.closed()).toList();
                int from = Math.min(open.size(), Math.multiplyExact(page, size));
                int to = Math.min(open.size(), from + size);
                return new StaffCases(open.subList(from, to), to < open.size(), 0);
            });
            return main(() -> plugin.discordBank().discordStore()).thenCompose(bank -> {
                if (bank == null) throw new IllegalStateException("unavailable");
                return bank.cashCases(before, size + 1, "PENDING").thenCompose(entries -> main(() -> {
                    List<DupeCase> visible = entries.subList(0, Math.min(size, entries.size()));
                    return new StaffCases(visible.stream().map(entry -> plugin.discordBank().discordCase(entry, List.of())).toList(),
                            entries.size() > size, visible.isEmpty() ? 0 : visible.getLast().id());
                }));
            });
        });
    }
    CompletableFuture<DiscordCase> caseData(String type, String id) {
        if (!type.equals("dupe")) return reports(null).thenApply(entries -> entries.stream().filter(entry -> entry.type().equals(type) && entry.id().equals(id)).findFirst().orElseThrow(() -> new IllegalArgumentException("invalid-action")));
        long number = Long.parseLong(id); if (number <= 0 || number == Long.MAX_VALUE) return CompletableFuture.failedFuture(new IllegalArgumentException("invalid-action"));
        return main(() -> plugin.discordBank().discordStore()).thenCompose(bank -> {
            if (bank == null) throw new IllegalStateException("unavailable");
            return bank.cashCases(number + 1, 1).thenCompose(entries -> {
                if (entries.isEmpty() || entries.getFirst().id() != number) throw new IllegalArgumentException("invalid-action");
                return bank.cashCaseHistory(number, 0).thenCompose(history -> main(() -> plugin.discordBank().discordCase(entries.getFirst(), history)));
            });
        });
    }
    CompletableFuture<Boolean> review(DiscordCase entry, Actor actor, String action, String reason, UUID recipient, UUID operation) {
        return store.audit(actor.minecraft, actor.discord, "REQUEST_" + action, entry.key() + " revision=" + entry.revision()).thenCompose(ignored -> {
            if (!entry.type().equals("dupe")) return async(() -> plugin.discordReports().discordReview(entry.id(), entry.revision(), actor.minecraft, actor.name, actor.discord, action, reason));
            String auditReason = "[Discord " + actor.discord + "] " + (reason.isBlank() ? config.text("labels." + action) : reason);
            return main(() -> plugin.discordBank().discordStore()).thenCompose(bank -> {
                if (bank == null) throw new IllegalStateException("unavailable");
                if (action.equals("release") || action.equals("reissue")) return bank.resolveCash(Long.parseLong(entry.id()), entry.revision(), operation,
                        recipient, actor.minecraft.toString(), action.toUpperCase(Locale.ROOT), auditReason).thenApply(result -> {
                            if (result.state() != CashResult.State.COMPLETED) throw new IllegalStateException("cash-rejected"); return true;
                        });
                String mapped = switch (action) { case "claim", "investigate" -> "ASSIGN"; case "reject" -> "DISMISS"; default -> action.toUpperCase(Locale.ROOT); };
                return bank.reviewCash(Long.parseLong(entry.id()), entry.revision(), actor.minecraft.toString(), mapped, auditReason);
            });
        }).thenCompose(success -> store.audit(actor.minecraft, actor.discord, success ? "APPLIED_" + action : "STALE_" + action, entry.key()).thenApply(ignored -> success));
    }
    void sync() {
        if (usable()) flushStatus();
        alerts.tick();
        if (!usable() || !synchronizing.compareAndSet(false, true)) return;
        List<CompletableFuture<Void>> work = new ArrayList<>();
        try {
        if (ownsDelivery("reports") || ownsDelivery("bugs")) work.add(settled(reports(null).thenCompose(entries -> {
            CompletableFuture<Void> sequence = CompletableFuture.completedFuture(null);
            for (DiscordCase entry : entries) {
                if (ownsDelivery(entry.type().equals("bug") ? "bugs" : "reports")) sequence = settled(sequence.thenCompose(nothing -> publishCase(entry)));
            }
            return sequence;
        })));
        if (ownsDelivery("dupes")) work.add(settled(main(() -> plugin.discordBank().discordStore()).thenCompose(bank -> {
            if (bank == null) return CompletableFuture.completedFuture(null);
            return bank.cashNotifications().thenCombine(bank.cashCases(dupeScanBefore, 20), (pending, scan) -> {
                dupeScanBefore = scan.size() == 20 ? scan.getLast().id() : 0;
                Map<Long, DupeCase> entries = new LinkedHashMap<>();
                pending.forEach(entry -> entries.put(entry.id(), entry)); scan.forEach(entry -> entries.put(entry.id(), entry));
                return List.copyOf(entries.values());
            }).thenCompose(entries -> {
                CompletableFuture<Void> sequence = CompletableFuture.completedFuture(null);
                for (DupeCase entry : entries) sequence = settled(sequence.thenCompose(nothing ->
                        caseData("dupe", Long.toString(entry.id())).thenCompose(this::publishCase)
                                .thenCompose(done -> bank.acknowledgeCashNotification(entry.id(), entry.updatedAtMillis())).thenApply(done -> null)));
                return sequence;
            });
        })));
        if (ownsDelivery("reviews")) work.add(settled(publishReviews().thenApply(count -> null)));
        if (ownsDelivery("analytics")) work.add(settled(publishAnalytics().thenCompose(ignored -> publishAnalyticsAlerts())));
        CompletableFuture.allOf(work.toArray(CompletableFuture[]::new)).whenComplete((ignored, failure) -> synchronizing.set(false));
        } catch (RuntimeException failure) { synchronizing.set(false); warn("Discord synchronization will retry; local cases remain saved."); }
    }
    private CompletableFuture<Void> settled(CompletableFuture<Void> future) {
        return future.exceptionally(failure -> { if (!closing) warn("Discord delivery is waiting to retry. Check the configured channel, private staff visibility and bot permissions."); return null; });
    }
    /** Update reviews: read and marked on the IO worker, posted through the shared publish path. */
    CompletableFuture<Integer> publishReviews() {
        var book = plugin.discordUpdateBook();
        if (book == null) return CompletableFuture.completedFuture(0);
        return async(() -> book.undeliveredReviews(DiscordReviewDelivery.MAX_PER_SYNC)).thenCompose(pending -> {
            var texts = book.reviewDiscordTexts();
            return DiscordReviewDelivery.deliver(pending, review -> {
                String key = "review:" + review.id();
                return publish(key, "reviews", "1", DiscordRenderer.reviewEmbed(review, texts), List.of())
                        .thenCompose(done -> store.delivery(key))
                        .thenApply(delivery -> delivery == null ? "" : delivery.message());
            }, (id, message) -> async(() -> book.markReviewDelivered(id, message)));
        });
    }
    /**
     * Due daily/weekly analytics reports, oldest schedule first. A report is
     * recorded as sent only after Discord confirmed it; the delivery record
     * {@code analytics:<period>} keeps a retry after a failed mark from posting
     * twice. Called on the server thread by sync.
     */
    CompletableFuture<Void> publishAnalytics() {
        var analytics = plugin.discordAnalytics();
        if (analytics == null || !analytics.available()) return CompletableFuture.completedFuture(null);
        CompletableFuture<Void> sequence = CompletableFuture.completedFuture(null);
        for (var due : analytics.dueReports(java.time.Instant.now())) {
            sequence = sequence.thenCompose(nothing -> analytics.report(due.period())
                    .thenCompose(report -> publish("analytics:" + due.key(), "analytics", "1",
                            analytics.settings().dashboard().enabled()
                                    ? DiscordAnalyticsRenderer.page(report, analytics.settings(), "overview", due.kind())
                                    : DiscordAnalyticsRenderer.embed(report, analytics.settings(), due.kind()), List.of()))
                    .thenCompose(done -> analytics.markSent(due)));
        }
        return sequence;
    }

    private CompletableFuture<Void> publishAnalyticsAlerts() {
        var analytics = plugin.discordAnalytics();
        if (analytics == null || !analytics.available()) return CompletableFuture.completedFuture(null);
        return analytics.dueAlerts(java.time.Instant.now()).thenCompose(notices -> {
            CompletableFuture<Void> sequence = CompletableFuture.completedFuture(null);
            for (var notice : notices) sequence = sequence.thenCompose(ignored ->
                    publish(notice.deliveryKey(), "analytics", "1", DiscordAnalyticsRenderer.alert(notice, analytics.settings()), List.of())
                            .thenCompose(done -> analytics.markAlertSent(notice)));
            return sequence;
        });
    }
    /**
     * /analytics player: the same staff authorization first. Discord viewers
     * never see a vanished player as online.
     */
    CompletableFuture<MessageEmbed> analyticsPlayerView(String discord, String player) {
        return authorizePermission(discord, com.shotzok.analytics.ShotzokAnalyticsModule.VIEW_PERMISSION)
                .thenCompose(actor -> main(plugin::discordAnalytics))
                .thenCompose(analytics -> {
                    if (analytics == null || !analytics.available()) throw new IllegalStateException("unavailable");
                    return analytics.playerLookup(player, false).thenApply(summary -> DiscordAnalyticsRenderer.playerEmbed(
                            summary.orElseThrow(() -> new IllegalArgumentException("player-not-found")), analytics.settings()));
                });
    }
    CompletableFuture<Void> publishCase(DiscordCase entry) {
        String channel = entry.type().equals("dupe") ? "dupes" : entry.type().equals("bug") ? "bugs" : "reports";
        return publish(entry.key(), channel, Long.toString(entry.revision()), renderer.caseEmbed(entry), renderer.caseButtons(entry));
    }
    CompletableFuture<Void> publish(String key, String type, String revision, MessageEmbed embed, List<net.dv8tion.jda.api.components.actionrow.ActionRow> buttons) {
        if (!usable()) return CompletableFuture.failedFuture(new IllegalStateException("unavailable"));
        StandardGuildMessageChannel channel;
        try { channel = deliveryChannel(type); }
        catch (IllegalStateException failure) { return CompletableFuture.failedFuture(failure); }
        return store.delivery(key).thenCompose(old -> {
            if (old != null && old.channel().equals(channel.getId()) && old.revision().equals(revision)) return CompletableFuture.completedFuture(null);
            CompletableFuture<Message> sent;
            if (old != null && old.channel().equals(channel.getId())) {
                sent = channel.editMessageEmbedsById(old.message(), embed).setComponents(buttons).setAllowedMentions(List.of()).submit()
                        .exceptionallyCompose(failure -> {
                            Throwable cause = unwrap(failure);
                            if (cause instanceof ErrorResponseException error && error.getErrorResponse() == ErrorResponse.UNKNOWN_MESSAGE)
                                return channel.sendMessageEmbeds(embed).setComponents(buttons).setAllowedMentions(List.of()).submit();
                            return CompletableFuture.failedFuture(failure);
                        });
            } else sent = channel.sendMessageEmbeds(embed).setComponents(buttons).setAllowedMentions(List.of()).submit();
            return sent.thenCompose(message -> store.delivered(key, channel.getId(), message.getId(), revision));
        });
    }
    private StandardGuildMessageChannel deliveryChannel(String type) {
        StandardGuildMessageChannel channel = jda.getTextChannelById(config.channel(type));
        if (channel == null) channel = jda.getNewsChannelById(config.channel(type));
        if (channel == null || !channel.getGuild().getId().equals(config.guild()))
            throw new DeliveryUnavailable("Configured " + type + " channel must be a text or announcement channel in the configured guild.");
        if (!channel.getGuild().getSelfMember().hasPermission(channel, Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND, Permission.MESSAGE_EMBED_LINKS))
            throw new DeliveryUnavailable("Bot needs View Channel, Send Messages and Embed Links in the " + type + " channel.");
        // Status and player reviews are meant to be read by players; staff cases and analytics never are.
        if (!type.equals("status") && !type.equals("reviews") && channel.getGuild().getPublicRole().hasPermission(channel, Permission.VIEW_CHANNEL))
            throw new DeliveryUnavailable("Staff case channel is public");
        return channel;
    }
    private CompletableFuture<Void> sendStatus(MessageEmbed embed) {
        // The final announcement may finish while commands are already closed for shutdown.
        if (!available || jda == null || jda.getStatus() != JDA.Status.CONNECTED)
            return CompletableFuture.failedFuture(new DeliveryUnavailable("Discord bot is disconnected."));
        return deliveryChannel("status").sendMessageEmbeds(embed).setAllowedMentions(List.of()).submit().thenApply(message -> null);
    }
    private void flushStatus() {
        statusAnnouncements.flush().exceptionally(failure -> {
            Throwable cause = unwrap(failure);
            // Only our own validation errors are safe to include; never log REST payloads or credentials.
            String detail = cause instanceof DeliveryUnavailable ? cause.getMessage() : cause.getClass().getSimpleName();
            if (!closing) warnStatus("Discord status announcement will retry: " + detail);
            return null;
        });
    }
    private void warnStatus(String message) {
        long now = System.currentTimeMillis(); if (now - lastStatusWarning < 30_000) return;
        lastStatusWarning = now; plugin.getLogger().warning(message);
    }
    void warn(String message) {
        long now = System.currentTimeMillis(); if (now - lastWarning < 30_000) return; lastWarning = now; plugin.getLogger().warning(message);
    }
    static Throwable unwrap(Throwable failure) {
        while ((failure instanceof CompletionException || failure instanceof ExecutionException) && failure.getCause() != null) failure = failure.getCause(); return failure;
    }
    static String errorKey(Throwable failure) {
        String key = unwrap(failure).getMessage();
        return key != null && Set.of("already-linked", "invalid-code", "link-required", "player-not-found", "no-permission", "stale-case", "expired", "rate-limited", "invalid-action", "invalid-search", "cash-rejected", "invalid-recipient", "duplicate-report", "details-required", "watch-limit", "watch-duplicate").contains(key) ? key : "unavailable";
    }
    public void onDisable() {
        boolean connected = usable();
        closing = true;
        if (snapshotTask != null) snapshotTask.cancel(); if (syncTask != null) syncTask.cancel();
        if (connected && ownsDelivery("status") && !serverValues.isEmpty()) {
            String state = restarting ? "restarting" : "stopping";
            var values = new HashMap<>(serverValues);
            values.put("state_key", state); values.put("state", config.text("presence." + state));
            try {
                statusAnnouncements.finish(state, renderer.statusEmbed(values)).get(3, TimeUnit.SECONDS);
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
            } catch (ExecutionException | TimeoutException | RuntimeException failure) {
                warnStatus("Discord shutdown announcement could not be confirmed before disconnecting.");
            }
        }
        available = false;
        interactions.clear(); profiles.clear();
        if (jda != null) {
            jda.shutdownNow();
            try { jda.awaitShutdown(3, TimeUnit.SECONDS); }
            catch (InterruptedException failure) { Thread.currentThread().interrupt(); }
        }
        io.shutdownNow();
        try { store.close(); } catch (RuntimeException failure) { plugin.getLogger().warning("Discord storage shutdown did not complete cleanly; preserve its database and WAL."); }
    }
    record Actor(UUID minecraft, String discord, String name) {}
    record StaffCases(List<DiscordCase> entries, boolean more, long nextBefore) {
        StaffCases { entries = List.copyOf(entries); }
    }
    private static final class DeliveryUnavailable extends IllegalStateException {
        DeliveryUnavailable(String message) { super(message); }
    }
    private record CachedProfile(long expires, CompletableFuture<Map<String, String>> values) {}
}
