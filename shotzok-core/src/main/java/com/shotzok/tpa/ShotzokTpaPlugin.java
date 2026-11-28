package com.shotzok.tpa;

import com.shotzok.core.OwnerConfigLoader;
import com.shotzok.core.OwnerConfigProfile;
import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.TeleportMovement;
import com.shotzok.core.message.ConfiguredMessage;
import com.shotzok.core.message.ConfiguredMessageAdapter;
import com.shotzok.core.message.ConfiguredMessageDispatcher;
import com.shotzok.core.message.MessageDelivery;
import com.shotzok.core.sound.ConfiguredSound;
import com.shotzok.core.sound.ConfiguredSoundAdapter;
import com.shotzok.core.text.ConfigText;
import com.shotzok.core.text.ConfiguredLore;
import com.shotzok.tpa.TpaMenuHolder.Stage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.scheduler.BukkitTask;

public final class ShotzokTpaPlugin implements Listener {
    private final ShotzokCorePlugin plugin;
    private final OwnerConfigLoader configLoader;
    private final TpaRequestInbox requestInbox = new TpaRequestInbox();
    private final Map<UUID, UUID> outgoingTargetByRequester = new HashMap<>();
    private final Map<UUID, Long> cooldowns = new HashMap<>();
    private final Map<UUID, TpaWarmup> warmupsByMovingPlayer = new HashMap<>();
    private YamlConfiguration config;
    private Map<String, ConfiguredMessage> configuredMessages = Map.of();
    private Map<String, ConfiguredSound> configuredSounds = Map.of();
    private boolean canonicalPresentation;
    private TpaComposerDialog composerDialog;
    private TpaComposerMenu composerMenu;

    public ShotzokTpaPlugin(ShotzokCorePlugin plugin) {
        this.plugin = plugin;
        this.configLoader = new OwnerConfigLoader(
                plugin,
                OwnerConfigProfile.TPA,
                ShotzokTpaPlugin::migrateConfig);
    }

    public void onEnable() {
        initializeConfig();
        this.composerDialog = new TpaComposerDialog(this);
        this.composerMenu = new TpaComposerMenu(this);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getPluginManager().registerEvents(composerMenu, plugin);
    }

    public void onDisable() {
        warmupsByMovingPlayer.values().forEach(TpaWarmup::cancelTask);
        warmupsByMovingPlayer.clear();
        requestInbox.clear();
        outgoingTargetByRequester.clear();
        cooldowns.clear();
    }

    public boolean onCommand(CommandSender sender, String commandName, String[] args) {
        if (args.length == 1 && args[0].equalsIgnoreCase("reload") && sender.hasPermission("shotzokcore.tpa.reload")) {
            if (!reloadConfigSafely()) {
                return true;
            }
            message(sender, "reloaded", Map.of());
            return true;
        }
        if (!(sender instanceof Player player)) {
            message(sender, "player-only", Map.of());
            return true;
        }
        if (!config.getBoolean("enabled", true)) {
            message(player, "no-permission", Map.of());
            return true;
        }
        return switch (commandName.toLowerCase(Locale.ROOT)) {
            case "tpa" -> requestCommand(player, TpaType.TPA, args);
            case "tpahere" -> requestCommand(player, TpaType.TPA_HERE, args);
            case "tpaccept" -> acceptCommand(player, args);
            case "tpdeny" -> denyCommand(player, args);
            case "tpacancel" -> cancelCommand(player);
            default -> false;
        };
    }

