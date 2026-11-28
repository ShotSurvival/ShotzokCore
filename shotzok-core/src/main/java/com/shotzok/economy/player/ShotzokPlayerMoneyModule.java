package com.shotzok.economy.player;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.sound.ConfiguredSound;
import com.shotzok.economy.money.CompactMoneyParser;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.MoneyBalanceResult;
import com.shotzok.economy.money.MoneyBalanceStatus;
import com.shotzok.economy.money.MoneyMetadata;
import com.shotzok.economy.money.MoneyService;
import com.shotzok.economy.money.MoneyTransactionResult;
import com.shotzok.economy.money.MoneyTransactionStatus;
import com.shotzok.economy.money.ShotzokMoneyModule;
import com.shotzok.economy.sell.SellValueFormatter;
import com.shotzok.settings.ShotzokSettingsPlugin;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/** Player-facing Phase 4 adapter over the internal, authoritative Money ledger. */
public final class ShotzokPlayerMoneyModule implements Listener {
    private final ShotzokCorePlugin plugin;
    private final ShotzokMoneyModule money;
    private final ShotzokSettingsPlugin settings;
    private final KnownPlayerRegistry knownPlayers;
    private final Map<UUID, Long> paymentCooldowns = new HashMap<>();
    private final Map<UUID, Boolean> pendingPreferenceChanges = new HashMap<>();
    private volatile boolean closing;
    private PlayerMoneyConfig config;

    public ShotzokPlayerMoneyModule(
            ShotzokCorePlugin plugin,
            ShotzokMoneyModule money,
            ShotzokSettingsPlugin settings
    ) {
        this.plugin = plugin;
        this.money = money;
        this.settings = settings;
        this.knownPlayers = new KnownPlayerRegistry(plugin.getServer());
    }

    public void onEnable() {
        try {
            this.config = new PlayerMoneyConfigLoader(plugin).load(
                    money.config().orElseThrow(() ->
                            new IOException("The Phase 1 Money config is unavailable.")));
        } catch (IOException | RuntimeException exception) {
            plugin.getLogger().log(
                    Level.SEVERE,
                    "Player Money commands are unavailable because money-commands.yml is invalid.",
                    exception);
            return;
        }
        if (!config.enabled()) {
            plugin.getLogger().warning("Player Money commands are disabled by money-commands.yml.");
            return;
        }
        knownPlayers.load();
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getLogger().info("Phase 4 Money commands enabled; ShotzokCore remains the sole $ authority.");
    }

    public void onDisable() {
        closing = true;
        HandlerList.unregisterAll(this);
        paymentCooldowns.clear();
        pendingPreferenceChanges.clear();
    }

    public boolean onCommand(CommandSender sender, String command, String[] args) {
        if (config == null || !config.enabled()) {
            unavailable(sender);
            return true;
        }
        return switch (command.toLowerCase(Locale.ROOT)) {
            case "balance", "money" -> balance(sender, args);
            case "pay" -> pay(sender, args);
            case "paytoggle" -> payToggle(sender, args);
            default -> false;
        };
    }

    public List<String> onTabComplete(CommandSender sender, String command, String[] args) {
        if (config == null || closing || args.length != 1) {
            return List.of();
        }
        if ((command.equalsIgnoreCase("balance") || command.equalsIgnoreCase("money"))
                && !sender.hasPermission(config.balanceOthersPermission())) {
            return List.of();
        }
        if (command.equalsIgnoreCase("pay") && !sender.hasPermission(config.payPermission())) {
            return List.of();
        }
        if (command.equalsIgnoreCase("pay")
                || command.equalsIgnoreCase("balance")
                || command.equalsIgnoreCase("money")) {
            return knownPlayers.onlineSuggestions(args[0]);
        }
        return List.of();
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        knownPlayers.remember(event.getPlayer().getUniqueId(), event.getPlayer().getName());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        if (config != null) {
            cooldownRemaining(event.getPlayer().getUniqueId()); // Removes the entry once expired.
        }
    }

