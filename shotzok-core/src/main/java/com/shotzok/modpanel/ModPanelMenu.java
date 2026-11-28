package com.shotzok.modpanel;

import com.shotzok.core.text.ConfigText;
import com.shotzok.core.ui.PlayerHeads;
import com.shotzok.modpanel.ModPanelHolder.PunishmentType;
import java.util.*;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;

/** Each rendered slot owns its action; roster changes cannot change a click's target. */
public final class ModPanelMenu implements Listener {
    private enum Filter { ALL, ONLINE, FROZEN, OFFLINE }
    private record Browse(int page, String search, Filter filter) { }
    private final ShotzokModPanelPlugin plugin;
    private final boolean helper;
    private final Map<UUID, Browse> browsing = new HashMap<>();
    private final Map<UUID, Integer> reasonPages = new HashMap<>();

    public ModPanelMenu(ShotzokModPanelPlugin plugin) { this(plugin, false); }
    public ModPanelMenu(ShotzokModPanelPlugin plugin, boolean helper) { this.plugin = plugin; this.helper = helper; }
    private org.bukkit.configuration.ConfigurationSection config() { return helper ? plugin.helperConfig() : plugin.getConfig(); }
    private boolean allowed(Player player) { return helper ? plugin.canOpenHelper(player) : player.hasPermission("shotzokcore.modpanel.use"); }
    public void forget(UUID player) { browsing.remove(player); reasonPages.remove(player); }
    public void closeAll() {
        for (Player player : Bukkit.getOnlinePlayers())
            if (player.getOpenInventory().getTopInventory().getHolder() instanceof ModPanelHolder) player.closeInventory();
    }
    public void returnToPlayers(Player player) {
        Browse state = browsing.getOrDefault(player.getUniqueId(), new Browse(0, plugin.search(player), Filter.ALL));
        openPlayers(player, state.page(), state.search());
    }
    public boolean openExact(Player player, String query) {
        if (query == null || query.isBlank()) return false;
        for (OfflinePlayer target : filteredPlayers(player, query, Filter.ALL)) {
            if (query.equalsIgnoreCase(target.getName())) {
                browsing.put(player.getUniqueId(), new Browse(0, query, Filter.ALL));
                openPlayerActions(player, target.getUniqueId());
                return true;
            }
        }
        return false;
    }

    public void openPlayers(Player player, int page, String search) {
        Filter filter = browsing.getOrDefault(player.getUniqueId(), new Browse(0, "", Filter.ALL)).filter();
        List<OfflinePlayer> players = filteredPlayers(player, search, filter);
        List<Integer> slots = slots("menus.players.player-slots");
        int max = slots.isEmpty() ? 0 : Math.max(0, (players.size() - 1) / slots.size());
        int current = Math.max(0, Math.min(page, max));
        browsing.put(player.getUniqueId(), new Browse(current, search, filter));
        Map<String, String> values = Map.of("page", "" + (current + 1), "max_page", "" + (max + 1),
                "search", search == null || search.isBlank() ? label("all", "All") : search,
                "filter", label(filter.name().toLowerCase(Locale.ROOT), filter.name()), "count", "" + players.size());
        Inventory inv = create(ModPanelHolder.players(current, search), "players", 54, values);
        for (int i = 0; i < slots.size() && current * slots.size() + i < players.size(); i++) {
            OfflinePlayer target = players.get(current * slots.size() + i);
            UUID targetId = target.getUniqueId();
            put(inv, slots.get(i), playerItem(target), () -> openPlayerActions(player, targetId));
        }
        if (players.isEmpty()) control(inv, "players.empty", values, null);
        control(inv, "players.search", values, () -> plugin.beginSearch(player, helper));
        control(inv, "players.clear-search", values, () -> { plugin.setSearch(player, ""); openPlayers(player, 0, ""); });
        control(inv, "players.filter", values, () -> {
            Filter[] filters = helper ? new Filter[]{Filter.ALL, Filter.ONLINE, Filter.OFFLINE} : Filter.values();
            Filter next = filters[(java.util.Arrays.asList(filters).indexOf(filter) + 1) % filters.length];
            browsing.put(player.getUniqueId(), new Browse(0, search, next)); openPlayers(player, 0, search);
        });
        if (current > 0) control(inv, "players.previous", values, () -> openPlayers(player, current - 1, search));
        if (current < max) control(inv, "players.next", values, () -> openPlayers(player, current + 1, search));
        control(inv, "players.refresh", values, () -> openPlayers(player, current, search));
        control(inv, "players.close", values, player::closeInventory);
        if (helper && player.hasPermission("shotzokcore.reports.staff"))
            control(inv, "players.reports", values, () -> openReports(player, () -> returnToPlayers(player)));
        player.openInventory(inv);
    }