    public List<String> onTabComplete(CommandSender sender, String commandName, String[] args) {
        if (args.length != 1) {
            return List.of();
        }
        if (commandName.equalsIgnoreCase("tpacancel")) {
            // Takes no argument: there is only ever one outgoing request.
            return List.of();
        }
        String prefix = args[0].toLowerCase(Locale.ROOT);
        List<String> names = new ArrayList<>();
        if ((commandName.equalsIgnoreCase("tpa") || commandName.equalsIgnoreCase("tpahere"))
                && sender.hasPermission("shotzokcore.tpa.reload")
                && "reload".startsWith(prefix)) {
            names.add("reload");
        }
        if (commandName.equalsIgnoreCase("tpaccept") || commandName.equalsIgnoreCase("tpdeny")) {
            if (sender instanceof Player target) {
                long now = System.currentTimeMillis();
                requestInbox.requests(target.getUniqueId()).stream()
                        .filter(request -> !request.expired(now))
                        .map(request -> plugin.getServer().getPlayer(request.requester()))
                        .filter(java.util.Objects::nonNull)
                        .map(Player::getName)
                        .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(prefix))
                        .sorted(String.CASE_INSENSITIVE_ORDER)
                        .forEach(names::add);
            }
        } else {
            plugin.getServer().getOnlinePlayers().stream()
                    .filter(player -> sender != player)
                    .filter(player -> !(sender instanceof Player viewer)
                            || TpaVisibility.reachable(viewer, player))
                    .map(Player::getName)
                    .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(prefix))
                    .sorted(String.CASE_INSENSITIVE_ORDER)
                    .forEach(names::add);
        }
        return names;
    }

    private boolean requestCommand(Player requester, TpaType type, String[] args) {
        String permission = type == TpaType.TPA ? "shotzokcore.tpa.use" : "shotzokcore.tpahere.use";
        if (!requester.hasPermission(permission)) {
            message(requester, "no-permission", Map.of());
            return true;
        }
        if (args.length == 0 || (args.length == 1 && args[0].equalsIgnoreCase("__menu"))) {
            openComposer(requester, type);
            return true;
        }
        if (args.length != 1) {
            message(requester, type == TpaType.TPA ? "usage-tpa" : "usage-tpahere", Map.of());
            return true;
        }
        beginRequest(requester, type, args[0]);
        return true;
    }

    void beginRequest(Player requester, TpaType type, String rawTargetName) {
        String permission = type == TpaType.TPA ? "shotzokcore.tpa.use" : "shotzokcore.tpahere.use";
        if (!requester.hasPermission(permission)) {
            message(requester, "no-permission", Map.of());
            return;
        }
        String targetName = rawTargetName == null ? "" : rawTargetName.trim();
        Player target = plugin.getServer().getPlayerExact(targetName);
        if (!validPlayers(requester, target, targetName)) {
            return;
        }
        if (!canStartRequest(requester, target, type)) {
            return;
        }
        TpaDestinationSafety.Result safety = destinationSafety(requester, target, type);
        if (shouldOpenConfirmation(
                plugin.outgoingTpaConfirmationEnabled(requester.getUniqueId()),
                safety)) {
            openMenu(requester, target, type, Stage.OUTGOING, null);
        } else {
            sendRequest(requester, target, type);
        }
    }

    private void openComposer(Player player, TpaType initialType) {
        if (plugin.shouldUseDialog(player)) {
            try {
                composerDialog.open(player, initialType);
                return;
            } catch (RuntimeException exception) {
                plugin.getLogger().warning("Could not open TPA composer dialog for " + player.getName() + "; using chest fallback: " + exception.getMessage());
            }
        }
        composerMenu.open(player, initialType);
    }

    private boolean acceptCommand(Player target, String[] args) {
        if (!target.hasPermission("shotzokcore.tpa.accept")) {
            message(target, "no-permission", Map.of());
            return true;
        }
        List<TpaRequest> active = activeRequests(target);
        TpaRequest request = args.length == 0
                ? latest(active)
                : requestFor(target, args[0]);
        if (request == null) {
            message(target, "no-request", Map.of());
            return true;
        }
        Player requester = plugin.getServer().getPlayer(request.requester());
        if (requester == null) {
            remove(request);
            message(target, "requester-offline", Map.of());
            return true;
        }
        TpaDestinationSafety.Result safety = destinationSafety(requester, target, request.type());
        if (shouldOpenConfirmation(
                plugin.incomingTpaConfirmationEnabled(target.getUniqueId()),
                safety)) {
            openMenu(target, requester, request.type(), Stage.INCOMING, request.id());
        } else {
            complete(request, target);
        }
        return true;
    }

    private boolean denyCommand(Player target, String[] args) {
        if (!target.hasPermission("shotzokcore.tpa.accept")) {
            message(target, "no-permission", Map.of());
            return true;
        }
        List<TpaRequest> active = activeRequests(target);
        TpaRequest request = args.length == 0
                ? latest(active)
                : requestFor(target, args[0]);
        if (request == null) {
            message(target, "no-request", Map.of());
            return true;
        }
        deny(request, target);
        return true;
    }

    private boolean validPlayers(Player requester, Player target, String input) {
        // A vanished target is indistinguishable from an offline one.
        if (!TpaVisibility.reachable(requester, target)) {
            message(requester, "player-not-found", Map.of("player", input));
            return false;
        }
        if (requester.getUniqueId().equals(target.getUniqueId())) {
            message(requester, "self", Map.of());
            return false;
        }
        return true;
    }

    private boolean canStartRequest(Player requester, Player target, TpaType type) {
        if (plugin.isIgnoring(target.getUniqueId(), requester.getUniqueId())) {
            message(requester, "target-disabled", Map.of(
                    "player", target.getName(),
                    "type", type == TpaType.TPA ? "TPA" : "TPAHere"));
            return false;
        }
        boolean accepts = TpaReceptionPolicy.accepts(
                type,
                plugin.receiveTpaRequests(target.getUniqueId()),
                plugin.receiveTpaHereRequests(target.getUniqueId()));
        if (!accepts) {
            message(requester, "target-disabled", Map.of(
                    "player", target.getName(),
                    "type", type == TpaType.TPA ? "TPA" : "TPAHere"));
            return false;
        }
        long remaining = cooldownRemaining(requester);
        if (remaining > 0L) {
            message(requester, "cooldown", Map.of("seconds", String.valueOf(remaining)));
            return false;
        }
        if (outgoingTargetByRequester.containsKey(requester.getUniqueId())) {
            message(requester, "already-sent", Map.of());
            return false;
        }
        double cost = cost();
        double balance = plugin.keyBalance(requester, currency());
        if (balance < cost) {
            message(requester, "not-enough", Map.of("cost", format(cost), "balance", format(balance)));
            return false;
        }
        return true;
    }

    private void sendRequest(Player requester, Player target, TpaType type) {
        if (!validPlayers(requester, target, target.getName()) || !canStartRequest(requester, target, type)) {
            return;
        }
        long expiresAt = System.currentTimeMillis() + Math.max(1, config.getInt("requests.expire-seconds", 60)) * 1000L;
        TpaRequest request = new TpaRequest(UUID.randomUUID(), requester.getUniqueId(), target.getUniqueId(), type, expiresAt);
        requestInbox.add(request);
        outgoingTargetByRequester.put(requester.getUniqueId(), target.getUniqueId());
        int cooldownSeconds = cooldownSeconds(requester);
        if (cooldownSeconds > 0) {
            cooldowns.put(requester.getUniqueId(), System.currentTimeMillis() + cooldownSeconds * 1000L);
        }
        TpaDestinationSafety.Result safety = destinationSafety(requester, target, type);
        Map<String, String> replacements = replacements(requester, target, type, safety);
        message(requester, type == TpaType.TPA ? "sent-tpa" : "sent-tpahere", replacements);
        play(requester, "sounds.request-sent");
        play(target, "sounds.request-received");

        boolean autoAccept = plugin.tpaAutoAcceptEnabled(target.getUniqueId());
        boolean onlySafe = config.getBoolean("safety.auto-accept-only-safe", true);
        if (TpaAutoAcceptPolicy.shouldAccept(autoAccept, safety.safe(), onlySafe)) {
            complete(request, target);
            return;
        }
        sendIncomingMessage(target, requester, request);

        long delayTicks = Math.max(1L, config.getInt("requests.expire-seconds", 60)) * 20L;
        Bukkit.getScheduler().runTaskLater(plugin, () -> expireIfCurrent(request), delayTicks);
    }

    private void sendIncomingMessage(Player target, Player requester, TpaRequest request) {
        String key = request.type() == TpaType.TPA ? "incoming-tpa" : "incoming-tpahere";
        ConfiguredMessage configured = prefixedMessage(key);
        if (!configured.sendsPacket()) {
            return;
        }
        Map<String, String> replacements = replacements(
                requester,
                target,
                request.type(),
                destinationSafety(requester, target, request.type()),
                requester.getName());
        boolean chatEnabled = plugin.tpaChatMessagesEnabled(target.getUniqueId());
        if (configured.delivery() != MessageDelivery.CHAT) {
            ConfiguredMessageDispatcher.send(
                    target, configured, replacements, chatEnabled);
            return;
        }
        Component base = configured.render(replacements);
        /*
         * A chat-delivered request is also mirrored to the action bar. Only the
         * chat branch builds the clickable accept and deny buttons, so before
         * this an owner had to choose between the buttons and any heads-up at
         * all - and a request could scroll away unseen.
         *
         * The mirror is deliberately not gated on the chat preference: that
         * setting exists to keep TPA out of a player's chat, not to stop them
         * being told someone is asking to teleport. Turning it off now leaves
         * the action bar and drops only the chat line.
         */
        if (config.getBoolean("requests.mirror-incoming-to-actionbar", true)) {
            target.sendActionBar(base);
        }
        if (!chatEnabled) {
            return;
        }
        Component accept = component(config.getString("chat-buttons.accept", "&a&l[ACCEPT]"))
                .clickEvent(ClickEvent.runCommand("/tpaccept " + requester.getName()))
                .hoverEvent(HoverEvent.showText(component(config.getString("chat-buttons.accept-hover", "&7Accept request."))));
        Component deny = component(config.getString("chat-buttons.deny", "&c&l[DENY]"))
                .clickEvent(ClickEvent.runCommand("/tpdeny " + requester.getName()))
                .hoverEvent(HoverEvent.showText(component(config.getString("chat-buttons.deny-hover", "&7Deny request."))));
        target.sendMessage(base.append(Component.space()).append(accept).append(Component.space()).append(deny));
    }

    private TpaRequest requestFor(Player target, String requesterName) {
        if (requesterName == null || requesterName.isBlank()) {
            List<TpaRequest> active = activeRequests(target);
            return active.size() == 1 ? active.getFirst() : null;
        }
        return activeRequests(target).stream()
                .filter(request -> {
                    String name = plugin.getServer().getOfflinePlayer(request.requester()).getName();
                    return name != null && name.equalsIgnoreCase(requesterName);
                })
                .findFirst()
                .orElse(null);
    }

    private List<TpaRequest> activeRequests(Player target) {
        List<TpaRequest> active = new ArrayList<>();
        for (TpaRequest request : requestInbox.requests(target.getUniqueId())) {
            TpaRequest current = current(request);
            if (current != null) {
                active.add(current);
            }
        }
        return active;
    }

    private TpaRequest latest(List<TpaRequest> requests) {
        return requests.isEmpty() ? null : requests.getLast();
    }

    private TpaRequest current(TpaRequest request) {
        if (request == null) {
            return null;
        }
        if (!request.expired(System.currentTimeMillis())) {
            return request;
        }
        expireIfCurrent(request);
        return null;
    }

    private void complete(TpaRequest request, Player acceptingTarget) {
        TpaRequest current = current(requestInbox.get(request.target(), request.requester()));
        if (current == null || !current.id().equals(request.id()) || !acceptingTarget.getUniqueId().equals(request.target())) {
            message(acceptingTarget, "no-request", Map.of());
            return;
        }
        Player requester = plugin.getServer().getPlayer(request.requester());
        if (requester == null || !requester.isOnline()) {
            remove(request);
            message(acceptingTarget, "requester-offline", Map.of());
            return;
        }
        if (plugin.isIgnoring(
                acceptingTarget.getUniqueId(), requester.getUniqueId())) {
            remove(request);
            message(acceptingTarget, "no-request", Map.of());
            return;
        }
        /*
         * The target may have vanished after the request was sent. Accepting
         * (manually or through auto-accept) would then move a player onto a
         * hidden one, or pull them to it, so the request lapses exactly as if
         * the target had gone offline.
         */
        if (!TpaVisibility.reachable(requester, acceptingTarget)) {
            remove(request);
            message(acceptingTarget, "no-request", Map.of());
            message(requester, "target-offline", Map.of());
            return;
        }
        TpaRoute route = TpaRoute.forRequest(request);
        Player moving = plugin.getServer().getPlayer(route.movingPlayer());
        Player destinationPlayer = plugin.getServer().getPlayer(route.destinationPlayer());
        if (moving == null || destinationPlayer == null) {
            remove(request);
            message(requester, "teleport-failed", Map.of());
            message(acceptingTarget, "teleport-failed", Map.of());
            return;
        }
        if (warmupsByMovingPlayer.containsKey(moving.getUniqueId())) {
            message(acceptingTarget, "already-teleporting", Map.of());
            return;
        }

        Location approvedDestination = destinationPlayer.getLocation().clone();
        TpaDestinationSafety.Result approvedSafety = assess(approvedDestination);
        remove(request);
        /*
         * Acknowledge the acceptance now rather than after the warmup. Waiting
         * meant a player pressed accept and got no feedback at all for the
         * whole countdown, which reads as the command having been ignored.
         */
        message(acceptingTarget, "accepted-target", Map.of(
                "player", requester.getName(), "cost", format(cost())));
        int seconds = Math.max(0, config.getInt("teleport.warmup-seconds", 5));
        if (seconds > 0) {
            startWarmup(requester, acceptingTarget, moving, destinationPlayer, seconds,
                    approvedDestination, approvedSafety);
            return;
        }
        executeTeleport(requester, acceptingTarget, moving, destinationPlayer, approvedDestination, approvedSafety);
    }

    private void startWarmup(
            Player requester,
            Player acceptingTarget,
            Player moving,
            Player destinationPlayer,
            int seconds,
            Location approvedDestination,
            TpaDestinationSafety.Result approvedSafety
    ) {
        TpaWarmup warmup = new TpaWarmup(
                requester.getUniqueId(),
                acceptingTarget.getUniqueId(),
                moving.getUniqueId(),
                destinationPlayer.getUniqueId(),
                moving.getLocation(),
                seconds);
        warmupsByMovingPlayer.put(moving.getUniqueId(), warmup);
        warmup.task(Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            if (warmupsByMovingPlayer.get(warmup.movingPlayer()) != warmup) {
                warmup.cancelTask();
                return;
            }
            Player onlineRequester = Bukkit.getPlayer(warmup.requester());
            Player onlineTarget = Bukkit.getPlayer(warmup.acceptingTarget());
            Player onlineMoving = Bukkit.getPlayer(warmup.movingPlayer());
            Player onlineDestination = Bukkit.getPlayer(warmup.destinationPlayer());
            if (onlineRequester == null || onlineTarget == null
                    || onlineMoving == null || onlineDestination == null) {
                cancelWarmup(warmup, "warmup-cancelled-offline");
                return;
            }
            if (warmup.remainingSeconds() <= 0) {
                finishWarmup(warmup);
                executeTeleport(
                        onlineRequester, onlineTarget, onlineMoving, onlineDestination,
                        approvedDestination, approvedSafety);
                return;
            }
            message(onlineMoving, "warmup", Map.of(
                    "seconds", String.valueOf(warmup.remainingSeconds())));
            play(onlineMoving, "sounds.countdown");
            warmup.decrement();
        }, 0L, 20L));
    }

    private void executeTeleport(
            Player requester,
            Player acceptingTarget,
            Player moving,
            Player destinationPlayer,
            Location approvedDestination,
            TpaDestinationSafety.Result approvedSafety
    ) {
        /*
         * The target may have vanished during the warmup. Re-check before anything is
         * charged, so no refund is ever needed and nobody is moved onto or pulled to a
         * hidden player. The requester sees the same "target-offline" as a target that
         * vanished before accepting; the (now hidden) target is told the teleport failed.
         */
        if (!TpaVisibility.reachable(requester, acceptingTarget)) {
            message(acceptingTarget, "teleport-failed", Map.of());
            message(requester, "target-offline", Map.of());
            return;
        }
        Location destination = destinationPlayer.getLocation().clone();
        TpaDestinationSafety.Result safety = assess(destination);
        // An unsafe confirmation authorizes that place and warning, not a later trap.
        if (!safety.safe() && (approvedSafety.safe()
                || !safety.reasonKey().equals(approvedSafety.reasonKey())
                || !sameDestinationBlock(approvedDestination, destination))) {
            message(requester, "teleport-failed", Map.of());
            message(acceptingTarget, "teleport-failed", Map.of());
            return;
        }
        double cost = cost();
        if (plugin.keyBalance(requester, currency()) < cost
                || !plugin.withdrawKeys(requester, currency(), cost)) {
            message(requester, "not-enough", Map.of(
                    "cost", format(cost),
                    "balance", format(plugin.keyBalance(requester, currency()))));
            message(acceptingTarget, "requester-no-keys", Map.of());
            return;
        }
        if (!moving.teleport(destination)) {
            if (!plugin.depositKeys(requester, currency(), cost) && cost > 0D) {
                plugin.getLogger().severe("Could not refund " + format(cost) + " " + currency() + " to " + requester.getName() + " after a failed TPA teleport.");
            }
            message(requester, "teleport-failed", Map.of());
            message(acceptingTarget, "teleport-failed", Map.of());
            return;
        }
        plugin.analyticsAction(requester, "tpa-completed");
        // The requester owns the action even for TPAHere, where the target moves.
        // "accepted-target" is not sent here: the player who accepted is told
        // the moment they accept, in complete(), rather than after the warmup.
        // "charged" stays because the cost is only taken now.
        message(requester, "charged", Map.of(
                "cost", format(cost), "player", acceptingTarget.getName()));
        play(requester, "sounds.accepted");
        play(acceptingTarget, "sounds.accepted");
    }

    private static boolean sameDestinationBlock(Location first, Location second) {
        return java.util.Objects.equals(first.getWorld(), second.getWorld())
                && first.getBlockX() == second.getBlockX()
                && first.getBlockY() == second.getBlockY()
                && first.getBlockZ() == second.getBlockZ();
    }

    private void finishWarmup(TpaWarmup warmup) {
        warmupsByMovingPlayer.remove(warmup.movingPlayer(), warmup);
        warmup.cancelTask();
    }

    private void cancelWarmup(TpaWarmup warmup, String messageKey) {
        if (!warmupsByMovingPlayer.remove(warmup.movingPlayer(), warmup)) {
            return;
        }
        warmup.cancelTask();
        Player moving = Bukkit.getPlayer(warmup.movingPlayer());
        if (moving != null) {
            message(moving, messageKey, Map.of());
        }
        Player requester = Bukkit.getPlayer(warmup.requester());
        if (requester != null && requester != moving) {
            message(requester, messageKey, Map.of());
        }
    }

    /**
     * Withdraws the request the player sent, if one is still pending.
     *
     * <p>Only one outgoing request can exist at a time - {@code canStartRequest}
     * refuses a second - so there is no ambiguity about which one this cancels.
     */
    private boolean cancelCommand(Player requester) {
        UUID targetId = outgoingTargetByRequester.get(requester.getUniqueId());
        TpaRequest request = targetId == null
                ? null
                : current(requestInbox.get(targetId, requester.getUniqueId()));
        if (request == null) {
            // Clears a stale marker so a refused "already-sent" cannot outlive
            // the request it was guarding.
            outgoingTargetByRequester.remove(requester.getUniqueId());
            message(requester, "no-request", Map.of());
            return true;
        }
        remove(request);
        Player target = plugin.getServer().getPlayer(request.target());
        message(requester, "cancelled", Map.of(
                "player", target == null ? "Unknown" : target.getName()));
        play(requester, "sounds.denied");
        return true;
    }

    private void deny(TpaRequest request, Player target) {
        remove(request);
        Player requester = plugin.getServer().getPlayer(request.requester());
        if (requester != null) {
            message(requester, "denied-requester", Map.of("player", target.getName()));
            play(requester, "sounds.denied");
        }
        message(target, "denied-target", Map.of("player", requester == null ? "Unknown" : requester.getName()));
        play(target, "sounds.denied");
    }

    private void expireIfCurrent(TpaRequest request) {
        TpaRequest current = requestInbox.get(request.target(), request.requester());
        if (current == null || !current.id().equals(request.id())) {
            return;
        }
        remove(request);
        Player requester = plugin.getServer().getPlayer(request.requester());
        Player target = plugin.getServer().getPlayer(request.target());
        if (requester != null) {
            message(requester, "expired-requester", Map.of("player", target == null ? "Unknown" : target.getName()));
        }
        if (target != null) {
            message(target, "expired-target", Map.of("player", requester == null ? "Unknown" : requester.getName()));
        }
    }

    private void remove(TpaRequest request) {
        requestInbox.remove(request);
        outgoingTargetByRequester.computeIfPresent(request.requester(), (uuid, target) -> target.equals(request.target()) ? null : target);
    }

    private void openMenu(Player viewer, Player other, TpaType type, Stage stage, UUID requestId) {
        String root = stage == Stage.OUTGOING ? "outgoing-confirm-gui" : "incoming-confirm-gui";
        Player requester = stage == Stage.OUTGOING ? viewer : other;
        Player target = stage == Stage.OUTGOING ? other : viewer;
        TpaDestinationSafety.Result safety = destinationSafety(requester, target, type);
        TpaMenuHolder holder = new TpaMenuHolder(
                stage, other.getUniqueId(), type, requestId, safety.reasonKey());
        Map<String, String> replacements = replacements(
                requester,
                target,
                type,
                safety,
                other.getName());
        Inventory inventory = Bukkit.createInventory(
                holder,
                menuSize(root),
                component(config.getString(root + ".title", "&8Confirm"), replacements));
        holder.setInventory(inventory);
        fill(inventory, root + ".filler");
        String negative = stage == Stage.OUTGOING ? "cancel" : "deny";
        inventory.setItem(config.getInt(root + "." + negative + "-slot", 11), configuredItem(root + "." + negative + "-item", replacements));
        inventory.setItem(config.getInt(root + ".player-slot", 13), playerHead(root + ".player-item", other, replacements));
        inventory.setItem(config.getInt(root + ".confirm-slot", 15), configuredItem(root + ".confirm-item", replacements));
        viewer.openInventory(inventory);
    }

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!(event.getView().getTopInventory().getHolder() instanceof TpaMenuHolder holder)) {
            return;
        }
        event.setCancelled(true);
        int slot = event.getRawSlot();
        if (slot < 0 || slot >= event.getView().getTopInventory().getSize()) {
            return;
        }
        String root = holder.stage() == Stage.OUTGOING ? "outgoing-confirm-gui" : "incoming-confirm-gui";
        int negativeSlot = config.getInt(root + "." + (holder.stage() == Stage.OUTGOING ? "cancel" : "deny") + "-slot", 11);
        int confirmSlot = config.getInt(root + ".confirm-slot", 15);
        if (slot == negativeSlot) {
            player.closeInventory();
            if (holder.stage() == Stage.OUTGOING) {
                message(player, "cancelled", Map.of());
            } else {
                TpaRequest request = requestInbox.getById(player.getUniqueId(), holder.requestId());
                if (request != null) {
                    deny(request, player);
                }
            }
            return;
        }
        if (slot != confirmSlot) {
            return;
        }
        player.closeInventory();
        if (holder.stage() == Stage.OUTGOING) {
            Player target = plugin.getServer().getPlayer(holder.otherPlayer());
            if (target == null) {
                message(player, "target-offline", Map.of());
                return;
            }
            sendRequest(player, target, holder.type());
            return;
        }
        TpaRequest request = requestInbox.getById(player.getUniqueId(), holder.requestId());
        if (request == null) {
            message(player, "no-request", Map.of());
            return;
        }
        Player requester = plugin.getServer().getPlayer(request.requester());
        if (requester == null) {
            remove(request);
            message(player, "requester-offline", Map.of());
            return;
        }
        TpaDestinationSafety.Result currentSafety = destinationSafety(requester, player, request.type());
        if (!currentSafety.reasonKey().equals(holder.safetyReasonKey())) {
            Bukkit.getScheduler().runTask(plugin, () -> openMenu(
                    player, requester, request.type(), Stage.INCOMING, request.id()));
            return;
        }
        complete(request, player);
    }

    @EventHandler
    public void onInventoryDrag(InventoryDragEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (top.getHolder() instanceof TpaMenuHolder
                && event.getRawSlots().stream().anyMatch(slot -> slot >= 0 && slot < top.getSize())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        warmupsByMovingPlayer.values().stream()
                .filter(warmup -> warmup.involves(uuid))
                .toList()
                .forEach(warmup -> cancelWarmup(
                        warmup, "warmup-cancelled-offline"));
        for (TpaRequest incoming : requestInbox.requests(uuid)) {
            remove(incoming);
            Player requester = plugin.getServer().getPlayer(incoming.requester());
            if (requester != null) {
                message(requester, "target-offline", Map.of());
            }
        }
        UUID targetId = outgoingTargetByRequester.get(uuid);
        if (targetId != null) {
            TpaRequest outgoing = requestInbox.get(targetId, uuid);
            if (outgoing != null) {
                remove(outgoing);
                Player target = plugin.getServer().getPlayer(targetId);
                if (target != null) {
                    message(target, "requester-offline", Map.of());
                }
            }
        }
        cooldowns.entrySet().removeIf(entry -> entry.getValue() <= System.currentTimeMillis());
    }

    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        // Every move packet on the server lands here: look up the (usually absent)
        // warmup first so the config is only read for a player who has one.
        TpaWarmup warmup = warmupsByMovingPlayer.get(
                event.getPlayer().getUniqueId());
        if (warmup == null || event.getTo() == null
                || !config.getBoolean("teleport.cancel-on-movement", true)) {
            return;
        }
        if (TeleportMovement.hasMovedOneBlock(warmup.start(), event.getTo())) {
            cancelWarmup(warmup, "warmup-cancelled-movement");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof Player player)
                || !TeleportMovement.damageCancelsWarmup(event)
                || !config.getBoolean("teleport.cancel-on-damage", true)) {
            return;
        }
        TpaWarmup warmup = warmupsByMovingPlayer.get(player.getUniqueId());
        if (warmup != null) {
            cancelWarmup(warmup, "warmup-cancelled-damage");
        }
    }

    private long cooldownRemaining(Player player) {
        long until = cooldowns.getOrDefault(player.getUniqueId(), 0L);
        if (until <= System.currentTimeMillis()) {
            cooldowns.remove(player.getUniqueId());
            return 0L;
        }
        return Math.max(1L, (until - System.currentTimeMillis() + 999L) / 1000L);
    }

    private int cooldownSeconds(Player player) {
        String bypass = config.getString("cooldown.bypass-permission", "shotzokcore.tpa.cooldown.bypass");
        if (bypass != null && !bypass.isBlank() && player.hasPermission(bypass)) {
            return 0;
        }
        List<Integer> permitted = config.getMapList("cooldown.permission-rules").stream()
                .filter(rule -> player.hasPermission(String.valueOf(rule.get("permission"))))
                .filter(rule -> rule.get("seconds") instanceof Number)
                .map(rule -> ((Number) rule.get("seconds")).intValue())
                .toList();
        return TpaCooldownPolicy.shortest(config.getInt("cooldown.seconds", 30), permitted);
    }

    private void fill(Inventory inventory, String path) {
        if (!config.getBoolean(path + ".enabled", false)) {
            return;
        }
        ItemStack filler = configuredItem(path, Map.of());
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            inventory.setItem(slot, filler);
        }
    }

    private ItemStack configuredItem(String path, Map<String, String> replacements) {
        Material material = Material.matchMaterial(config.getString(path + ".material", "BARRIER"));
        return item(material == null ? Material.BARRIER : material, config.getString(path + ".name", " "), config.getStringList(path + ".lore"), replacements);
    }

    private ItemStack playerHead(String path, Player player, Map<String, String> replacements) {
        ItemStack stack = item(Material.PLAYER_HEAD, config.getString(path + ".name", "&e%player%"), config.getStringList(path + ".lore"), replacements);
        if (stack.getItemMeta() instanceof SkullMeta skull) {
            skull.setOwningPlayer(player);
            stack.setItemMeta(skull);
        }
        return stack;
    }

    private ItemStack item(Material material, String name, List<String> lore, Map<String, String> replacements) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(ConfigText.item(name == null ? "" : name, replacements));
        meta.lore(renderLore(lore, replacements, false));
        stack.setItemMeta(meta);
        return stack;
    }

    private Map<String, String> replacements(
            Player requester,
            Player target,
            TpaType type,
            TpaDestinationSafety.Result safety
    ) {
        return replacements(requester, target, type, safety, target.getName());
    }

    private Map<String, String> replacements(
            Player requester,
            Player target,
            TpaType type,
            TpaDestinationSafety.Result safety,
            String displayedPlayer
    ) {
        Map<String, String> replacements = new HashMap<>();
        replacements.put("player", displayedPlayer);
        replacements.put("requester", requester.getName());
        replacements.put("target", target.getName());
        replacements.put("type", type.command().toUpperCase(Locale.ROOT));
        replacements.put("cost", format(cost()));
        replacements.put("currency", currency());
        replacements.put("safety_reason", safetyReason(safety));
        replacements.put("safety", safetyLabel(safety));
        replacements.put("safety_warning", TpaSafetyPresentation.acceptWarning(
                safety.safe(),
                safetyReason(safety),
                config.getString("safety.unsafe-accept-lore", "&c⚠ UNSAFE: &f%reason%")));
        return replacements;
    }

    private TpaDestinationSafety.Result destinationSafety(Player requester, Player target, TpaType type) {
        Player destination = type == TpaType.TPA ? target : requester;
        return assess(destination.getLocation());
    }

    private TpaDestinationSafety.Result assess(Location destination) {
        if (!config.getBoolean("safety.enabled", true)) {
            return TpaDestinationSafety.Result.safeResult();
        }
        return TpaDestinationSafety.assess(
                destination,
                config.getInt("safety.void-scan-depth", 32));
    }

    private boolean shouldOpenConfirmation(boolean enabledByPlayer, TpaDestinationSafety.Result safety) {
        return TpaConfirmationPolicy.shouldOpen(
                enabledByPlayer,
                safety.safe(),
                config.getBoolean("safety.force-confirmation-for-unsafe", true));
    }

    private String safetyLabel(TpaDestinationSafety.Result safety) {
        String reason = safetyReason(safety);
        String path = safety.safe() ? "safety.safe-format" : "safety.unsafe-format";
        String fallback = safety.safe() ? "&aSAFE" : "&cUNSAFE &7(%reason%)";
        return replace(config.getString(path, fallback), Map.of("reason", reason));
    }

    private String safetyReason(TpaDestinationSafety.Result safety) {
        return config.getString(
                "safety.reasons." + safety.reasonKey(),
                safety.safe() ? "Clear destination" : "Unknown danger");
    }

    private int menuSize(String root) {
        int requested = config.getInt(root + ".size", 27);
        return Math.max(9, Math.min(54, ((requested + 8) / 9) * 9));
    }

    private double cost() {
        return Math.max(0D, config.getDouble("economy.request-cost", 50D));
    }

    private String currency() {
        return config.getString("economy.currency", "keys");
    }

    private String format(double value) {
        return value == Math.rint(value) ? String.valueOf((long) value) : String.valueOf(value);
    }

    ShotzokCorePlugin bukkitPlugin() {
        return plugin;
    }

    String string(String path, String fallback) {
        return config.getString(path, fallback);
    }

    List<String> strings(String path) {
        return config.getStringList(path);
    }

    List<Integer> integers(String path) {
        return config.getIntegerList(path);
    }

    int integer(String path, int fallback) {
        return config.getInt(path, fallback);
    }

    boolean bool(String path, boolean fallback) {
        return config.getBoolean(path, fallback);
    }

    void feedback(Player player, String key, Map<String, String> replacements) {
        message(player, key, replacements);
    }

    private void message(CommandSender sender, String key, Map<String, String> replacements) {
        boolean chatEnabled = !(sender instanceof Player player)
                || plugin.tpaChatMessagesEnabled(player.getUniqueId());
        ConfiguredMessageDispatcher.send(
                sender, prefixedMessage(key), replacements, chatEnabled);
    }

    private ConfiguredMessage prefixedMessage(String key) {
        ConfiguredMessage configured = configuredMessages.getOrDefault(
                key,
                new ConfiguredMessage(
                        fallbackMessage(key),
                        config.getBoolean("messages.use-actionbar", true)
                                ? MessageDelivery.ACTION_BAR
                                : MessageDelivery.CHAT));
        return configured.prefixed(config.getString("messages.prefix", ""));
    }

    private static String fallbackMessage(String key) {
        return switch (key) {
            case "warmup" -> "&eTeleporting in &f%seconds%s&e. Stay still.";
            case "warmup-cancelled-movement" ->
                    "&cTeleport cancelled because you moved.";
            case "warmup-cancelled-damage" ->
                    "&cTeleport cancelled because you took damage.";
            case "warmup-cancelled-offline" ->
                    "&cTeleport cancelled because a player went offline.";
            case "already-teleporting" ->
                    "&cThat player is already preparing to teleport.";
            default -> key;
        };
    }

    String replace(String input, Map<String, String> replacements) {
        String output = input == null ? "" : input;
        for (Map.Entry<String, String> entry : replacements.entrySet()) {
            output = output.replace("%" + entry.getKey() + "%", entry.getValue());
        }
        return output;
    }

    Component component(String input) {
        return ConfigText.item(input == null ? "" : input, Map.of());
    }

    Component component(String input, Map<String, String> replacements) {
        return ConfigText.item(input == null ? "" : input, replacements);
    }

    List<Component> renderLore(
            List<String> lore,
            Map<String, String> replacements,
            boolean legacyBlankVisible
    ) {
        if (canonicalPresentation) {
            return ConfiguredLore.renderItems(lore, replacements);
        }
        return lore.stream()
                .map(line -> replace(line, replacements))
                .filter(line -> legacyBlankVisible || !line.isBlank())
                .map(line -> line.isBlank() ? Component.empty() : component(line))
                .toList();
    }

    private void play(Player player, String path) {
        ConfiguredSound sound = configuredSounds.get(path);
        if (sound != null) {
            sound.play(player);
        }
    }

    private void initializeConfig() {
        try {
            publish(configLoader.loadInitialValidated(ShotzokTpaPlugin::decode));
            logConfigMutation();
        } catch (IOException exception) {
            plugin.getLogger().severe(
                    "Could not initialize tpa.yml: "
                            + exception.getMessage());
            throw new IllegalStateException(
                    "Could not initialize tpa.yml.",
                    exception);
        }
    }

    private boolean reloadConfigSafely() {
        OwnerConfigLoader.ReloadResult<LoadedConfig> result =
                configLoader.reloadValidated(ShotzokTpaPlugin::decode);
        if (!result.accepted()) {
            return false;
        }
        publish(result.value());
        logConfigMutation();
        return true;
    }

    private void publish(LoadedConfig loaded) {
        this.config = loaded.raw();
        this.configuredMessages = loaded.messages();
        this.configuredSounds = loaded.sounds();
        this.canonicalPresentation = loaded.canonicalPresentation();
    }

    static void validateConfig(YamlConfiguration candidate) throws IOException {
        Object enabled = candidate.get("enabled");
        if (enabled != null && !(enabled instanceof Boolean)) {
            throw new IOException("tpa.yml enabled must be boolean.");
        }
        decodeMessages(candidate);
        decodeSounds(candidate);
        Object warmup = candidate.get("teleport.warmup-seconds");
        if (warmup != null && (!(warmup instanceof Integer seconds)
                || seconds < 0 || seconds > 300)) {
            throw new IOException(
                    "tpa.yml teleport.warmup-seconds must be an integer from 0 to 300.");
        }
        for (String path : List.of(
                "teleport.cancel-on-movement",
                "teleport.cancel-on-damage")) {
            Object configured = candidate.get(path);
            if (configured != null && !(configured instanceof Boolean)) {
                throw new IOException("tpa.yml " + path + " must be boolean.");
            }
        }
        validateGui(candidate);
        validateLore(candidate);
    }

    private static LoadedConfig decode(YamlConfiguration candidate)
            throws IOException {
        validateConfig(candidate);
        return new LoadedConfig(
                candidate,
                decodeMessages(candidate),
                decodeSounds(candidate),
                candidate.isString("messages.sent-tpa.delivery"));
    }

    private static Map<String, ConfiguredMessage> decodeMessages(
            YamlConfiguration candidate
    ) throws IOException {
        Object prefix = candidate.get("messages.prefix");
        if (prefix != null && !(prefix instanceof String)) {
            throw new IOException("tpa.yml messages.prefix must be text.");
        }
        Object legacyActionBar = candidate.get("messages.use-actionbar");
        if (legacyActionBar != null && !(legacyActionBar instanceof Boolean)) {
            throw new IOException("tpa.yml messages.use-actionbar must be boolean.");
        }
        MessageDelivery routine = candidate.getBoolean("messages.use-actionbar", true)
                ? MessageDelivery.ACTION_BAR
                : MessageDelivery.CHAT;
        Map<String, ConfiguredMessage> messages = new java.util.LinkedHashMap<>();
        for (String key : List.of(
                "no-permission", "player-only", "usage-tpa", "usage-tpahere",
                "player-not-found", "self", "cooldown", "not-enough",
                "economy-unavailable", "already-sent", "target-disabled",
                "select-player", "sent-tpa", "sent-tpahere", "incoming-tpa",
                "incoming-tpahere", "no-request", "multiple-requests",
                "expired-requester", "expired-target", "denied-requester",
                "denied-target", "cancelled", "requester-offline",
                "target-offline", "requester-no-keys", "charged",
                "accepted-target", "teleport-failed", "reloaded",
                "warmup", "warmup-cancelled-movement",
                "warmup-cancelled-damage", "warmup-cancelled-offline",
                "already-teleporting")) {
            String path = "messages." + key;
            if (!candidate.contains(path)) {
                continue;
            }
            MessageDelivery fallback = key.startsWith("incoming-")
                    ? MessageDelivery.CHAT
                    : routine;
            messages.put(key, ConfiguredMessageAdapter.read(
                    candidate, path, fallback));
        }
        return Map.copyOf(messages);
    }

    private static Map<String, ConfiguredSound> decodeSounds(
            YamlConfiguration candidate
    ) throws IOException {
        Map<String, ConfiguredSound> sounds = new java.util.LinkedHashMap<>();
        for (String key : List.of(
                "request-sent", "request-received", "accepted", "denied",
                "countdown")) {
            String path = "sounds." + key;
            if (candidate.contains(path)) {
                sounds.put(path, ConfiguredSoundAdapter.read(candidate, path));
            } else if (key.equals("countdown")) {
                // Matches the homes and spawn warmup tick so an older tpa.yml
                // still sounds like the rest of the server.
                sounds.put(path, countdownFallbackSound());
            } else {
                sounds.put(path, fallbackSound());
            }
        }
        return Map.copyOf(sounds);
    }

    private static ConfiguredSound countdownFallbackSound() throws IOException {
        YamlConfiguration fallback = new YamlConfiguration();
        fallback.set("sound.enabled", true);
        fallback.set("sound.sound", "BLOCK_NOTE_BLOCK_HAT");
        fallback.set("sound.volume", 0.9D);
        fallback.set("sound.pitch", 1.2D);
        return ConfiguredSoundAdapter.read(fallback, "sound");
    }

    private static ConfiguredSound fallbackSound() throws IOException {
        YamlConfiguration fallback = new YamlConfiguration();
        fallback.set("sound.enabled", true);
        fallback.set("sound.sound", "UI_BUTTON_CLICK");
        fallback.set("sound.volume", 0.8D);
        fallback.set("sound.pitch", 1.0D);
        return ConfiguredSoundAdapter.read(fallback, "sound");
    }

    private static void validateGui(YamlConfiguration candidate)
            throws IOException {
        validateMenu(candidate, "composer-fallback", 54, List.of(
                "empty-slot", "previous-slot", "direction-slot", "close-slot",
                "send-slot", "next-slot"));
        validateMenu(candidate, "outgoing-confirm-gui", 27, List.of(
                "cancel-slot", "player-slot", "confirm-slot"));
        validateMenu(candidate, "incoming-confirm-gui", 27, List.of(
                "deny-slot", "player-slot", "confirm-slot"));
        int composerSize = candidate.getInt("composer-fallback.size", 54);
        for (Integer slot : candidate.getIntegerList("composer-fallback.player-slots")) {
            if (slot == null || slot < 0 || slot >= composerSize) {
                throw new IOException("tpa.yml composer player slot is outside its inventory.");
            }
        }
        for (String path : List.of(
                "composer-fallback.empty-item.material",
                "composer-fallback.previous-item.material",
                "composer-fallback.direction-item.material",
                "composer-fallback.close-item.material",
                "composer-fallback.send-item.material",
                "composer-fallback.next-item.material",
                "composer-fallback.filler.material",
                "outgoing-confirm-gui.cancel-item.material",
                "outgoing-confirm-gui.confirm-item.material",
                "outgoing-confirm-gui.filler.material",
                "incoming-confirm-gui.deny-item.material",
                "incoming-confirm-gui.confirm-item.material",
                "incoming-confirm-gui.filler.material")) {
            if (!candidate.contains(path)) {
                continue;
            }
            String materialName = candidate.getString(path);
            Material material = Material.matchMaterial(
                    materialName == null ? "" : materialName);
            if (material == null || material.isAir() || !material.isItem()) {
                throw new IOException("tpa.yml GUI material is invalid: " + path);
            }
        }
    }

    private static void validateLore(YamlConfiguration candidate)
            throws IOException {
        for (String path : candidate.getKeys(true)) {
            if (!path.endsWith(".lore")
                    || candidate.isConfigurationSection(path)) {
                continue;
            }
            Object raw = candidate.get(path);
            if (!(raw instanceof List<?> lore)) {
                throw new IOException("tpa.yml GUI lore must be a list: " + path);
            }
            if (lore.stream().anyMatch(line -> line != null && !(line instanceof String))) {
                throw new IOException("tpa.yml GUI lore entries must be text: " + path);
            }
        }
    }

    private static void validateMenu(
            YamlConfiguration candidate,
            String root,
            int fallbackSize,
            List<String> slots
    ) throws IOException {
        int size = fallbackSize;
        if (candidate.contains(root + ".size")) {
            if (!candidate.isInt(root + ".size")) {
                throw new IOException("tpa.yml GUI size must be an integer: " + root);
            }
            size = candidate.getInt(root + ".size");
            if (size < 9 || size > 54 || size % 9 != 0) {
                throw new IOException("tpa.yml GUI size is invalid: " + root);
            }
        }
        for (String slot : slots) {
            String path = root + "." + slot;
            if (!candidate.contains(path)) {
                continue;
            }
            if (!candidate.isInt(path)) {
                throw new IOException("tpa.yml GUI slot must be an integer: " + path);
            }
            int value = candidate.getInt(path);
            if (value < 0 || value >= size) {
                throw new IOException("tpa.yml GUI slot is outside its inventory: " + path);
            }
        }
    }

    private void logConfigMutation() {
        if (configLoader.lastLoadMutated()) {
            plugin.getLogger().info(
                    "Updated tpa.yml with missing default options.");
        }
    }

    static void migrateConfig(
            YamlConfiguration current,
            YamlConfiguration ignoredDefaults
    ) {
        migrateComposerDirectionLabels(current);
        removeObsoleteTargetBusyMessage(current);
        migrateSafetyToAcceptLore(current);
        migrateAcceptedTargetMessage(current);
    }

    private static boolean migrateComposerDirectionLabels(YamlConfiguration current) {
        boolean changed = false;
        if (current.getString("composer-dialog.direction-tpa", "").equals("Direction: Teleport to player")) {
            current.set("composer-dialog.direction-tpa", "&fDirection: Teleport me to player");
            changed = true;
        }
        if (current.getString("composer-dialog.direction-tpahere", "").equals("Direction: Teleport player to me")) {
            current.set("composer-dialog.direction-tpahere", "&fDirection: Teleport player to me");
            changed = true;
        }
        if (current.getString("composer-fallback.direction-tpa", "").equals("Teleport to player")) {
            current.set("composer-fallback.direction-tpa", "Teleport me to player");
            changed = true;
        }
        return changed;
    }

    private static boolean removeObsoleteTargetBusyMessage(YamlConfiguration current) {
        String path = "messages.target-busy";
        if (!current.contains(path)) {
            return false;
        }
        current.set(path, null);
        return true;
    }

    static final String ACCEPTED_TARGET_MIGRATION_MARKER =
            "config-migrations.accepted-target-feedback";

    /**
     * Replaces the formerly shipped empty accept feedback exactly once.
     *
     * <p>An empty message text means "send nothing", so after this migration
     * has run once a blank value is the owner's choice and is left alone. The
     * marker is what makes it one-time; without it every load and reload
     * refilled a deliberately silenced message.
     */
    static boolean migrateAcceptedTargetMessage(YamlConfiguration current) {
        if (current.getInt(ACCEPTED_TARGET_MIGRATION_MARKER, 0) >= 1) {
            return false;
        }
        String canonicalPath = "messages.accepted-target.text";
        String legacyPath = "messages.accepted-target";
        if (current.contains(canonicalPath)
                && "".equals(current.getString(canonicalPath))) {
            current.set(canonicalPath, "&aTeleport request accepted");
        } else if (current.isString(legacyPath)
                && "".equals(current.getString(legacyPath))) {
            current.set(legacyPath, "&aTeleport request accepted");
        }
        current.set(ACCEPTED_TARGET_MIGRATION_MARKER, 1);
        return true;
    }

    static boolean migrateSafetyToAcceptLore(YamlConfiguration current) {
        boolean changed = false;
        changed |= removeLoreLine(current, "outgoing-confirm-gui.player-item.lore", "&7Destination: %safety%");
        changed |= removeLoreLine(current, "outgoing-confirm-gui.confirm-item.lore", "&7Destination: %safety%");
        changed |= removeLoreLine(current, "incoming-confirm-gui.player-item.lore", "&7Destination: %safety%");

        List<String> acceptLore = new ArrayList<>(current.getStringList("incoming-confirm-gui.confirm-item.lore"));
        int oldLine = acceptLore.indexOf("&7Destination: %safety%");
        if (oldLine >= 0) {
            acceptLore.set(oldLine, "%safety_warning%");
            current.set("incoming-confirm-gui.confirm-item.lore", acceptLore);
            changed = true;
        }

        changed |= replaceExact(current, "messages.sent-tpa",
                "&aRequest sent to &f%player%&a. Cost: &e%cost% keys&a. Destination: %safety%&a.",
                "&aTeleport request sent to &f%player%&a. You will pay &e%cost% keys &aif accepted.");
        changed |= replaceExact(current, "messages.sent-tpahere",
                "&aTeleport-here request sent to &f%player%&a. Cost: &e%cost% keys&a. Destination: %safety%&a.",
                "&aTeleport-here request sent to &f%player%&a. You will pay &e%cost% keys &aif accepted.");
        changed |= replaceExact(current, "messages.incoming-tpa",
                "&f%player% &esent a request to teleport to you. Destination: %safety%&e.",
                "&f%player% &esent a request to teleport to you.");
        changed |= replaceExact(current, "messages.incoming-tpahere",
                "&f%player% &easked you to teleport to them. Destination: %safety%&e.",
                "&f%player% &easked you to teleport to them.");
        for (String obsolete : List.of(
                "messages.auto-accept-unsafe",
                "messages.charged-unsafe",
                "messages.accepted-target-unsafe")) {
            if (current.contains(obsolete)) {
                current.set(obsolete, null);
                changed = true;
            }
        }
        return changed;
    }

    private static boolean removeLoreLine(YamlConfiguration current, String path, String removed) {
        List<String> lore = new ArrayList<>(current.getStringList(path));
        if (!lore.removeIf(removed::equals)) {
            return false;
        }
        current.set(path, lore);
        return true;
    }

    private static boolean replaceExact(YamlConfiguration current, String path, String previous, String replacement) {
        if (!previous.equals(current.getString(path))) {
            return false;
        }
        current.set(path, replacement);
        return true;
    }

    private record LoadedConfig(
            YamlConfiguration raw,
            Map<String, ConfiguredMessage> messages,
            Map<String, ConfiguredSound> sounds,
            boolean canonicalPresentation
    ) {
    }

    private static final class TpaWarmup {
        private final UUID requester;
        private final UUID acceptingTarget;
        private final UUID movingPlayer;
        private final UUID destinationPlayer;
        private final Location start;
        private int remainingSeconds;
        private BukkitTask task;

        private TpaWarmup(
                UUID requester,
                UUID acceptingTarget,
                UUID movingPlayer,
                UUID destinationPlayer,
                Location start,
                int remainingSeconds
        ) {
            this.requester = requester;
            this.acceptingTarget = acceptingTarget;
            this.movingPlayer = movingPlayer;
            this.destinationPlayer = destinationPlayer;
            this.start = start.clone();
            this.remainingSeconds = remainingSeconds;
        }

        UUID requester() { return requester; }
        UUID acceptingTarget() { return acceptingTarget; }
        UUID movingPlayer() { return movingPlayer; }
        UUID destinationPlayer() { return destinationPlayer; }
        Location start() { return start; }
        int remainingSeconds() { return remainingSeconds; }
        void decrement() { remainingSeconds--; }
        void task(BukkitTask task) { this.task = task; }
        void cancelTask() { if (task != null) task.cancel(); }

        boolean involves(UUID playerId) {
            return requester.equals(playerId)
                    || acceptingTarget.equals(playerId)
                    || movingPlayer.equals(playerId)
                    || destinationPlayer.equals(playerId);
        }
    }

}
