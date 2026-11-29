package com.shotzok.reports;

import com.shotzok.core.OwnerConfigLoader;
import com.shotzok.core.OwnerConfigProfile;
import com.shotzok.core.PlayerNames;
import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.StaffSecurityConfigValidation;
import java.io.File;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.Sound;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

public final class ShotzokReportsPlugin implements Listener {
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();
    private static final List<String> STATUSES = List.of("OPEN", "INVESTIGATING", "RESOLVED", "REJECTED");

    private final ShotzokCorePlugin plugin;
    private final OwnerConfigLoader configLoader;
    private final SubmissionCooldown cooldown = new SubmissionCooldown();
    private final SubmissionDuplicateGuard duplicateGuard = new SubmissionDuplicateGuard();
    private final WebhookDispatcher webhooks = new WebhookDispatcher();
    private YamlConfiguration config;
    private SubmissionStore store;
    private ReportBugDialog dialog;
    private record PanelReturn(Runnable action, ItemStack button) { }
    private final Map<UUID, PanelReturn> panelReturns = new HashMap<>();

    public ShotzokReportsPlugin(ShotzokCorePlugin plugin) {
        this.plugin = plugin;
        this.configLoader = new OwnerConfigLoader(
                plugin,
                OwnerConfigProfile.REPORTS);
    }

