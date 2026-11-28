package com.shotzok.modpanel.sign;

import com.shotzok.modpanel.ShotzokModPanelPlugin;
import com.shotzok.modpanel.sign.SignModerationFilter.Action;
import com.shotzok.modpanel.sign.SignModerationFilter.Detection;
import com.shotzok.modpanel.sign.SignModerationFilter.Rule;
import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.view.AnvilView;

/** Censors a complete sign side before dispatching one moderation template. */
public final class SignModerationListener implements Listener {
    private static final PlainTextComponentSerializer PLAIN =
            PlainTextComponentSerializer.plainText();
    private static final long DUPLICATE_WINDOW_NANOS = TimeUnit.SECONDS.toNanos(5);
    private static final int ANVIL_RESULT_SLOT = 2;

    private final ShotzokModPanelPlugin module;
    private final Map<IncidentKey, Long> recentIncidents = new HashMap<>();
    private Policy policy = Policy.disabled();

    public SignModerationListener(ShotzokModPanelPlugin module) {
        this.module = module;
    }

    public void reload(YamlConfiguration config) {
        ConfigurationSection root = config.getConfigurationSection("sign-moderation");
        if (root == null) {
            this.policy = Policy.disabled();
            return;
        }
        List<Rule> rules = new ArrayList<>();
        ConfigurationSection configuredRules = root.getConfigurationSection("rules");
        if (configuredRules != null) {
            for (String id : configuredRules.getKeys(false)) {
                String path = id + ".";
                rules.add(new Rule(
                        id,
                        configuredRules.getBoolean(path + "enabled", true),
                        configuredRules.getInt(path + "priority", 0),
                        Detection.valueOf(configuredRules.getString(
                                path + "detection", "TERMS").toUpperCase(Locale.ROOT)),
                        Action.valueOf(configuredRules.getString(
                                path + "action", "MUTE").toUpperCase(Locale.ROOT)),
                        configuredRules.getString(path + "template", ""),
                        configuredRules.getStringList(path + "terms")));
            }
        }
        this.policy = new Policy(
                root.getBoolean("enabled", false),
                root.getString("bypass-permission",
                        "shotzokcore.signmoderation.bypass"),
                root.getString("notify-permission",
                        "shotzokcore.signmoderation.notify"),
                root.getString("replacement", "[censored]"),
                allowedHosts(root.getStringList("advertising-allowed-hosts")),
                List.copyOf(rules));
    }