    public void openPlayerActions(Player moderator, UUID targetUuid) {
        OfflinePlayer target = knownTarget(moderator, targetUuid);
        if (target == null) return;
        Player online = target.getPlayer();
        Map<String, String> values = new HashMap<>(playerValues(target));
        boolean frozen = online != null && plugin.frozen(online);
        values.put("state", label(frozen ? "frozen" : "not-frozen", frozen ? "Frozen" : "Not frozen"));
        values.put("freeze_action", label(frozen ? "unfreeze" : "freeze", frozen ? "Unfreeze" : "Freeze"));
        Inventory inv = create(ModPanelHolder.playerActions(targetUuid), "actions", 27, values);
        if (!helper || config().isConfigurationSection("menus.actions.target"))
            put(inv, config().getInt("menus.actions.target.slot", 4), playerItem(target), null);
        if (!helper && online != null) {
            action(inv, moderator, "kick", values, () -> openKickConfirm(moderator, targetUuid));
            action(inv, moderator, "freeze", values, () -> {
                Player current = online(moderator, targetUuid);
                if (current != null) plugin.toggleFreeze(moderator, current);
                openPlayerActions(moderator, targetUuid);
            });
            action(inv, moderator, "invsee", values, () -> {
                Player current = online(moderator, targetUuid);
                if (current != null) plugin.openInventory(moderator, current);
            });
            action(inv, moderator, "endersee", values, () -> {
                Player current = online(moderator, targetUuid);
                if (current != null) plugin.openEnderChest(moderator, current);
            });
        }
        if (!helper) action(inv, moderator, "ban", values, () -> { reasonPages.remove(moderator.getUniqueId()); openReasons(moderator, targetUuid, PunishmentType.BAN); });
        action(inv, moderator, "mute", values, () -> { reasonPages.remove(moderator.getUniqueId()); openReasons(moderator, targetUuid, PunishmentType.MUTE); });
        control(inv, "actions.back", values, () -> returnToPlayers(moderator));
        if (helper) {
            if (moderator.hasPermission("litebans.checkmute"))
                status(inv, moderator, targetUuid, values);
            if (plugin.canUnmute(moderator)) control(inv, "actions.unmute", values, () -> openUnmuteConfirm(moderator, targetUuid));
            if (moderator.hasPermission("shotzokcore.reports.staff"))
                control(inv, "actions.reports", values, () -> openReports(moderator, () -> openPlayerActions(moderator, targetUuid)));
            control(inv, "actions.refresh", values, () -> openPlayerActions(moderator, targetUuid));
        }
        moderator.openInventory(inv);
    }

    public void openReasons(Player moderator, UUID targetUuid, PunishmentType type) {
        if (helper && type != PunishmentType.MUTE) return;
        OfflinePlayer target = knownTarget(moderator, targetUuid);
        if (target == null) return;
        if (!plugin.templatesReady()) {
            plugin.message(moderator, "presets-unavailable", Map.of()); openPlayerActions(moderator, targetUuid); return;
        }
        LiteBansTemplates snapshot = plugin.templates();
        List<LiteBansTemplates.Preset> presets = snapshot.presets().stream()
                .filter(p -> p.type() == type && (helper ? plugin.canUseHelperPreset(moderator, p) : plugin.canUsePreset(moderator, p))).toList();
        List<Integer> slots = slots("menus.reasons.reason-slots");
        int max = slots.isEmpty() ? 0 : Math.max(0, (presets.size() - 1) / slots.size());
        int page = Math.min(Math.max(0, reasonPages.getOrDefault(moderator.getUniqueId(), 0)), max);
        reasonPages.put(moderator.getUniqueId(), page);
        Map<String, String> values = Map.of("player", target.getName(), "type", typeName(type), "page", "" + (page + 1), "max_page", "" + (max + 1));
        Inventory inv = create(ModPanelHolder.reasons(targetUuid, type), "reasons", 54, values);
        for (int i = 0; i < slots.size() && page * slots.size() + i < presets.size(); i++) {
            var preset = presets.get(page * slots.size() + i);
            var choice = new ModerationChoice(type, preset.id(), preset.reason(), snapshot.fingerprint());
            put(inv, slots.get(i), item("menus.reasons.reason-item", choiceValues(target, choice)),
                    () -> openConfirm(moderator, targetUuid, choice));
        }
        if (presets.isEmpty()) control(inv, "reasons.empty", values, null);
        if (page > 0) control(inv, "reasons.previous", values, () -> { reasonPages.put(moderator.getUniqueId(), page - 1); openReasons(moderator, targetUuid, type); });
        if (page < max) control(inv, "reasons.next", values, () -> { reasonPages.put(moderator.getUniqueId(), page + 1); openReasons(moderator, targetUuid, type); });
        if (!helper && moderator.hasPermission("shotzokcore.modpanel.customreason"))
            control(inv, "reasons.custom", values, () -> plugin.beginCustomReason(moderator, targetUuid, type));
        control(inv, "reasons.back", values, () -> openPlayerActions(moderator, targetUuid));
        moderator.openInventory(inv);
    }