    public void onEnable() {
        initializeConfig();
        this.store = new SubmissionStore(new File(new File(plugin.getDataFolder(), "data"), "reports"));
        this.dialog = new ReportBugDialog(this);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    public void onDisable() {
        panelReturns.clear();
        cooldown.clear();
        duplicateGuard.clear();
    }

    /** Local files remain the durable source for both interfaces. Called on an IO worker. */
    public List<com.shotzok.discord.DiscordCase> discordCases(UUID reporterOnly) {
        if (store == null) return List.of();
        return store.loadAll().stream().filter(entry -> reporterOnly == null || entry.record().reporterId().equals(reporterOnly))
                .map(entry -> {
                    var record = entry.record();
                    var values = new HashMap<String, String>();
                    values.put("summary", record.details()); values.put("category", record.categoryName());
                    values.put("players", record.reporterName() + (record.targetName() == null ? "" : " → " + record.targetName()));
                    values.put("assigned", entry.assignedTo()); values.put("evidence", record.evidence());
                    values.put("reporter_uuid", record.reporterId().toString());
                    values.put("location", record.world() + " " + record.x() + ", " + record.y() + ", " + record.z());
                    if (record.discordMessage() != null) {
                        DiscordMessageEvidence message = record.discordMessage();
                        values.put("players", record.reporterName() + " → Discord " + message.authorName());
                        values.put("evidence", message.jumpUrl() + (message.excerpt().isBlank() ? "" : "\nMessage at report time: " + message.excerpt()));
                        values.put("location", "Discord channel " + message.channelId());
                        values.put("reporter_discord", message.reporterDiscordId());
                    }
                    List<com.shotzok.discord.DiscordCase.History> history = new ArrayList<>();
                    for (String note : entry.notes()) history.add(new com.shotzok.discord.DiscordCase.History(0, "", "NOTE", note));
                    for (String audit : entry.history()) history.add(new com.shotzok.discord.DiscordCase.History(0, "", "", audit));
                    java.util.Collections.reverse(history);
                    return new com.shotzok.discord.DiscordCase(record.type() == SubmissionType.BUG ? "bug" : "report",
                            record.id(), entry.revision(), entry.status(), values, history);
                }).toList();
    }

    public boolean discordReview(String id, long revision, UUID actor, String name, String discord, String action, String reason) {
        if (store == null || reason.length() > 800) return false;
        String status = switch (action) {
            case "claim", "investigate" -> "INVESTIGATING";
            case "resolve" -> "RESOLVED";
            case "reject" -> "REJECTED";
            case "note" -> null;
            default -> throw new IllegalArgumentException("Invalid report action");
        };
        return store.update(id, revision, status, action.equals("claim") ? name : null,
                reason.isBlank() ? null : name + ": " + reason,
                name + " [Minecraft=" + actor + ", Discord=" + discord + "] " + action);
    }

    /** Called on the Discord IO worker; the file is saved before any delivery is attempted. */
    public String discordSubmitMessage(UUID reporterId, String reporterName, String reporterDiscord,
                                       String authorDiscord, String authorName, String guildId,
                                       String channelId, String messageId, String excerpt, String reason) {
        if (store == null || reporterId == null || reporterDiscord.equals(authorDiscord))
            throw new IllegalArgumentException("invalid-action");
        String cleanedReason = sanitize(reason, Math.min(500, config.getInt("limits.details", 500)));
        if (cleanedReason.length() < minimumDetails()) throw new IllegalArgumentException("details-required");
        String cleanedExcerpt = sanitize(excerpt, 500);
        DiscordMessageEvidence message = new DiscordMessageEvidence(reporterDiscord, authorDiscord,
                sanitize(plain(authorName), 80), guildId, channelId, messageId, cleanedExcerpt);
        Instant now = Instant.now();
        SubmissionRecord record = new SubmissionRecord(
                SubmissionIds.create(SubmissionType.REPORT, now, UUID.randomUUID()), SubmissionType.REPORT,
                "discord-message", config.getString("discord-message.category", "Discord message"), reporterId,
                sanitize(reporterName, 40), null, null,
                cleanedReason, message.jumpUrl(), "Discord", 0, 0, 0, now, message);
        String id = store.saveDiscord(record, Math.max(30, config.getInt("cooldown-seconds", 60)));
        if (plugin.isEnabled()) {
            try { Bukkit.getScheduler().runTask(plugin, () -> notifyStaff(record)); }
            catch (IllegalStateException ignored) { /* The durable report survives shutdown. */ }
        }
        if (!plugin.discordOwnsDelivery("reports")) {
            webhooks.send(webhookUrl(SubmissionType.REPORT), record);
        }
        return id;
    }

    public boolean onCommand(CommandSender sender, String commandName, String[] args) {
        return switch (commandName.toLowerCase(Locale.ROOT)) {
            case "report" -> reportCommand(sender, args);
            case "bug" -> bugCommand(sender, args);
            case "reports" -> staffCommand(sender, args);
            default -> false;
        };
    }

    public List<String> onTabComplete(CommandSender sender, String commandName, String[] args) {
        if (commandName.equalsIgnoreCase("report") && args.length == 1) {
            return plugin.getServer().getOnlinePlayers().stream()
                    .filter(player -> sender != player)
                    .map(Player::getName)
                    .filter(name -> starts(name, args[0]))
                    .sorted(String.CASE_INSENSITIVE_ORDER).toList();
        }
        if (!commandName.equalsIgnoreCase("reports") || !sender.hasPermission("shotzokcore.reports.staff")) {
            return List.of();
        }
        if (args.length == 1) return filter(List.of("assign", "status", "note", "reload"), args[0]);
        if (args.length == 2 && List.of("assign", "status", "note").contains(args[0].toLowerCase(Locale.ROOT))) {
            return store.loadAll().stream().map(entry -> entry.record().id()).filter(id -> starts(id, args[1])).toList();
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("status")) return filter(STATUSES, args[2]);
        return List.of();
    }

    private boolean reportCommand(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) return playerOnly(sender);
        if (!player.hasPermission("shotzokcore.report.use")) return noPermission(player);
        String initialTarget = args.length == 0 ? "" : args[0];
        if (plugin.shouldUseDialog(player)) {
            dialog.open(player, SubmissionType.REPORT, initialTarget);
            return true;
        }
        if (initialTarget.isBlank()) {
            message(player, "report-usage", Map.of());
            return true;
        }
        if (onCooldown(player)) return true;
        OfflinePlayer target = resolveTarget(initialTarget);
        if (target == null || target.getUniqueId().equals(player.getUniqueId())) {
            message(player, target == null ? "player-not-found" : "self-report",
                    Map.of("player", ReportText.legacyInert(initialTarget)));
            return true;
        }
        openCategoryMenu(player, SubmissionType.REPORT, target.getUniqueId(), target.getName(), join(args, 1), "");
        return true;
    }