    private List<String> allowedHosts(List<String> configured) {
        List<String> hosts = new ArrayList<>(configured);
        File links = new File(module.bukkitPlugin().getDataFolder(), "links.yml");
        if (links.isFile()) {
            hosts.addAll(serverHosts(YamlConfiguration.loadConfiguration(links)));
        }
        return hosts;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onSignChange(SignChangeEvent event) {
        Policy current = policy;
        Player player = event.getPlayer();
        if (!current.enabled()
                || (!current.bypassPermission().isBlank()
                && player.hasPermission(current.bypassPermission()))) {
            return;
        }

        SignModerationFilter filter = new SignModerationFilter(
                current.rules(), current.replacement(), current.allowedHosts());
        Set<Rule> triggered = new LinkedHashSet<>();
        for (int line = 0; line < event.lines().size(); line++) {
            String original = PLAIN.serialize(event.line(line));
            SignModerationFilter.Result result = filter.filter(original);
            if (!result.matched()) {
                continue;
            }
            triggered.addAll(result.triggeredRules());
        }
        Rule selected = triggered.stream()
                .max(Comparator.comparingInt(Rule::priority))
                .orElse(null);
        if (selected == null) {
            return;
        }
        censorSide(event, current.replacement());

        Location location = event.getBlock().getLocation();
        IncidentKey key = new IncidentKey(
                player.getUniqueId(), location.getWorld().getUID(),
                location.getBlockX(), location.getBlockY(), location.getBlockZ(),
                selected.id());
        if (duplicate(key)) {
            return;
        }

        String incident = UUID.randomUUID().toString();
        Map<String, String> replacements = replacements(
                player, location, event.getSide().name(), selected, incident);
        sendConfigured(player, "player-notice", replacements);
        notifyStaff(replacements);
        module.bukkitPlugin().getLogger().warning(auditLine(
                "DETECTED", player, location, event.getSide().name(),
                selected, incident));

        String playerName = player.getName();
        UUID playerId = player.getUniqueId();
        Bukkit.getScheduler().runTask(module.bukkitPlugin(), () ->
                punish(playerName, playerId, selected, incident, location,
                        event.getSide().name()));
    }

    /**
     * Applies the same owner-managed rules to real block anvils. Virtual
     * plugin anvils are deliberately excluded because their rename field is
     * used as a search box rather than as an item name.
     *
     * <p>The name is judged only when the player takes the renamed result.
     * {@code PrepareAnvilEvent} fires on every keystroke, so judging there
     * punished half-typed prefixes of harmless words and could issue a mute
     * for a name the player never actually created.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onAnvilResultTake(InventoryClickEvent event) {
        if (!(event.getView() instanceof AnvilView anvil)
                || !takesAnvilResult(event.getRawSlot(), event.getAction())) {
            return;
        }
        Policy current = policy;
        if (!(event.getWhoClicked() instanceof Player player)
                || !current.enabled()
                || (!current.bypassPermission().isBlank()
                && player.hasPermission(current.bypassPermission()))) {
            return;
        }
        Location location = anvil.getTopInventory().getLocation();
        ItemStack input = anvil.getTopInventory().getItem(0);
        ItemStack output = anvil.getTopInventory().getItem(ANVIL_RESULT_SLOT);
        String renameText = anvil.getRenameText();
        if (location == null || location.getWorld() == null
                || input == null || input.getType().isAir()
                || output == null || output.getType().isAir()
                || renameText == null || renameText.isBlank()) {
            return;
        }

        SignModerationFilter.Result result = new SignModerationFilter(
                current.rules(), current.replacement(), current.allowedHosts())
                .filter(renameText);
        Rule selected = highestPriority(result.triggeredRules());
        if (selected == null) {
            return;
        }
        event.setCancelled(true);
        anvil.getTopInventory().setItem(ANVIL_RESULT_SLOT, null);

        IncidentKey key = new IncidentKey(
                player.getUniqueId(), location.getWorld().getUID(),
                location.getBlockX(), location.getBlockY(), location.getBlockZ(),
                selected.id());
        if (duplicate(key)) {
            return;
        }

        String incident = UUID.randomUUID().toString();
        String context = "ITEM_RENAME";
        Map<String, String> replacements = replacements(
                player, location, context, selected, incident);
        sendConfigured(player, "rename-player-notice", "player-notice",
                replacements);
        notifyStaff("rename-staff-alert", "staff-alert", replacements);
        module.bukkitPlugin().getLogger().warning(auditLine(
                "DETECTED", player, location, context, selected, incident));

        String playerName = player.getName();
        UUID playerId = player.getUniqueId();
        Bukkit.getScheduler().runTask(module.bukkitPlugin(), () ->
                punish(playerName, playerId, selected, incident, location,
                        context));
    }

    /**
     * Whether a click can move the anvil result out of the anvil. Every click
     * on the result slot does (pickup, shift-click, hotbar swap, drop), and a
     * double-click collect can gather from it without touching the slot.
     */
    static boolean takesAnvilResult(int rawSlot, InventoryAction action) {
        return rawSlot == ANVIL_RESULT_SLOT || action == InventoryAction.COLLECT_TO_CURSOR;
    }

    /**
     * The server's own website and store hosts from {@code links.yml}. They are
     * allowed automatically so players can advertise this server itself. The
     * Discord link is deliberately excluded: its host ({@code discord.gg}) is
     * shared by every server, and allowing it would allow all invites.
     */
    static List<String> serverHosts(YamlConfiguration links) {
        if (links == null) {
            return List.of();
        }
        List<String> hosts = new ArrayList<>();
        for (String key : List.of("website", "store")) {
            String url = links.getString("links." + key + ".url", "");
            if (url != null && !url.isBlank()) {
                hosts.add(url);
            }
        }
        return List.copyOf(hosts);
    }

    static Rule highestPriority(List<Rule> rules) {
        return rules.stream()
                .max(Comparator.comparingInt(Rule::priority))
                .orElse(null);
    }

    static void censorSide(SignChangeEvent event, String replacement) {
        int lines = event.lines().size();
        for (int line = 0; line < lines; line++) {
            event.line(line, Component.empty());
        }
        if (lines > 0 && replacement != null && !replacement.isBlank()) {
            event.line(0, Component.text(replacement));
        }
    }

    private void punish(
            String playerName,
            UUID playerId,
            Rule rule,
            String incident,
            Location location,
            String side
    ) {
        YamlConfiguration config = module.getConfig();
        var type = rule.action() == Action.BAN
                ? com.shotzok.modpanel.ModPanelHolder.PunishmentType.BAN
                : com.shotzok.modpanel.ModPanelHolder.PunishmentType.MUTE;
        if (!module.templateAvailable(type, rule.template())) {
            module.bukkitPlugin().getLogger().severe(auditLine(
                    "TEMPLATE_UNAVAILABLE", playerName, playerId, location, side, rule, incident));
            return;
        }
        String path = rule.action() == Action.BAN
                ? "litebans.ban-command" : "litebans.mute-command";
        String command = config.getString(path, "");
        if (command == null || command.isBlank()) {
            module.bukkitPlugin().getLogger().severe(auditLine(
                    "COMMAND_MISSING", playerName, playerId, location, side,
                    rule, incident));
            return;
        }
        String resolved = command
                .replace("%player%", playerName)
                .replace("%uuid%", playerId.toString())
                .replace("%reason%", rule.template())
                .replace("%staff%", "CONSOLE");
        boolean accepted;
        try {
            accepted = Bukkit.dispatchCommand(Bukkit.getConsoleSender(), resolved);
        } catch (RuntimeException exception) {
            module.bukkitPlugin().getLogger().severe(auditLine(
                    "COMMAND_ERROR", playerName, playerId, location, side,
                    rule, incident) + " error="
                    + exception.getClass().getSimpleName());
            return;
        }
        module.bukkitPlugin().getLogger().log(
                accepted ? java.util.logging.Level.WARNING
                        : java.util.logging.Level.SEVERE,
                auditLine(accepted ? "COMMAND_ACCEPTED" : "COMMAND_REJECTED",
                        playerName, playerId, location, side, rule, incident));
    }

    private boolean duplicate(IncidentKey key) {
        long now = System.nanoTime();
        recentIncidents.entrySet().removeIf(entry ->
                now - entry.getValue() > DUPLICATE_WINDOW_NANOS);
        Long previous = recentIncidents.put(key, now);
        return previous != null && now - previous <= DUPLICATE_WINDOW_NANOS;
    }

    private void notifyStaff(Map<String, String> replacements) {
        notifyStaff("staff-alert", "staff-alert", replacements);
    }

    private void notifyStaff(
            String messageKey,
            String fallbackKey,
            Map<String, String> replacements
    ) {
        String message = module.getConfig().getString(
                "sign-moderation.messages." + messageKey,
                module.getConfig().getString(
                        "sign-moderation.messages." + fallbackKey, ""));
        if (message == null || message.isBlank()) {
            return;
        }
        Component rendered = module.component(module.replace(message, replacements));
        module.bukkitPlugin().getServer().getConsoleSender().sendMessage(rendered);
        String permission = policy.notifyPermission();
        for (Player staff : Bukkit.getOnlinePlayers()) {
            if (permission.isBlank() || staff.hasPermission(permission)) {
                staff.sendMessage(rendered);
            }
        }
    }

    private void sendConfigured(
            Player player,
            String key,
            Map<String, String> replacements
    ) {
        sendConfigured(player, key, key, replacements);
    }

    private void sendConfigured(
            Player player,
            String key,
            String fallbackKey,
            Map<String, String> replacements
    ) {
        String message = module.getConfig().getString(
                "sign-moderation.messages." + key,
                module.getConfig().getString(
                        "sign-moderation.messages." + fallbackKey, ""));
        if (message != null && !message.isBlank()) {
            player.sendMessage(module.component(module.replace(message, replacements)));
        }
    }

    private static Map<String, String> replacements(
            Player player,
            Location location,
            String side,
            Rule rule,
            String incident
    ) {
        return Map.ofEntries(
                Map.entry("player", player.getName()),
                Map.entry("uuid", player.getUniqueId().toString()),
                Map.entry("world", location.getWorld().getName()),
                Map.entry("x", Integer.toString(location.getBlockX())),
                Map.entry("y", Integer.toString(location.getBlockY())),
                Map.entry("z", Integer.toString(location.getBlockZ())),
                Map.entry("side", side),
                Map.entry("rule", rule.id()),
                Map.entry("action", rule.action().name()),
                Map.entry("template", rule.template()),
                Map.entry("incident", incident));
    }

    private static String auditLine(
            String outcome,
            Player player,
            Location location,
            String side,
            Rule rule,
            String incident
    ) {
        return auditLine(outcome, player.getName(), player.getUniqueId(),
                location, side, rule, incident);
    }

    private static String auditLine(
            String outcome,
            String playerName,
            UUID playerId,
            Location location,
            String side,
            Rule rule,
            String incident
    ) {
        return "[SignModeration] incident=" + incident
                + " outcome=" + outcome
                + " player=" + playerName
                + " uuid=" + playerId
                + " world=" + location.getWorld().getName()
                + " x=" + location.getBlockX()
                + " y=" + location.getBlockY()
                + " z=" + location.getBlockZ()
                + " side=" + side
                + " rule=" + rule.id()
                + " action=" + rule.action()
                + " template=" + rule.template();
    }

    private record Policy(
            boolean enabled,
            String bypassPermission,
            String notifyPermission,
            String replacement,
            List<String> allowedHosts,
            List<Rule> rules
    ) {
        private Policy {
            bypassPermission = bypassPermission == null ? "" : bypassPermission;
            notifyPermission = notifyPermission == null ? "" : notifyPermission;
            replacement = replacement == null ? "" : replacement;
            allowedHosts = List.copyOf(allowedHosts == null ? List.of() : allowedHosts);
            rules = List.copyOf(rules == null ? List.of() : rules);
        }

        static Policy disabled() {
            return new Policy(false, "", "", "", List.of(), List.of());
        }
    }

    private record IncidentKey(
            UUID playerId,
            UUID worldId,
            int x,
            int y,
            int z,
            String rule
    ) {
    }
}