    public void openConfirm(Player moderator, UUID targetUuid, PunishmentType type, String reason) {
        if (!plugin.templatesReady()) { plugin.message(moderator, "presets-unavailable", Map.of()); return; }
        openConfirm(moderator, targetUuid, new ModerationChoice(type, null, reason, plugin.templates().fingerprint()));
    }
    private void openConfirm(Player moderator, UUID targetUuid, ModerationChoice choice) {
        OfflinePlayer target = knownTarget(moderator, targetUuid);
        if (target == null) return;
        if (!plugin.templatesReady() || !plugin.templates().fingerprint().equals(choice.revision())) {
            plugin.message(moderator, "presets-unavailable", Map.of()); return;
        }
        Map<String, String> values = choiceValues(target, choice);
        Inventory inv = create(ModPanelHolder.confirm(targetUuid, choice.type(), choice.reason()), "confirm", 27, values);
        control(inv, "confirm.info", values, null);
        control(inv, "confirm.confirm", values, () -> { if (helper) plugin.punishHelper(moderator, targetUuid, choice); else plugin.punish(moderator, targetUuid, choice); openPlayerActions(moderator, targetUuid); });
        control(inv, "confirm.cancel", values, () -> openReasons(moderator, targetUuid, choice.type()));
        moderator.openInventory(inv);
    }
    private void openKickConfirm(Player moderator, UUID targetUuid) {
        OfflinePlayer target = knownTarget(moderator, targetUuid);
        if (target == null) return;
        String reason = config().getString("actions.kick.reason", "Staff action");
        Map<String, String> values = Map.of("player", target.getName(), "type", label("kick", "Kick"),
                "reason", reason, "duration", label("instant", "Immediate"), "template", label("custom", "Custom"));
        Inventory inv = create(ModPanelHolder.confirm(targetUuid, null, reason), "confirm", 27, values);
        control(inv, "confirm.info", values, null);
        control(inv, "confirm.confirm", values, () -> { Player current = online(moderator, targetUuid); if (current != null) plugin.kick(moderator, current); returnToPlayers(moderator); });
        control(inv, "confirm.cancel", values, () -> openPlayerActions(moderator, targetUuid));
        moderator.openInventory(inv);
    }
    private void openReports(Player viewer, Runnable back) {
        plugin.openHelperReports(viewer, back, config().isConfigurationSection("reports-back")
                ? item("reports-back", Map.of()) : null);
    }

    private void status(Inventory inv, Player viewer, UUID target, Map<String, String> values) {
        renderStatus(inv, values, MuteStatus.of(MuteStatus.State.LOADING));
        plugin.loadMuteStatus(viewer, target, result -> {
            // A late query must never reopen a closed screen or overwrite another target.
            if (viewer.isOnline() && allowed(viewer) && viewer.hasPermission("litebans.checkmute")
                    && viewer.getOpenInventory().getTopInventory() == inv) renderStatus(inv, values, result);
        });
    }