    private boolean bugCommand(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) return playerOnly(sender);
        if (!player.hasPermission("shotzokcore.bug.use")) return noPermission(player);
        if (plugin.shouldUseDialog(player)) {
            dialog.open(player, SubmissionType.BUG, "");
        } else {
            openCategoryMenu(player, SubmissionType.BUG, null, null, join(args, 0), "");
        }
        return true;
    }

    private boolean staffCommand(CommandSender sender, String[] args) {
        if (!sender.hasPermission("shotzokcore.reports.staff")) return noPermission(sender);
        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            if (reloadConfigSafely()) message(sender, "reloaded", Map.of());
            return true;
        }
        if (!(sender instanceof Player player)) {
            message(sender, "staff-player-only", Map.of()); return true;
        }
        if (args.length == 0) { panelReturns.remove(player.getUniqueId()); openStaffList(player); return true; }
        if (args.length >= 2 && args[0].equalsIgnoreCase("assign")) {
            String assignee = args.length >= 3 ? args[2] : player.getName();
            update(player, args[1], null, assignee, null); return true;
        }
        if (args.length >= 3 && args[0].equalsIgnoreCase("status")) {
            String status = args[2].toUpperCase(Locale.ROOT);
            if (!STATUSES.contains(status)) { message(player, "invalid-status", Map.of()); return true; }
            update(player, args[1], status, null, null); return true;
        }
        if (args.length >= 3 && args[0].equalsIgnoreCase("note")) {
            update(player, args[1], null, null, player.getName() + ": " + join(args, 2)); return true;
        }
        message(player, "staff-usage", Map.of());
        return true;
    }

    void submitFromDialog(Player player, SubmissionType type, String targetName, String categoryId, String details, String evidence) {
        if (!hasRequiredDetails(type, details)) {
            message(player, "details-required", Map.of(
                    "minimum", String.valueOf(minimumDetails())));
            dialog.open(player, type, targetName);
            return;
        }
        if (onCooldown(player)) return;
        OfflinePlayer target = null;
        if (type == SubmissionType.REPORT) {
            target = resolveTarget(targetName);
            if (target == null) { message(player, "player-not-found", Map.of("player", ReportText.legacyInert(targetName))); return; }
            if (target.getUniqueId().equals(player.getUniqueId())) { message(player, "self-report", Map.of()); return; }
        }
        submit(player, type, target, category(categoryId, type), details, evidence);
    }

    private void submit(Player player, SubmissionType type, OfflinePlayer target, ReportCategory category, String details, String evidence) {
        if (!hasRequiredDetails(type, details)) {
            message(player, "details-required", Map.of(
                    "minimum", String.valueOf(minimumDetails())));
            return;
        }
        if (onCooldown(player)) return;
        if (category == null) { message(player, "invalid-category", Map.of()); return; }
        long nowMillis = System.currentTimeMillis();
        UUID targetId = target == null ? null : target.getUniqueId();
        long duplicateWindow = Math.max(0L, config.getLong("duplicate-window-seconds", 300L)) * 1_000L;
        if (duplicateGuard.isDuplicate(player.getUniqueId(), type, targetId, category.id(), nowMillis, duplicateWindow)) {
            message(player, "duplicate", Map.of()); return;
        }
        String cleanedDetails = sanitize(details, config.getInt("limits.details", 500));
        String cleanedEvidence = sanitize(evidence, config.getInt("limits.evidence", 300));
        if (!cleanedEvidence.isBlank() && !validEvidence(cleanedEvidence)) {
            message(player, "invalid-evidence", Map.of()); return;
        }
        Location location = player.getLocation();
        Instant now = Instant.now();
        SubmissionRecord record = new SubmissionRecord(
                SubmissionIds.create(type, now, UUID.randomUUID()), type, category.id(), plain(category.name()),
                player.getUniqueId(), player.getName(), targetId,
                target == null ? null : target.getName(), cleanedDetails, cleanedEvidence,
                location.getWorld() == null ? "unknown" : location.getWorld().getName(),
                location.getBlockX(), location.getBlockY(), location.getBlockZ(), now);
        if (!store.save(record)) { message(player, "save-failed", Map.of()); return; }
        duplicateGuard.record(player.getUniqueId(), type, targetId, category.id(), nowMillis);
        cooldown.start(player.getUniqueId(), System.currentTimeMillis(), config.getInt("cooldown-seconds", 60));
        message(player, "submitted", Map.of("id", record.id()));
        play(player, "sounds.submitted");
        notifyStaff(record);
        String webhook = webhookUrl(type);
        if (plugin.discordOwnsDelivery(type == SubmissionType.BUG ? "bugs" : "reports")) return;
        webhooks.send(webhook, record).thenAccept(success -> {
            if (!success && webhook != null && !webhook.isBlank()) {
                plugin.getLogger().warning("Could not send Discord webhook for " + record.id() + ". The local report was saved.");
            }
        });
    }

    private void openCategoryMenu(Player player, SubmissionType type, UUID targetId, String targetName, String details, String evidence) {
        SubmissionMenuHolder holder = new SubmissionMenuHolder(type, targetId, targetName, details, evidence);
        Inventory inventory = Bukkit.createInventory(holder, 27, text(string(
                type == SubmissionType.REPORT ? "category-gui.report-title" : "category-gui.bug-title",
                type == SubmissionType.REPORT ? "&8Report Player" : "&8Report Bug")));
        holder.inventory(inventory);
        fill(inventory);
        for (ReportCategory category : categories(type)) {
            if (category.slot() >= 0 && category.slot() < inventory.getSize()) {
                inventory.setItem(category.slot(), item(category.material(), category.name(), category.lore(), Map.of()));
            }
        }
        inventory.setItem(config.getInt("category-gui.close-slot", 22), configuredItem("category-gui.close"));
        player.openInventory(inventory);
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        if (event.getView().getTopInventory().getHolder() instanceof SubmissionMenuHolder holder) {
            event.setCancelled(true);
            int slot = event.getRawSlot();
            if (slot == config.getInt("category-gui.close-slot", 22)) { player.closeInventory(); return; }
            ReportCategory selected = categories(holder.type()).stream().filter(category -> category.slot() == slot).findFirst().orElse(null);
            if (selected == null) return;
            OfflinePlayer target = holder.targetId() == null ? null : Bukkit.getOfflinePlayer(holder.targetId());
            player.closeInventory();
            submit(player, holder.type(), target, selected, holder.details(), holder.evidence());
            return;
        }
        if (!(event.getView().getTopInventory().getHolder() instanceof ReportsMenuHolder holder)) return;
        event.setCancelled(true);
        if (!player.hasPermission("shotzokcore.reports.staff")) {
            player.closeInventory();
            return;
        }
        int slot = event.getRawSlot();
        if (holder.view() == ReportsMenuHolder.View.LIST) {
            if (slot == 49) {
                PanelReturn back = panelReturns.remove(player.getUniqueId());
                if (back == null) player.closeInventory(); else back.action().run();
                return;
            }
            String id = holder.idAt(slot);
            if (id == null) return;
            StoredSubmission selected = byId(id);
            if (selected == null) { message(player, "not-found", Map.of("id", id)); openStaffList(player); return; }
            openStaffDetail(player, selected);
            return;
        }
        StoredSubmission entry = byId(holder.submissionId());
        if (entry == null) { openStaffList(player); return; }
        if (slot == 11) update(player, entry.record().id(), null, player.getName(), null);
        else if (slot == 13) update(player, entry.record().id(), nextStatus(entry.status()), null, null);
        else if (slot == 22) openStaffList(player);
    }

    public void openFromPanel(Player player, Runnable back, ItemStack button) {
        if (!player.hasPermission("shotzokcore.reports.staff")) { noPermission(player); return; }
        panelReturns.put(player.getUniqueId(), new PanelReturn(back, button.clone()));
        openStaffList(player);
    }

    @EventHandler public void onQuit(org.bukkit.event.player.PlayerQuitEvent event) {
        panelReturns.remove(event.getPlayer().getUniqueId());
    }

    private void openStaffList(Player player) {
        ReportsMenuHolder holder = new ReportsMenuHolder(ReportsMenuHolder.View.LIST, null);
        Inventory inventory = Bukkit.createInventory(holder, 54, text(string("staff-gui.title", "&8Reports & Bugs")));
        holder.inventory(inventory); fillStaff(inventory);
        List<StoredSubmission> entries = store.loadAll();
        for (int slot = 0; slot < Math.min(45, entries.size()); slot++) {
            StoredSubmission entry = entries.get(slot);
            SubmissionRecord record = entry.record();
            holder.bind(slot, record.id());
            inventory.setItem(slot, item(record.type() == SubmissionType.REPORT ? Material.PLAYER_HEAD : Material.REDSTONE,
                    "&f" + record.id(), config.getStringList("staff-gui.entry-lore"), entryReplacements(entry)));
        }
        PanelReturn back = panelReturns.get(player.getUniqueId());
        inventory.setItem(49, back == null ? configuredItem("staff-gui.close") : back.button().clone());
        player.openInventory(inventory);
    }

    private void openStaffDetail(Player player, StoredSubmission entry) {
        ReportsMenuHolder holder = new ReportsMenuHolder(ReportsMenuHolder.View.DETAIL, entry.record().id());
        Map<String, String> replacements = entryReplacements(entry);
        Inventory inventory = Bukkit.createInventory(holder, 27,
                text(replace(string("staff-gui.detail.title", "&8%id%"), replacements)));
        holder.inventory(inventory); fillStaff(inventory);
        inventory.setItem(4, item(Material.BOOK, "&f" + entry.record().id(), config.getStringList("staff-gui.detail-lore"), replacements));
        inventory.setItem(11, item(Material.NAME_TAG, string("staff-gui.detail.assign.name", "&eAssign to me"),
                lines("staff-gui.detail.assign.lore", List.of("&7Current: &f%assigned%", "", "&eClick to assign.")), replacements));
        inventory.setItem(13, item(Material.COMPARATOR, string("staff-gui.detail.status.name", "&eStatus: &f%status%"),
                lines("staff-gui.detail.status.lore", List.of("&7Click to change.")), replacements));
        inventory.setItem(15, item(Material.PAPER, string("staff-gui.detail.notes.name", "&eStaff Notes"),
                lines("staff-gui.detail.notes.lore", List.of("&7Notes: &f%note_count%", "", "&7/reports note %id% <note>")),
                replacements));
        inventory.setItem(22, item(Material.ARROW, string("staff-gui.detail.back.name", "&eBack"),
                lines("staff-gui.detail.back.lore", List.of()), Map.of()));
        player.openInventory(inventory);
    }

    /** A lore list the owner may override; absent means the code default, an explicit [] means none. */
    private List<String> lines(String path, List<String> fallback) {
        return config.isList(path) ? config.getStringList(path) : fallback;
    }

    private void update(Player player, String id, String status, String assignee, String note) {
        if (!store.update(id, -1, status, assignee, note, player.getName() + " [Minecraft=" + player.getUniqueId() + "] "
                + (status == null ? "" : status) + (assignee == null ? "" : " assigned=" + assignee))) { message(player, "not-found", Map.of("id", id)); return; }
        message(player, "updated", Map.of("id", id));
        StoredSubmission updated = byId(id);
        if (updated != null) openStaffDetail(player, updated);
    }

    private StoredSubmission byId(String id) {
        if (!SubmissionStore.validId(id)) return null;
        return store.loadAll().stream().filter(entry -> entry.record().id().equalsIgnoreCase(id)).findFirst().orElse(null);
    }

    private String nextStatus(String current) {
        int index = STATUSES.indexOf(current.toUpperCase(Locale.ROOT));
        return STATUSES.get((index + 1 + STATUSES.size()) % STATUSES.size());
    }

    List<ReportCategory> categories(SubmissionType type) {
        ConfigurationSection section = config.getConfigurationSection("categories." + type.configKey());
        if (section == null) return List.of();
        List<ReportCategory> result = new ArrayList<>();
        for (String id : section.getKeys(false)) {
            String path = "categories." + type.configKey() + "." + id;
            Material material = Material.matchMaterial(config.getString(path + ".material", "PAPER"));
            result.add(new ReportCategory(id, config.getString(path + ".name", id),
                    material == null ? Material.PAPER : material, config.getInt(path + ".slot", 10),
                    List.copyOf(config.getStringList(path + ".lore"))));
        }
        return result;
    }

    private ReportCategory category(String id, SubmissionType type) {
        return categories(type).stream().filter(category -> category.id().equalsIgnoreCase(id)).findFirst().orElse(null);
    }

    /**
     * Checked before any target lookup so a spammed command cannot drive lookups
     * faster than the submission cooldown allows.
     */
    private boolean onCooldown(Player player) {
        long remaining = cooldown.remainingSeconds(player.getUniqueId(), System.currentTimeMillis());
        if (remaining <= 0L) return false;
        message(player, "cooldown", Map.of("seconds", String.valueOf(remaining)));
        return true;
    }

    /**
     * Resolves only names this server already knows. {@code getOfflinePlayer(String)}
     * performs a blocking Mojang profile lookup on the main thread for an uncached
     * name, so it is never used here.
     */
    private OfflinePlayer resolveTarget(String name) {
        if (name == null) return null;
        String trimmed = name.trim();
        if (!PlayerNames.valid(trimmed)) return null;
        Player online = Bukkit.getPlayerExact(trimmed);
        if (online != null) return online;
        OfflinePlayer offline = Bukkit.getOfflinePlayerIfCached(trimmed);
        return offline != null && offline.hasPlayedBefore() ? offline : null;
    }

    private void notifyStaff(SubmissionRecord record) {
        for (Player staff : Bukkit.getOnlinePlayers()) {
            if (staff.hasPermission("shotzokcore.reports.notify")) {
                message(staff, "staff-notification", Map.of("id", record.id(), "type", record.type().configKey()));
                play(staff, "sounds.staff-notification");
            }
        }
    }

    /**
     * Everything a player, a Discord user or a free-text staff argument supplied is made
     * inert with {@link ReportText#legacyInert} before it meets the legacy template, so it
     * cannot recolour or obfuscate the staff GUI. Owner config values stay formatted.
     */
    Map<String, String> entryReplacements(StoredSubmission entry) {
        SubmissionRecord record = entry.record();
        DiscordMessageEvidence discord = record.discordMessage();
        return Map.ofEntries(
                Map.entry("id", record.id()), Map.entry("type", record.type().configKey()),
                Map.entry("category", record.categoryName()),
                Map.entry("status", entry.status()),
                Map.entry("reporter", ReportText.legacyInert(record.reporterName())), Map.entry("target", discord == null
                        ? record.targetName() == null ? "-" : ReportText.legacyInert(record.targetName())
                        : config.getString("discord-message.target-prefix", "Discord") + " "
                                + ReportText.legacyInert(discord.authorName())),
                Map.entry("details", record.details().isBlank() ? "No details" : ReportText.legacyInert(record.details())),
                Map.entry("evidence", record.evidence().isBlank() ? "None" : ReportText.legacyInert(record.evidence())),
                Map.entry("location", discord == null
                        ? ReportText.legacyInert(record.world()) + " " + record.x() + " " + record.y() + " " + record.z()
                        : config.getString("discord-message.channel-label", "Discord channel") + " " + discord.channelId()),
                Map.entry("assigned", ReportText.legacyInert(entry.assignedTo())),
                Map.entry("note_count", String.valueOf(entry.notes().size())));
    }

    private String webhookUrl(SubmissionType type) {
        return WebhookEndpointResolver.resolve(config, type, System::getenv);
    }

    private boolean validEvidence(String evidence) {
        String lower = evidence.toLowerCase(Locale.ROOT);
        return lower.startsWith("https://") || lower.startsWith("http://");
    }

    private boolean hasRequiredDetails(SubmissionType type, String details) {
        return SubmissionContentPolicy.hasRequiredDetails(type, details, minimumDetails());
    }

    private int minimumDetails() {
        return Math.max(1, config.getInt("limits.minimum-details", 3));
    }

    private String sanitize(String value, int max) {
        String cleaned = value == null ? "" : value.replaceAll("[\\p{Cntrl}&&[^\\n]]", "").trim();
        return cleaned.substring(0, Math.min(cleaned.length(), Math.max(1, max)));
    }

    private String plain(String value) {
        return (value == null ? "" : value).replaceAll("(?i)&[0-9A-FK-ORX]", "");
    }

    private String join(String[] args, int from) {
        if (args.length <= from) return "";
        return String.join(" ", java.util.Arrays.copyOfRange(args, from, args.length));
    }

    private List<String> filter(List<String> values, String prefix) {
        return values.stream().filter(value -> starts(value, prefix)).toList();
    }

    private boolean starts(String value, String prefix) {
        return value.toLowerCase(Locale.ROOT).startsWith((prefix == null ? "" : prefix).toLowerCase(Locale.ROOT));
    }

    private boolean playerOnly(CommandSender sender) { message(sender, "player-only", Map.of()); return true; }
    private boolean noPermission(CommandSender sender) { message(sender, "no-permission", Map.of()); return true; }

    private void message(CommandSender sender, String key, Map<String, String> replacements) {
        sender.sendMessage(text(replace(config.getString("messages.prefix", "") + config.getString("messages." + key, key), replacements)));
    }

    private ItemStack configuredItem(String path) {
        Material material = Material.matchMaterial(config.getString(path + ".material", "BARRIER"));
        return item(material == null ? Material.BARRIER : material, config.getString(path + ".name", " "), config.getStringList(path + ".lore"), Map.of());
    }

    private ItemStack item(Material material, String name, List<String> lore, Map<String, String> replacements) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(text(replace(name, replacements)));
        List<Component> rendered = lore.stream().map(line -> replace(line, replacements))
                .map(line -> line.isBlank() ? Component.empty() : text(line)).toList();
        if (!rendered.isEmpty()) meta.lore(rendered);
        stack.setItemMeta(meta);
        return stack;
    }

    private void fill(Inventory inventory) { fill(inventory, "category-gui.filler"); }
    private void fillStaff(Inventory inventory) { fill(inventory, "staff-gui.filler"); }
    private void fill(Inventory inventory, String path) {
        if (!config.getBoolean(path + ".enabled", false)) return;
        ItemStack filler = configuredItem(path);
        for (int slot = 0; slot < inventory.getSize(); slot++) inventory.setItem(slot, filler);
    }

    private void play(Player player, String path) {
        if (!config.getBoolean(path + ".enabled", true)) return;
        try {
            player.playSound(player.getLocation(), com.shotzok.core.sound.ConfiguredSoundAdapter.byName(config.getString(path + ".sound", "UI_BUTTON_CLICK")),
                    (float) config.getDouble(path + ".volume", 0.8), (float) config.getDouble(path + ".pitch", 1.0));
        } catch (IllegalArgumentException ignored) { }
    }

    String string(String path, String fallback) { return config.getString(path, fallback); }
    Component text(String value) { return LEGACY.deserialize(value == null ? "" : value).decoration(TextDecoration.ITALIC, false); }
    ShotzokCorePlugin bukkitPlugin() { return plugin; }

    private String replace(String input, Map<String, String> replacements) {
        String result = input == null ? "" : input;
        for (Map.Entry<String, String> entry : replacements.entrySet()) result = result.replace("%" + entry.getKey() + "%", entry.getValue());
        return result;
    }

    private void initializeConfig() {
        try {
            this.config = configLoader.loadInitialValidated(
                    StaffSecurityConfigValidation::reports);
            logConfigMutation();
        } catch (IOException exception) {
            plugin.getLogger().severe(
                    "Could not initialize reports.yml: "
                            + exception.getMessage());
            throw new IllegalStateException(
                    "Could not initialize reports.yml.",
                    exception);
        }
    }

    private boolean reloadConfigSafely() {
        OwnerConfigLoader.ReloadResult<YamlConfiguration> result =
                configLoader.reloadValidated(
                        StaffSecurityConfigValidation::reports);
        if (!result.accepted()) {
            return false;
        }
        this.config = result.value();
        logConfigMutation();
        return true;
    }

    private void logConfigMutation() {
        if (configLoader.lastLoadMutated()) {
            plugin.getLogger().info(
                    "Updated reports.yml with missing default options.");
        }
    }
}