    private boolean balance(CommandSender sender, String[] args) {
        UUID target;
        String targetName;
        PlayerMoneyMessageKey messageKey;
        if (args.length == 0) {
            if (!(sender instanceof Player player)) {
                message(sender, PlayerMoneyMessageKey.USAGE_BALANCE, Map.of());
                return true;
            }
            if (!sender.hasPermission(config.balancePermission())) {
                message(sender, PlayerMoneyMessageKey.NO_PERMISSION, Map.of());
                return true;
            }
            target = player.getUniqueId();
            targetName = player.getName();
            messageKey = PlayerMoneyMessageKey.BALANCE;
        } else if (args.length == 1) {
            if (!sender.hasPermission(config.balanceOthersPermission())) {
                message(sender, PlayerMoneyMessageKey.NO_PERMISSION, Map.of());
                return true;
            }
            KnownPlayerRegistry.Resolution resolution = knownPlayers.resolve(args[0]);
            if (resolution.status() != KnownPlayerRegistry.Status.EXACT) {
                message(sender, resolution.status() == KnownPlayerRegistry.Status.AMBIGUOUS
                                ? PlayerMoneyMessageKey.AMBIGUOUS_PLAYER
                                : PlayerMoneyMessageKey.UNKNOWN_PLAYER,
                        Map.of("player", safeName(args[0])));
                return true;
            }
            target = resolution.identity().uuid();
            targetName = resolution.identity().name();
            messageKey = PlayerMoneyMessageKey.BALANCE_OTHER;
        } else {
            message(sender, PlayerMoneyMessageKey.USAGE_BALANCE, Map.of());
            return true;
        }

        Optional<MoneyService> service = readyService();
        if (service.isEmpty()) {
            unavailable(sender);
            return true;
        }
        String immutableName = targetName;
        service.get().balance(target).whenComplete((result, failure) ->
                mainThread(() -> {
                    if (failure != null || !available(result)) {
                        unavailable(sender);
                        return;
                    }
                    message(sender, messageKey, Map.of(
                            "player", immutableName,
                            "balance", display(result.balance().orElseThrow())));
                }));
        return true;
    }

    private boolean pay(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            message(sender, PlayerMoneyMessageKey.PLAYER_ONLY, Map.of());
            return true;
        }
        if (!player.hasPermission(config.payPermission())) {
            message(player, PlayerMoneyMessageKey.NO_PERMISSION, Map.of());
            return true;
        }
        if (args.length != 2) {
            message(player, PlayerMoneyMessageKey.USAGE_PAY, limits());
            return true;
        }
        MoneyAmount amount;
        try {
            amount = parsePaymentAmount(args[1]);
        } catch (IllegalArgumentException exception) {
            message(player, PlayerMoneyMessageKey.INVALID_AMOUNT, limits());
            sound(player, config.failureSound());
            return true;
        }
        if (!amount.isPositive()
                || amount.compareTo(config.minimumPayment()) < 0
                || amount.compareTo(config.maximumPayment()) > 0) {
            message(player, PlayerMoneyMessageKey.AMOUNT_OUT_OF_RANGE, limits());
            sound(player, config.failureSound());
            return true;
        }
        KnownPlayerRegistry.Resolution resolution = knownPlayers.resolve(args[0]);
        if (resolution.status() != KnownPlayerRegistry.Status.EXACT) {
            message(player, resolution.status() == KnownPlayerRegistry.Status.AMBIGUOUS
                            ? PlayerMoneyMessageKey.AMBIGUOUS_PLAYER
                            : PlayerMoneyMessageKey.UNKNOWN_PLAYER,
                    Map.of("player", safeName(args[0])));
            sound(player, config.failureSound());
            return true;
        }
        KnownPlayerRegistry.Identity recipient = resolution.identity();
        if (recipient.uuid().equals(player.getUniqueId())) {
            message(player, PlayerMoneyMessageKey.SELF_PAYMENT, Map.of());
            sound(player, config.failureSound());
            return true;
        }
        Player onlineRecipient = plugin.getServer().getPlayer(recipient.uuid());
        if (!config.allowOfflinePayments() && !visibleOnline(player, onlineRecipient)) {
            message(player, PlayerMoneyMessageKey.RECIPIENT_OFFLINE,
                    Map.of("recipient", recipient.name()));
            sound(player, config.failureSound());
            return true;
        }
        if (!effectiveReceivePayments(recipient.uuid())) {
            message(player, PlayerMoneyMessageKey.RECIPIENT_DISABLED,
                    Map.of("recipient", recipient.name()));
            sound(player, config.failureSound());
            return true;
        }
        if (settings.isIgnoring(recipient.uuid(), player.getUniqueId())) {
            message(player, PlayerMoneyMessageKey.RECIPIENT_DISABLED,
                    Map.of("recipient", recipient.name()));
            sound(player, config.failureSound());
            return true;
        }
        long remaining = cooldownRemaining(player.getUniqueId());
        if (remaining > 0L) {
            message(player, PlayerMoneyMessageKey.COOLDOWN,
                    Map.of("cooldown", Long.toString((remaining + 999L) / 1000L)));
            return true;
        }
        Optional<MoneyService> service = readyService();
        if (service.isEmpty()) {
            unavailable(player);
            return true;
        }