    private void renderStatus(Inventory inv, Map<String, String> values, MuteStatus status) {
        Map<String, String> fields = new HashMap<>(values);
        fields.put("reason", status.reason()); fields.put("staff", status.staff());
        fields.put("remaining", status.remaining()); fields.put("scope", status.scope());
        String root = "menus.actions.mute-status";
        if (!config().isConfigurationSection(root) || !config().getBoolean(root + ".enabled", true)) return;
        put(inv, config().getInt(root + ".slot", 13),
                item(root + "." + status.state().name().toLowerCase(Locale.ROOT), fields), null);
    }

    private void openUnmuteConfirm(Player viewer, UUID targetUuid) {
        OfflinePlayer target = knownTarget(viewer, targetUuid);
        if (target == null || !plugin.canUnmute(viewer)) return;
        Map<String, String> values = playerValues(target);
        Inventory inv = create(ModPanelHolder.confirm(targetUuid, null, ""), "unmute-confirm", 27, values);
        control(inv, "unmute-confirm.info", values, null);
        control(inv, "unmute-confirm.confirm", values, () -> { plugin.unmuteHelper(viewer, targetUuid); openPlayerActions(viewer, targetUuid); });
        control(inv, "unmute-confirm.cancel", values, () -> openPlayerActions(viewer, targetUuid));
        viewer.openInventory(inv);
    }

    private Map<String, String> choiceValues(OfflinePlayer target, ModerationChoice choice) {
        var preset = choice.custom() ? null : plugin.templates().find(choice.type(), choice.template());
        String duration = preset == null ? label("permanent", "Permanent") : duration(preset.duration());
        if (preset != null && !preset.ladder().isEmpty()) duration = label("ladder", "Escalating") + ": "
                + String.join(" → ", preset.ladder().stream().map(this::duration).toList());
        return Map.of("player", target.getName(), "type", typeName(choice.type()), "reason", choice.reason(),
                "template", choice.custom() ? label("custom", "Custom") : choice.template(), "duration", duration);
    }
    private String duration(String value) {
        if (value.isBlank()) return label("default-duration", "LiteBans default");
        return value.equalsIgnoreCase("permanent") ? label("permanent", "Permanent") : value;
    }
    private String typeName(PunishmentType type) { return label(type.name().toLowerCase(Locale.ROOT), type.name()); }
    private String label(String key, String fallback) { return plugin.getConfig().getString("labels." + key, fallback); }

    @EventHandler public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof ModPanelHolder holder) || holder.helper() != helper) return;
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) return;
        if (!allowed(player)) { player.closeInventory(); return; }
        if (event.getClick() != ClickType.LEFT && event.getClick() != ClickType.RIGHT) return;
        if (player.getOpenInventory().getTopInventory() != holder.getInventory()) return;
        if (event.getRawSlot() < 0 || event.getRawSlot() >= holder.getInventory().getSize()) return;
        if (holder.click(event.getRawSlot())) plugin.play(player,
                holder.screen() == ModPanelHolder.Screen.CONFIRM ? "sounds.confirm" : "sounds.click");
    }
    @EventHandler public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof ModPanelHolder) event.setCancelled(true);
    }

    private List<OfflinePlayer> filteredPlayers(Player viewer, String search, Filter filter) {
        String needle = search == null ? "" : search.toLowerCase(Locale.ROOT).trim();
        Map<UUID, OfflinePlayer> players = new HashMap<>();
        for (Player online : Bukkit.getOnlinePlayers()) players.put(online.getUniqueId(), online);
        // Avoid scanning offline files while browsing online players.
        if (!needle.isBlank() && (filter == Filter.ALL || filter == Filter.OFFLINE))
            for (OfflinePlayer offline : Bukkit.getOfflinePlayers()) players.putIfAbsent(offline.getUniqueId(), offline);
        return players.values().stream().filter(p -> p.getName() != null && p.getName().toLowerCase(Locale.ROOT).contains(needle))
                .filter(p -> visibleTo(viewer, p))
                .filter(p -> switch (filter) { case ALL -> true; case ONLINE -> p.isOnline(); case OFFLINE -> !p.isOnline();
                    case FROZEN -> p.getPlayer() != null && plugin.frozen(p.getPlayer()); })
                .sorted(Comparator.comparing(OfflinePlayer::getName, String.CASE_INSENSITIVE_ORDER)).toList();
    }
    /**
     * The helper panel only shows players the helper can actually see, so a
     * vanished staff member is neither listed nor reachable by exact name. An
     * unseen online player is treated as unknown rather than as offline,
     * because the actions screen would otherwise show their live status and
     * location. The moderator panel keeps its full roster.
     */
    private boolean visibleTo(Player viewer, OfflinePlayer target) {
        if (!helper || viewer == null) return true;
        Player online = target.getPlayer();
        return online == null || online.getUniqueId().equals(viewer.getUniqueId()) || viewer.canSee(online);
    }
    private OfflinePlayer knownTarget(Player moderator, UUID id) {
        OfflinePlayer target = Bukkit.getOfflinePlayer(id);
        if (target.getName() != null && !target.getName().isBlank() && visibleTo(moderator, target)) return target;
        plugin.message(moderator, "player-not-found", Map.of()); returnToPlayers(moderator); return null;
    }
    private Player online(Player moderator, UUID id) {
        Player player = Bukkit.getPlayer(id);
        if (player == null) plugin.message(moderator, "player-offline", Map.of());
        return player;
    }
    private Map<String, String> playerValues(OfflinePlayer player) {
        Player online = player.getPlayer();
        return Map.of("player", Objects.requireNonNullElse(player.getName(), label("unknown", "Unknown player")),
                "status", label(online == null ? "offline" : "online", online == null ? "Offline" : "Online"),
                "world", online == null ? "-" : online.getWorld().getName(), "ping", online == null ? "-" : "" + online.getPing(),
                "x", online == null ? "-" : "" + online.getLocation().getBlockX(), "y", online == null ? "-" : "" + online.getLocation().getBlockY(),
                "z", online == null ? "-" : "" + online.getLocation().getBlockZ(),
                "frozen", label(online != null && plugin.frozen(online) ? "yes" : "no", online != null && plugin.frozen(online) ? "Yes" : "No"));
    }
    private ItemStack playerItem(OfflinePlayer player) {
        ItemStack stack = item("menus.players.player-item", playerValues(player), Material.PLAYER_HEAD);
        if (stack.getItemMeta() instanceof SkullMeta skull) { PlayerHeads.applyCachedSkin(skull, player); stack.setItemMeta(skull); }
        return stack;
    }
    private Inventory create(ModPanelHolder holder, String screen, int fallbackSize, Map<String, String> values) {
        String root = "menus." + screen;
        holder.helper(helper);
        Inventory inv = Bukkit.createInventory(holder, config().getInt(root + ".size", fallbackSize),
                ConfigText.parse(config().getString(root + ".title", "&8Mod Panel"), values));
        holder.setInventory(inv);
        if (config().getBoolean(root + ".filler.enabled", false))
            for (int slot = 0; slot < inv.getSize(); slot++) inv.setItem(slot, item(root + ".filler", Map.of()));
        return inv;
    }
    private void action(Inventory inv, Player viewer, String action, Map<String, String> values, Runnable callback) {
        if (helper ? action.equals("mute") && viewer.hasPermission("litebans.mute") : viewer.hasPermission("shotzokcore.modpanel." + action)) control(inv, "actions." + action, values, callback);
    }
    private void control(Inventory inv, String path, Map<String, String> values, Runnable callback) {
        String root = "menus." + path;
        if (!config().isConfigurationSection(root) || !config().getBoolean(root + ".enabled", true)) return;
        put(inv, config().getInt(root + ".slot", -1), item(root, values), callback);
    }
    private void put(Inventory inv, int slot, ItemStack item, Runnable action) {
        if (slot < 0 || slot >= inv.getSize()) return;
        ModPanelHolder holder = (ModPanelHolder) inv.getHolder();
        holder.unbind(slot); inv.setItem(slot, item);
        if (action != null) holder.bind(slot, action);
    }
    private ItemStack item(String path, Map<String, String> values) { return item(path, values, Material.PAPER); }
    private ItemStack item(String path, Map<String, String> values, Material fallback) {
        Material material = Material.matchMaterial(config().getString(path + ".material", fallback.name()));
        ItemStack stack = new ItemStack(material == null ? fallback : material);
        var meta = stack.getItemMeta();
        meta.displayName(ConfigText.item(config().getString(path + ".name", "&f%player%"), values));
        meta.lore(config().getStringList(path + ".lore").stream().filter(line -> !line.isEmpty()).map(line -> ConfigText.item(line, values)).toList());
        stack.setItemMeta(meta); return stack;
    }
    private List<Integer> slots(String path) { return config().getIntegerList(path); }
}