        // Online and preference policy are snapshotted at this authoritative,
        // main-thread submission point. Later disconnects/toggles do not undo
        // an already accepted atomic ledger transfer.
        pruneCooldowns();
        paymentCooldowns.put(player.getUniqueId(), System.nanoTime());
        UUID operationId = UUID.randomUUID();
        String senderName = player.getName();
        AtomicBoolean delivered = new AtomicBoolean();
        MoneyMetadata metadata = MoneyMetadata.of(Map.of(
                "command", "pay",
                "offline_policy", config.allowOfflinePayments() ? "allowed" : "online_only"));
        var payment = com.shotzok.economy.bank.PaymentTax.calculate(amount, plugin.paymentTaxBasisPoints());
        var paymentFuture = payment.tax().isPositive()
                ? service.get().applyBalanced(operationId, com.shotzok.economy.money.MoneyTransactionReason.TAXED_PLAYER_TRANSFER,
                        payment.postings(player.getUniqueId(), recipient.uuid()), metadata)
                : service.get().transfer(
                        operationId,
                        player.getUniqueId(),
                        recipient.uuid(),
                        amount,
                        metadata);
        paymentFuture.whenComplete((result, failure) -> mainThread(() -> {
                    if (!delivered.compareAndSet(false, true)) {
                        return;
                    }
                    handlePaymentResult(
                            player.getUniqueId(),
                            senderName,
                            recipient,
                            amount,
                            payment,
                            result,
                            failure);
                }));
        return true;
    }

    static MoneyAmount parsePaymentAmount(String input) {
        return CompactMoneyParser.parse(input);
    }

    private boolean payToggle(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            message(sender, PlayerMoneyMessageKey.PLAYER_ONLY, Map.of());
            return true;
        }
        if (!player.hasPermission(config.payTogglePermission())) {
            message(player, PlayerMoneyMessageKey.NO_PERMISSION, Map.of());
            return true;
        }
        if (args.length != 0) {
            message(player, PlayerMoneyMessageKey.PLAYER_ONLY, Map.of());
            return true;
        }
        UUID uuid = player.getUniqueId();
        if (pendingPreferenceChanges.containsKey(uuid)) {
            message(player, PlayerMoneyMessageKey.TOGGLE_PENDING, Map.of());
            return true;
        }
        boolean next = !settings.receivePayments(uuid);
        boolean previous = !next;
        pendingPreferenceChanges.put(uuid, previous);
        settings.setReceivePayments(uuid, next).whenComplete((saved, failure) ->
                mainThread(() -> {
                    pendingPreferenceChanges.remove(uuid);
                    if (failure != null || !Boolean.TRUE.equals(saved)) {
                        message(player, PlayerMoneyMessageKey.TOGGLE_SAVE_FAILED, Map.of());
                        sound(player, config.failureSound());
                        return;
                    }
                    message(player, next
                            ? PlayerMoneyMessageKey.TOGGLE_ACCEPTING
                            : PlayerMoneyMessageKey.TOGGLE_REJECTING, Map.of());
                    sound(player, config.toggleSound());
                }));
        return true;
    }

    private boolean effectiveReceivePayments(UUID uuid) {
        Boolean previousWhilePending = pendingPreferenceChanges.get(uuid);
        return previousWhilePending != null ? previousWhilePending : settings.receivePayments(uuid);
    }

    private void handlePaymentResult(
            UUID senderId,
            String senderName,
            KnownPlayerRegistry.Identity recipient,
            MoneyAmount amount,
            com.shotzok.economy.bank.PaymentTax payment,
            MoneyTransactionResult result,
            Throwable failure
    ) {
        Player sender = plugin.getServer().getPlayer(senderId);
        if (failure != null || result == null) {
            plugin.getLogger().log(Level.SEVERE, "Player payment callback failed.", failure);
            if (sender != null) {
                unavailable(sender);
            }
            return;
        }
        Map<String, String> placeholders = Map.of(
                "amount", display(amount),
                "recipient", recipient.name(),
                "sender", senderName);
        if (result.applied()) {
            plugin.refreshMoneyPresentation(senderId, recipient.uuid());
            if (sender != null) {
                message(sender, PlayerMoneyMessageKey.PAYMENT_SENT, placeholders);
                sound(sender, config.successSound());
                plugin.bankPaymentFeedback(sender, payment, recipient.name());
            }
            Player target = plugin.getServer().getPlayer(recipient.uuid());
            if (target != null && target.isOnline()) {
                Map<String, String> receivedPlaceholders = new java.util.HashMap<>(placeholders);
                receivedPlaceholders.put("amount", display(payment.received()));
                message(target, PlayerMoneyMessageKey.PAYMENT_RECEIVED, receivedPlaceholders);
                sound(target, config.successSound());
            }
            return;
        }
        if (sender == null) {
            return;
        }
        if (result.status() == MoneyTransactionStatus.INSUFFICIENT_FUNDS) {
            message(sender, PlayerMoneyMessageKey.INSUFFICIENT_FUNDS, placeholders);
        } else if (result.status() == MoneyTransactionStatus.COMMIT_OUTCOME_UNKNOWN) {
            message(sender, PlayerMoneyMessageKey.OUTCOME_UNKNOWN, placeholders);
            plugin.getLogger().warning("Payment commit outcome is unknown; transaction "
                    + result.transactionId() + " must only be retried with the same immutable payload.");
        } else {
            message(sender, PlayerMoneyMessageKey.UNAVAILABLE, Map.of());
            if (result.status() == MoneyTransactionStatus.CONFLICTING_IDEMPOTENCY_KEY) {
                plugin.getLogger().severe("Security event: a player payment idempotency key conflicted.");
            }
        }
        sound(sender, config.failureSound());
    }

    private Optional<MoneyService> readyService() {
        if (closing) {
            return Optional.empty();
        }
        return money.service().filter(service ->
                service.state() == com.shotzok.economy.money.MoneyServiceState.READY);
    }

    /**
     * A vanished recipient is offline to every sender who cannot see them; otherwise a
     * successful /pay (versus "recipient offline") would reveal vanished staff.
     */
    static boolean visibleOnline(Player sender, Player recipient) {
        return recipient != null && recipient.isOnline() && sender.canSee(recipient);
    }

    private long cooldownRemaining(UUID uuid) {
        Long started = paymentCooldowns.get(uuid);
        if (started == null) {
            return 0L;
        }
        long remaining = cooldownRemaining(started, System.nanoTime(), config.cooldownMillis());
        if (remaining == 0L) {
            paymentCooldowns.remove(uuid);
        }
        return remaining;
    }

    static long cooldownRemaining(long startedNanos, long nowNanos, long cooldownMillis) {
        if (cooldownMillis <= 0L) {
            return 0L;
        }
        long elapsedMillis = Math.max(0L, (nowNanos - startedNanos) / 1_000_000L);
        return Math.max(0L, cooldownMillis - elapsedMillis);
    }

    /** Drops expired entries; unexpired ones survive a relog so it cannot skip the cooldown. */
    private void pruneCooldowns() {
        long now = System.nanoTime();
        long cooldown = config.cooldownMillis();
        paymentCooldowns.values().removeIf(started -> cooldownRemaining(started, now, cooldown) == 0L);
    }

    private boolean available(MoneyBalanceResult result) {
        return result != null
                && result.status() == MoneyBalanceStatus.AVAILABLE
                && result.balance().isPresent();
    }

    private Map<String, String> limits() {
        return Map.of(
                "minimum", display(config.minimumPayment()),
                "maximum", display(config.maximumPayment()));
    }

    private String display(MoneyAmount amount) {
        return SellValueFormatter.compact(
                amount,
                money.config().map(value -> value.symbol()).orElse("$"));
    }

    private void unavailable(CommandSender sender) {
        message(sender, PlayerMoneyMessageKey.UNAVAILABLE, Map.of());
    }

    private void message(
            CommandSender sender,
            PlayerMoneyMessageKey key,
            Map<String, String> placeholders
    ) {
        PlayerMoneyMessage configured = config == null
                ? new PlayerMoneyMessage("<red>Money is temporarily unavailable.",
                        PlayerMoneyMessageDelivery.CHAT)
                : config.message(key);
        if (key == PlayerMoneyMessageKey.PAYMENT_SENT
                || key == PlayerMoneyMessageKey.PAYMENT_RECEIVED) {
            boolean mirrorToChat = sender instanceof Player player
                    && settings.paymentChatMessages(player.getUniqueId());
            PlayerMoneyFeedbackDispatcher.sendPaymentConfirmation(
                    sender, configured, placeholders, mirrorToChat);
        } else {
            PlayerMoneyFeedbackDispatcher.send(sender, configured, placeholders);
        }
    }

    private void sound(Player player, ConfiguredSound configured) {
        configured.play(player);
    }

    private void mainThread(Runnable action) {
        if (closing || !plugin.isEnabled()) {
            return;
        }
        if (Bukkit.isPrimaryThread()) {
            action.run();
            return;
        }
        try {
            plugin.getServer().getScheduler().runTask(plugin, action);
        } catch (RuntimeException exception) {
            if (!closing) {
                plugin.getLogger().log(Level.SEVERE, "Could not marshal Money command result to the main thread.", exception);
            }
        }
    }

    private static String safeName(String value) {
        if (value == null) {
            return "";
        }
        String safe = value.replaceAll("[^A-Za-z0-9_.-]", "?");
        return safe.length() > 32 ? safe.substring(0, 32) : safe;
    }
}
