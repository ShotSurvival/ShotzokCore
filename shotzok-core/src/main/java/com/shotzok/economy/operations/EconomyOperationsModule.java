package com.shotzok.economy.operations;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.text.ConfigText;
import com.shotzok.economy.auction.AuctionIntegrityReport;
import com.shotzok.economy.auction.AuctionListingState;
import com.shotzok.economy.auction.AuctionStorageResult;
import com.shotzok.economy.auction.AuctionStorageStatus;
import com.shotzok.economy.auction.ShotzokAuctionModule;
import com.shotzok.economy.bank.BankSnapshot;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.MoneyIntegrityReport;
import com.shotzok.economy.money.MoneyMetadata;
import com.shotzok.economy.money.MoneyService;
import com.shotzok.economy.money.MoneyTransactionResult;
import com.shotzok.economy.money.MoneyTransactionStatus;
import com.shotzok.economy.money.ShotzokMoneyModule;
import com.shotzok.economy.money.config.MoneyConfig;
import com.shotzok.economy.player.KnownPlayerRegistry;
import java.io.IOException;
import java.security.SecureRandom;
import java.text.Normalizer;
import java.time.Clock;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/**
 * Phase 7 command adapter. It never opens SQLite; all reads and mutations use
 * the narrow typed services backed by the serialized authoritative store.
 */
public final class EconomyOperationsModule implements Listener {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ISO_INSTANT;

    private final ShotzokCorePlugin plugin;
    private final ShotzokMoneyModule money;
    private final ShotzokAuctionModule auction;
    private final KnownPlayerRegistry knownPlayers;
    private final Clock clock;
    private final Map<String, Long> readCooldowns = new HashMap<>();
    private OperatorConfirmationStore confirmations;
    private EconomyOperationsConfig config;
    private boolean closing;

    public EconomyOperationsModule(
            ShotzokCorePlugin plugin,
            ShotzokMoneyModule money,
            ShotzokAuctionModule auction
    ) {
        this(plugin, money, auction, Clock.systemUTC());
    }

    EconomyOperationsModule(
            ShotzokCorePlugin plugin,
            ShotzokMoneyModule money,
            ShotzokAuctionModule auction,
            Clock clock
    ) {
        this.plugin = plugin;
        this.money = money;
        this.auction = auction;
        this.clock = clock;
        this.knownPlayers = new KnownPlayerRegistry(plugin.getServer());
    }

    public void onEnable() {
        try {
            config = new EconomyOperationsConfigLoader(plugin).load();
        } catch (IOException | RuntimeException exception) {
            plugin.getLogger().log(
                    Level.SEVERE,
                    "Phase 7 economy operations are disabled because economy-operations.yml is invalid.",
                    exception);
            return;
        }
        if (!config.enabled()) {
            plugin.getLogger().warning("Phase 7 economy operations are disabled by configuration.");
            return;
        }
        confirmations = new OperatorConfirmationStore(
                config.maximumPendingConfirmations(), clock, new SecureRandom());
        knownPlayers.load();
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getLogger().info(
                "Phase 7 economy operations enabled; all mutations require actor-bound confirmation.");
    }

    public void onDisable() {
        closing = true;
        if (confirmations != null) {
            confirmations.clear();
        }
        readCooldowns.clear();
        HandlerList.unregisterAll(this);
    }

    public boolean handlesMoney(CommandSender sender, String[] args) {
        if (args.length == 0 || !args[0].equalsIgnoreCase("admin")) {
            return false;
        }
        if (!available(sender)) {
            return true;
        }
        String[] admin = tail(args);
        if (admin.length == 0) {
            moneyHelp(sender, null);
            return true;
        }
        switch (admin[0].toLowerCase(Locale.ROOT)) {
            case "help" -> moneyHelp(
                    sender, admin.length == 2 ? admin[1] : admin.length == 1 ? null : "");
            case "inspect" -> moneyInspect(sender, admin);
            case "history" -> moneyHistory(sender, admin);
            case "add", "remove", "set" -> prepareMoney(sender, admin);
            case "confirm" -> confirmMoney(sender, admin);
            case "cancel" -> cancelMoney(sender, admin);
            case "status" -> moneyStatus(sender, admin);
            case "reconcile" -> moneyReconcile(sender, admin);
            default -> unknownMoney(sender);
        }
        return true;
    }

    public boolean handlesAuction(CommandSender sender, String[] args) {
        if (args.length == 0 || !args[0].equalsIgnoreCase("admin")) {
            return false;
        }
        if (!available(sender)) {
            return true;
        }
        String[] admin = tail(args);
        if (admin.length == 0) {
            auctionHelp(sender, null);
            return true;
        }
        switch (admin[0].toLowerCase(Locale.ROOT)) {
            case "help" -> auctionHelp(
                    sender, admin.length == 2 ? admin[1] : admin.length == 1 ? null : "");
            case "inspect" -> auctionInspect(sender, admin);
            case "history" -> auctionHistory(sender, admin);
            case "integrity" -> auctionIntegrity(sender, admin);
            case "holds" -> auctionHolds(sender, admin);
            case "cancel" -> prepareAuctionCancel(sender, admin);
            case "confirm" -> confirmAuction(sender, admin);
            case "abort" -> abortAuction(sender, admin);
            default -> unknownAuction(sender);
        }
        return true;
    }

    public List<String> tabCompleteMoney(CommandSender sender, String[] args) {
        if (args.length == 1) {
            boolean permitted = sender.hasPermission(config.moneyInspectPermission())
                    || sender.hasPermission(config.moneyAdjustPermission())
                    || sender.hasPermission(config.moneyReconcilePermission());
            return permitted ? starts(args[0], List.of("admin")) : List.of();
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("admin")) {
            List<String> choices = new ArrayList<>();
            if (hasAnyMoneyPermission(sender)) {
                choices.add("help");
            }
            if (sender.hasPermission(config.moneyInspectPermission())) {
                choices.addAll(List.of("inspect", "history", "status"));
            }
            if (sender.hasPermission(config.moneyAdjustPermission())) {
                choices.addAll(List.of("add", "remove", "set", "confirm", "cancel"));
            }
            if (sender.hasPermission(config.moneyReconcilePermission())) {
                choices.add("reconcile");
            }
            return starts(args[1], choices);
        }
        if (args.length == 3
                && args[0].equalsIgnoreCase("admin")
                && List.of("inspect", "history", "add", "remove", "set")
                        .contains(args[1].toLowerCase(Locale.ROOT))
                && canCompleteMoneyTarget(sender, args[1])) {
            return knownPlayers.knownSuggestions(args[2], 100);
        }
        if (args.length == 3
                && args[0].equalsIgnoreCase("admin")
                && args[1].equalsIgnoreCase("help")) {
            return starts(args[2], permittedMoneyTopics(sender));
        }
        return List.of();
    }

    public List<String> tabCompleteAuction(CommandSender sender, String[] args) {
        if (args.length == 1) {
            boolean permitted = sender.hasPermission(config.auctionInspectPermission())
                    || sender.hasPermission(config.auctionCancelPermission())
                    || sender.hasPermission(config.auctionIntegrityPermission());
            return permitted ? starts(args[0], List.of("admin")) : List.of();
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("admin")) {
            List<String> choices = new ArrayList<>();
            if (hasAnyAuctionPermission(sender)) {
                choices.add("help");
            }
            if (sender.hasPermission(config.auctionInspectPermission())) {
                choices.addAll(List.of("inspect", "history"));
            }
            if (sender.hasPermission(config.auctionCancelPermission())) {
                choices.addAll(List.of("cancel", "confirm", "abort"));
            }
            if (sender.hasPermission(config.auctionIntegrityPermission())) {
                choices.addAll(List.of("integrity", "holds"));
            }
            return starts(args[1], choices);
        }
        if (args.length == 3
                && args[0].equalsIgnoreCase("admin")
                && args[1].equalsIgnoreCase("history")
                && sender.hasPermission(config.auctionInspectPermission())) {
            return knownPlayers.knownSuggestions(args[2], 100);
        }
        if (args.length == 3
                && args[0].equalsIgnoreCase("admin")
                && args[1].equalsIgnoreCase("help")) {
            return starts(args[2], permittedAuctionTopics(sender));
        }
        return List.of();
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        knownPlayers.remember(event.getPlayer().getUniqueId(), event.getPlayer().getName());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        String actor = "PLAYER:" + event.getPlayer().getUniqueId();
        if (confirmations != null) {
            confirmations.invalidateActor(actor);
        }
        readCooldowns.remove(actor);
    }

    private void moneyInspect(CommandSender sender, String[] args) {
        if (!permission(sender, config.moneyInspectPermission())) {
            return;
        }
        if (args.length != 2) {
            message(sender, "money-help-inspect", Map.of());
            return;
        }
        if (!rate(sender, "money-inspect")) {
            return;
        }
        Target target = target(sender, args[1]);
        if (target == null) {
            return;
        }
        Actor actor = Actor.of(sender);
        MoneyOperatorService service = money.moneyOperations().orElse(null);
        if (service == null) {
            message(sender, "unavailable", Map.of());
            return;
        }
        service.account(target.uuid()).whenComplete((snapshot, failure) ->
                main(() -> withActor(actor, output -> {
                    if (failure != null || snapshot == null) {
                        unavailable(output, failure, "money inspect");
                        return;
                    }
                    message(output, "money-inspect", Map.of(
                            "player", target.name(),
                            "uuid", target.uuid().toString(),
                            "balance", exact(snapshot.balance()),
                            "revision", String.valueOf(snapshot.revision()),
                            "blocked", String.valueOf(snapshot.blocked())));
                })));
    }

    private void moneyHistory(CommandSender sender, String[] args) {
        if (!permission(sender, config.moneyInspectPermission())) {
            return;
        }
        if (args.length != 2 && args.length != 3) {
            message(sender, "money-help-history", Map.of());
            return;
        }
        if (!rate(sender, "money-history")) {
            return;
        }
        int page = page(sender, args.length == 3 ? args[2] : "1");
        if (page < 1) {
            return;
        }
        Target target = target(sender, args[1]);
        if (target == null) {
            return;
        }
        Actor actor = Actor.of(sender);
        MoneyOperatorService service = money.moneyOperations().orElse(null);
        if (service == null) {
            message(sender, "unavailable", Map.of());
            return;
        }
        service.moneyHistory(target.uuid(), page, config.historyPageSize())
                .whenComplete((history, failure) -> main(() -> withActor(actor, output -> {
                    if (failure != null || history == null) {
                        unavailable(output, failure, "money history");
                        return;
                    }
                    message(output, "money-history-header", Map.of(
                            "player", target.name(), "page", String.valueOf(page)));
                    if (history.entries().isEmpty()) {
                        message(output, "money-history-empty", Map.of());
                    }
                    for (MoneyHistoryEntry entry : history.entries()) {
                        message(output, "money-history-line", Map.of(
                                "time", TIME.format(entry.timestamp()),
                                "delta", (entry.credit() ? "+" : "-") + exact(entry.absoluteDelta()),
                                "reason", entry.reason().name(),
                                "actor", entry.actorSummary().isBlank()
                                        ? entry.operationType().name() : entry.actorSummary()));
                    }
                })));
    }

    private void prepareMoney(CommandSender sender, String[] args) {
        if (!permission(sender, config.moneyAdjustPermission())) {
            return;
        }
        if (args.length < 4) {
            moneyTopic(sender, args[0]);
            return;
        }
        MoneyAdminAdjustment.Operation operation;
        try {
            operation = MoneyAdminAdjustment.Operation.valueOf(args[0].toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            unknownMoney(sender);
            return;
        }
        Target target = target(sender, args[1]);
        if (target == null) {
            return;
        }
        MoneyAmount amount = amount(sender, args[2], operation == MoneyAdminAdjustment.Operation.SET);
        String reason = reason(sender, args, 3);
        if (amount == null || reason == null) {
            return;
        }
        Actor actor = Actor.of(sender);
        MoneyOperatorService service = money.moneyOperations().orElse(null);
        if (service == null) {
            message(sender, "unavailable", Map.of());
            return;
        }
        // A debit may not dip into bank tax that has accrued but is not collected yet. Read
        // the reservation first (it also collects a due midnight tax), then the balance, so
        // the preview refuses up front instead of passing and failing at confirmation.
        CompletableFuture<Long> reservedTax = operation == MoneyAdminAdjustment.Operation.ADD
                ? CompletableFuture.completedFuture(0L)
                : money.bankPersistence()
                        .map(bank -> bank.bankSnapshot(target.uuid())
                                .thenApply(BankSnapshot::reservedTaxCents)
                                .exceptionally(ignored -> 0L))
                        .orElseGet(() -> CompletableFuture.completedFuture(0L));
        reservedTax.thenCompose(tax -> service.account(target.uuid())
                        .thenApply(snapshot -> Map.entry(snapshot, tax)))
                .whenComplete((read, failure) -> main(() -> withActor(actor, output -> {
                    MoneyAccountSnapshot snapshot = read == null ? null : read.getKey();
                    if (failure != null || snapshot == null || snapshot.blocked()) {
                        unavailable(output, failure, "Money adjustment preview");
                        return;
                    }
                    createMoneyPending(
                            output, actor, target, operation, amount, reason, snapshot,
                            read.getValue());
                })));
    }

    /**
     * True when an admin debit would leave less than the bank tax already reserved. The
     * store refuses such a debit with INSUFFICIENT_FUNDS; the preview refuses it first.
     */
    static boolean dipsIntoReservedTax(MoneyAmount before, MoneyAmount resulting, long reservedTaxCents) {
        return reservedTaxCents > 0L && resulting.compareTo(before) < 0
                && resulting.cents() < reservedTaxCents;
    }

    private void createMoneyPending(
            CommandSender sender,
            Actor actor,
            Target target,
            MoneyAdminAdjustment.Operation operation,
            MoneyAmount amount,
            String reason,
            MoneyAccountSnapshot snapshot,
            long reservedTaxCents
    ) {
        MoneyConfig limits = money.config().orElse(null);
        if (limits == null) {
            message(sender, "unavailable", Map.of());
            return;
        }
        MoneyAmount resulting;
        MoneyAmount delta;
        try {
            resulting = switch (operation) {
                case ADD -> snapshot.balance().plus(amount);
                case REMOVE -> snapshot.balance().minus(amount);
                case SET -> amount;
            };
            long difference = Math.abs(Math.subtractExact(
                    resulting.cents(), snapshot.balance().cents()));
            delta = MoneyAmount.ofCents(difference);
        } catch (ArithmeticException | IllegalArgumentException exception) {
            message(sender, "invalid-amount", Map.of());
            return;
        }
        if (resulting.compareTo(limits.maximumBalance()) > 0
                || (!delta.isZero() && delta.compareTo(limits.maximumTransaction()) > 0)) {
            message(sender, "invalid-amount", Map.of());
            return;
        }
        if (dipsIntoReservedTax(snapshot.balance(), resulting, reservedTaxCents)) {
            long reserved = Math.min(reservedTaxCents, snapshot.balance().cents());
            message(sender, "money-tax-reserved", Map.of(
                    "player", target.name(),
                    "balance", exact(snapshot.balance()),
                    "available", exact(MoneyAmount.ofCents(snapshot.balance().cents() - reserved)),
                    "tax", exact(MoneyAmount.ofCents(reserved))));
            return;
        }
        UUID operationId = UUID.randomUUID();
        MoneyMetadata metadata;
        try {
            metadata = MoneyMetadata.of(Map.of(
                    "admin.actor_type", actor.type(),
                    "admin.actor_id", actor.auditId(),
                    "admin.actor_name", actor.name(),
                    "admin.target_uuid", target.uuid().toString(),
                    "admin.operation", operation.name(),
                    "admin.reason", reason,
                    "admin.expected_balance_cents", String.valueOf(snapshot.balance().cents()),
                    "admin.expected_revision", String.valueOf(snapshot.revision())));
        } catch (IllegalArgumentException exception) {
            message(sender, "invalid-reason", Map.of());
            return;
        }
        MoneyAdminAdjustment adjustment = new MoneyAdminAdjustment(
                operationId,
                target.uuid(),
                operation,
                amount,
                delta,
                operation == MoneyAdminAdjustment.Operation.SET
                        ? Optional.of(snapshot) : Optional.empty(),
                metadata);
        OperatorConfirmationStore.Issued issued = put(new PendingMoney(
                actor,
                expiresAt(),
                target,
                adjustment,
                snapshot.balance(),
                resulting,
                new AtomicBoolean()));
        if (issued == null) {
            message(sender, "confirmation-full", Map.of());
            return;
        }
        if (issued.replaced()) {
            message(sender, "confirmation-replaced", Map.of());
        }
        message(sender, "confirmation-preview", Map.of(
                "operation", operation.name(),
                "amount", exact(amount),
                "player", target.name(),
                "old", exact(snapshot.balance()),
                "result", exact(resulting),
                "reason", reason,
                "command", "/money admin confirm"));
        confirmationActions(
                sender,
                "/money admin confirm",
                "/money admin cancel");
    }

    private void confirmMoney(CommandSender sender, String[] args) {
        if (!permission(sender, config.moneyAdjustPermission())) {
            return;
        }
        if (args.length != 1) {
            message(sender, "money-help-confirm", Map.of());
            return;
        }
        if (confirmations == null) {
            message(sender, "confirmation-none", Map.of());
            return;
        }
        Actor actor = Actor.of(sender);
        Pending pendingValue = take(actor, PendingMoney.class);
        if (!(pendingValue instanceof PendingMoney request)
                || !request.submitted().compareAndSet(false, true)) {
            message(sender, "confirmation-none", Map.of());
            return;
        }
        MoneyOperatorService service = money.moneyOperations().orElse(null);
        if (service == null) {
            message(sender, "unavailable", Map.of());
            return;
        }
        service.adjustAndReadBalance(request.adjustment()).whenComplete((outcome, failure) ->
                main(() -> withActor(actor, output -> moneyResult(output, request, outcome, failure))));
    }

    private void cancelMoney(CommandSender sender, String[] args) {
        if (!permission(sender, config.moneyAdjustPermission())) {
            return;
        }
        if (args.length != 1) {
            message(sender, "money-help-cancel", Map.of());
            return;
        }
        Actor actor = Actor.of(sender);
        if (confirmations == null
                || !confirmations.cancelForActor(actor.key(), PendingMoney.class)) {
            message(sender, "confirmation-none", Map.of());
            return;
        }
        message(sender, "confirmation-cancelled", Map.of());
    }

    private void moneyResult(
            CommandSender sender,
            PendingMoney request,
            MoneyOperatorService.AdjustmentOutcome outcome,
            Throwable failure
    ) {
        MoneyTransactionResult result = outcome == null ? null : outcome.result();
        if (failure != null || result == null) {
            unavailable(sender, failure, "Money adjustment");
            return;
        }
        if (result.status() == MoneyTransactionStatus.APPLIED
                || result.status() == MoneyTransactionStatus.ALREADY_APPLIED) {
            if ("NO_CHANGE".equals(result.failureCode())) {
                message(sender, "money-no-change", Map.of());
            } else if (outcome.balanceAfter().isPresent()) {
                // The stored balance: ADD/REMOVE are not compare-and-set, so the preview's
                // resulting balance may never have existed.
                message(sender, "money-applied", Map.of(
                        "balance", exact(outcome.balanceAfter().get())));
            } else {
                message(sender, "money-applied-balance-unknown", Map.of(
                        "player", request.target().name()));
            }
            return;
        }
        if (result.status() == MoneyTransactionStatus.STALE_BALANCE) {
            message(sender, "money-stale", Map.of());
            return;
        }
        message(sender, "money-failed", Map.of("result", result.status().name()));
        if (result.status() == MoneyTransactionStatus.COMMIT_OUTCOME_UNKNOWN) {
            plugin.getLogger().severe(
                    "Admin Money operation outcome is unknown; do not create a new operation. "
                            + "Use history/reconciliation and the protected backup procedure.");
        }
    }

    private void moneyStatus(CommandSender sender, String[] args) {
        if (!permission(sender, config.moneyInspectPermission())) {
            return;
        }
        if (args.length != 1) {
            message(sender, "money-help-status", Map.of());
            return;
        }
        if (!rate(sender, "money-status")) {
            return;
        }
        MoneyOperatorService service = money.moneyOperations().orElse(null);
        if (service == null) {
            message(sender, "unavailable", Map.of());
            return;
        }
        MoneyOperatorHealth health = service.health();
        message(sender, "money-status", Map.of(
                "state", health.serviceState().name(),
                "routing", health.routingStatus().name(),
                "queued", String.valueOf(health.queuedOperations()),
                "capacity", String.valueOf(health.queueCapacity()),
                "integrity", health.integrityStatus().name(),
                "backups", String.valueOf(health.verifiedBackupCount())));
    }

    private void moneyReconcile(CommandSender sender, String[] args) {
        if (!permission(sender, config.moneyReconcilePermission())) {
            return;
        }
        if (args.length != 1) {
            message(sender, "money-help-reconcile", Map.of());
            return;
        }
        if (!rate(sender, "money-reconcile")) {
            return;
        }
        Actor actor = Actor.of(sender);
        MoneyService service = money.service().orElse(null);
        if (service == null) {
            message(sender, "unavailable", Map.of());
            return;
        }
        service.reconciliationReport().whenComplete((report, failure) ->
                main(() -> withActor(actor, output -> {
                    if (failure != null || report == null) {
                        unavailable(output, failure, "Money reconciliation");
                        return;
                    }
                    moneyReconcileMessage(output, report);
                })));
    }

    private void moneyReconcileMessage(CommandSender sender, MoneyIntegrityReport report) {
        message(sender, "money-reconcile", Map.of(
                "status", report.status().name(),
                "accounts", String.valueOf(report.accountCount()),
                "transactions", String.valueOf(report.transactionCount()),
                "entries", String.valueOf(report.ledgerEntryCount()),
                "mismatches", String.valueOf(report.balanceMismatchCount())));
    }

    private void auctionInspect(CommandSender sender, String[] args) {
        if (!permission(sender, config.auctionInspectPermission())) {
            return;
        }
        if (args.length != 2) {
            message(sender, "auction-help-inspect", Map.of());
            return;
        }
        if (!rate(sender, "auction-inspect")) {
            return;
        }
        UUID listing = uuid(sender, args[1]);
        if (listing == null) {
            return;
        }
        Actor actor = Actor.of(sender);
        AuctionOperatorService service = money.auctionOperations().orElse(null);
        if (service == null) {
            message(sender, "unavailable", Map.of());
            return;
        }
        service.inspect(listing).whenComplete((result, failure) ->
                main(() -> withActor(actor, output -> {
                    if (failure != null || result == null) {
                        unavailable(output, failure, "Auction inspect");
                    } else if (result.isEmpty()) {
                        message(output, "auction-cancel-failed", Map.of("result", "NOT_FOUND"));
                    } else {
                        auctionInspection(output, result.orElseThrow());
                    }
                })));
    }

    private void auctionHistory(CommandSender sender, String[] args) {
        if (!permission(sender, config.auctionInspectPermission())) {
            return;
        }
        if (args.length != 2 && args.length != 3) {
            message(sender, "auction-help-history", Map.of());
            return;
        }
        if (!rate(sender, "auction-history")) {
            return;
        }
        int page = page(sender, args.length == 3 ? args[2] : "1");
        Target target = target(sender, args[1]);
        if (page < 1 || target == null) {
            return;
        }
        Actor actor = Actor.of(sender);
        AuctionOperatorService service = money.auctionOperations().orElse(null);
        if (service == null) {
            message(sender, "unavailable", Map.of());
            return;
        }
        service.auctionHistory(target.uuid(), page, config.historyPageSize())
                .whenComplete((history, failure) -> main(() -> withActor(actor, output -> {
                    if (failure != null || history == null) {
                        unavailable(output, failure, "Auction history");
                        return;
                    }
                    message(output, "auction-history-header", Map.of(
                            "player", target.name(), "page", String.valueOf(page)));
                    if (history.entries().isEmpty()) {
                        message(output, "auction-history-empty", Map.of());
                    }
                    history.entries().forEach(row -> auctionInspection(output, row));
                })));
    }

    private void auctionHolds(CommandSender sender, String[] args) {
        if (!permission(sender, config.auctionIntegrityPermission())) {
            return;
        }
        if (args.length != 1 && args.length != 2) {
            message(sender, "auction-help-holds", Map.of());
            return;
        }
        if (!rate(sender, "auction-holds")) {
            return;
        }
        int page = page(sender, args.length == 2 ? args[1] : "1");
        if (page < 1) {
            return;
        }
        Actor actor = Actor.of(sender);
        AuctionOperatorService service = money.auctionOperations().orElse(null);
        if (service == null) {
            message(sender, "unavailable", Map.of());
            return;
        }
        service.holds(page, config.historyPageSize()).whenComplete((holds, failure) ->
                main(() -> withActor(actor, output -> {
                    if (failure != null || holds == null) {
                        unavailable(output, failure, "Auction holds");
                        return;
                    }
                    message(output, "auction-holds-header", Map.of(
                            "page", String.valueOf(page)));
                    if (holds.isEmpty()) {
                        message(output, "auction-holds-empty", Map.of());
                    }
                    holds.forEach(row -> auctionInspection(output, row));
                })));
    }

    private void auctionIntegrity(CommandSender sender, String[] args) {
        if (!permission(sender, config.auctionIntegrityPermission())) {
            return;
        }
        if (args.length != 1) {
            message(sender, "auction-help-integrity", Map.of());
            return;
        }
        if (!rate(sender, "auction-integrity")) {
            return;
        }
        Actor actor = Actor.of(sender);
        AuctionOperatorService service = money.auctionOperations().orElse(null);
        if (service == null) {
            message(sender, "unavailable", Map.of());
            return;
        }
        service.integrity().whenComplete((report, failure) ->
                main(() -> withActor(actor, output -> {
                    if (failure != null || report == null) {
                        unavailable(output, failure, "Auction integrity");
                        return;
                    }
                    auctionIntegrityMessage(output, report);
                })));
    }

    private void auctionIntegrityMessage(CommandSender sender, AuctionIntegrityReport report) {
        message(sender, "auction-integrity", Map.of(
                "healthy", String.valueOf(report.healthy()),
                "listings", String.valueOf(report.listingCount()),
                "deliveries", String.valueOf(report.deliveryCount()),
                "violations", String.valueOf(report.violationCount())));
    }

    private void prepareAuctionCancel(CommandSender sender, String[] args) {
        if (!permission(sender, config.auctionCancelPermission())) {
            return;
        }
        if (args.length < 3) {
            message(sender, "auction-help-cancel", Map.of());
            return;
        }
        UUID listingId = uuid(sender, args[1]);
        String reason = reason(sender, args, 2);
        if (listingId == null || reason == null) {
            return;
        }
        Actor actor = Actor.of(sender);
        AuctionOperatorService service = money.auctionOperations().orElse(null);
        if (service == null) {
            message(sender, "unavailable", Map.of());
            return;
        }
        service.inspect(listingId).whenComplete((inspection, failure) ->
                main(() -> withActor(actor, output -> {
                    if (failure != null || inspection == null || inspection.isEmpty()) {
                        unavailable(output, failure, "Auction cancellation preview");
                        return;
                    }
                    AuctionOperatorModels.Inspection row = inspection.orElseThrow();
                    if (row.state() != AuctionListingState.ACTIVE) {
                        message(output, "auction-cancel-failed", Map.of(
                                "result", "NOT_ACTIVE"));
                        return;
                    }
                    AuctionOperatorModels.AdminCancel request =
                            new AuctionOperatorModels.AdminCancel(
                                    UUID.randomUUID(),
                                    row.listingId(),
                                    row.revision(),
                                    actor.type(),
                                    actor.auditId(),
                                    actor.name(),
                                    reason);
                    OperatorConfirmationStore.Issued issued = put(new PendingAuction(
                            actor, expiresAt(), row, request, new AtomicBoolean()));
                    if (issued == null) {
                        message(output, "confirmation-full", Map.of());
                        return;
                    }
                    if (issued.replaced()) {
                        message(output, "confirmation-replaced", Map.of());
                    }
                    message(output, "auction-cancel-preview", Map.of(
                            "listing", displayListingId(output, row.listingId()),
                            "revision", String.valueOf(row.revision()),
                            "seller", knownPlayerName(row.sellerId()),
                            "reason", reason,
                            "command", "/ah admin confirm"));
                    confirmationActions(
                            output,
                            "/ah admin confirm",
                            "/ah admin abort");
                })));
    }

    private void confirmAuction(CommandSender sender, String[] args) {
        if (!permission(sender, config.auctionCancelPermission())) {
            return;
        }
        if (args.length != 1) {
            message(sender, "auction-help-confirm", Map.of());
            return;
        }
        if (confirmations == null) {
            message(sender, "confirmation-none", Map.of());
            return;
        }
        Actor actor = Actor.of(sender);
        Pending value = take(actor, PendingAuction.class);
        if (!(value instanceof PendingAuction request)
                || !request.submitted().compareAndSet(false, true)) {
            message(sender, "confirmation-none", Map.of());
            return;
        }
        AuctionOperatorService service = money.auctionOperations().orElse(null);
        if (service == null) {
            message(sender, "unavailable", Map.of());
            return;
        }
        service.cancel(request.request()).whenComplete((result, failure) ->
                main(() -> withActor(actor, output ->
                        auctionCancelResult(output, request, result, failure))));
    }

    private void abortAuction(CommandSender sender, String[] args) {
        if (!permission(sender, config.auctionCancelPermission())) {
            return;
        }
        if (args.length != 1) {
            message(sender, "auction-help-abort", Map.of());
            return;
        }
        Actor actor = Actor.of(sender);
        if (confirmations == null
                || !confirmations.cancelForActor(actor.key(), PendingAuction.class)) {
            message(sender, "confirmation-none", Map.of());
            return;
        }
        message(sender, "confirmation-cancelled", Map.of());
    }

    private void auctionCancelResult(
            CommandSender sender,
            PendingAuction request,
            AuctionStorageResult result,
            Throwable failure
    ) {
        if (failure != null || result == null) {
            unavailable(sender, failure, "Auction admin cancellation");
            return;
        }
        if (result.status() == AuctionStorageStatus.APPLIED
                || result.status() == AuctionStorageStatus.ALREADY_APPLIED) {
            auction.operatorListingChanged(request.inspection().listingId());
            message(sender, "auction-cancelled", Map.of());
            Player seller = Bukkit.getPlayer(request.inspection().sellerId());
            if (seller != null && seller.isOnline()) {
                message(seller, "auction-seller-notice", Map.of());
            }
            return;
        }
        message(sender, "auction-cancel-failed", Map.of(
                "result", result.status().name()));
        if (result.status() == AuctionStorageStatus.COMMIT_OUTCOME_UNKNOWN) {
            plugin.getLogger().severe(
                    "Auction moderation outcome is unknown; do not create a new operation. "
                            + "Inspect integrity/history after restart.");
        }
    }

    private void auctionInspection(
            CommandSender sender, AuctionOperatorModels.Inspection row
    ) {
        Component inspection = component(sender, "auction-inspect", Map.ofEntries(
                Map.entry("listing", displayListingId(sender, row.listingId())),
                Map.entry("revision", String.valueOf(row.revision())),
                Map.entry("state", row.state().name()),
                Map.entry("seller", knownPlayerName(row.sellerId())),
                Map.entry("price", exact(row.price())),
                Map.entry("item", row.materialKey() + "x" + row.quantity()),
                Map.entry("hash", row.itemHashPrefix()),
                Map.entry("created", TIME.format(row.createdAt())),
                Map.entry("expires", TIME.format(row.expiresAt())),
                Map.entry("terminal", row.terminalAt().map(TIME::format).orElse("NONE")),
                Map.entry("delivery", row.deliveryState().map(Enum::name).orElse("NONE"))));
        if (sender instanceof Player
                && row.state() == AuctionListingState.ACTIVE
                && sender.hasPermission(config.auctionCancelPermission())) {
            String command = "/ah admin cancel " + row.listingId() + " ";
            inspection = inspection
                    .clickEvent(ClickEvent.suggestCommand(command))
                    .hoverEvent(HoverEvent.showText(component(
                            sender,
                            "auction-listing-active-hover",
                            Map.of())));
        }
        sender.sendMessage(inspection);
    }

    private void moneyHelp(CommandSender sender, String topic) {
        if (!hasAnyMoneyPermission(sender)) {
            message(sender, "no-permission", Map.of());
            return;
        }
        if (topic != null) {
            String normalized = topic.toLowerCase(Locale.ROOT);
            if (permittedMoneyTopics(sender).contains(normalized)) {
                moneyTopic(sender, normalized);
                return;
            }
            message(sender, "money-help-unknown", Map.of());
        }
        message(sender, "money-help-header", Map.of());
        for (String permitted : permittedMoneyTopics(sender)) {
            moneyTopic(sender, permitted);
        }
    }

    private void auctionHelp(CommandSender sender, String topic) {
        if (!hasAnyAuctionPermission(sender)) {
            message(sender, "no-permission", Map.of());
            return;
        }
        if (topic != null) {
            String normalized = topic.toLowerCase(Locale.ROOT);
            if (permittedAuctionTopics(sender).contains(normalized)) {
                message(sender, "auction-help-" + normalized, Map.of());
                return;
            }
            message(sender, "auction-help-unknown", Map.of());
        }
        message(sender, "auction-help-header", Map.of());
        for (String permitted : permittedAuctionTopics(sender)) {
            message(sender, "auction-help-" + permitted, Map.of());
        }
    }

    private void unknownMoney(CommandSender sender) {
        moneyHelp(sender, "");
    }

    private void unknownAuction(CommandSender sender) {
        auctionHelp(sender, "");
    }

    private void moneyTopic(CommandSender sender, String topic) {
        message(sender, "money-help-" + topic.toLowerCase(Locale.ROOT), Map.of());
    }

    private boolean hasAnyMoneyPermission(CommandSender sender) {
        return sender.hasPermission(config.moneyInspectPermission())
                || sender.hasPermission(config.moneyAdjustPermission())
                || sender.hasPermission(config.moneyReconcilePermission());
    }

    private boolean canCompleteMoneyTarget(CommandSender sender, String action) {
        return switch (action.toLowerCase(Locale.ROOT)) {
            case "inspect", "history" -> sender.hasPermission(config.moneyInspectPermission());
            case "add", "remove", "set" -> sender.hasPermission(config.moneyAdjustPermission());
            default -> false;
        };
    }

    private boolean hasAnyAuctionPermission(CommandSender sender) {
        return sender.hasPermission(config.auctionInspectPermission())
                || sender.hasPermission(config.auctionCancelPermission())
                || sender.hasPermission(config.auctionIntegrityPermission());
    }

    private List<String> permittedMoneyTopics(CommandSender sender) {
        List<String> permitted = new ArrayList<>();
        if (sender.hasPermission(config.moneyInspectPermission())) {
            permitted.addAll(List.of("inspect", "history"));
        }
        if (sender.hasPermission(config.moneyAdjustPermission())) {
            permitted.addAll(List.of("add", "remove", "set"));
        }
        if (sender.hasPermission(config.moneyInspectPermission())) {
            permitted.add("status");
        }
        if (sender.hasPermission(config.moneyReconcilePermission())) {
            permitted.add("reconcile");
        }
        if (sender.hasPermission(config.moneyAdjustPermission())) {
            permitted.addAll(List.of("confirm", "cancel"));
        }
        return List.copyOf(permitted);
    }

    private List<String> permittedAuctionTopics(CommandSender sender) {
        List<String> permitted = new ArrayList<>();
        if (sender.hasPermission(config.auctionInspectPermission())) {
            permitted.addAll(List.of("inspect", "history"));
        }
        if (sender.hasPermission(config.auctionIntegrityPermission())) {
            permitted.addAll(List.of("integrity", "holds"));
        }
        if (sender.hasPermission(config.auctionCancelPermission())) {
            permitted.addAll(List.of("cancel", "confirm", "abort"));
        }
        return List.copyOf(permitted);
    }

    private boolean available(CommandSender sender) {
        if (config == null || !config.enabled() || closing) {
            if (config != null) {
                message(sender, "unavailable", Map.of());
            } else {
                sender.sendMessage(Component.text("Economy operations are unavailable."));
            }
            return false;
        }
        return true;
    }

    private boolean permission(CommandSender sender, String permission) {
        if (sender.hasPermission(permission)) {
            return true;
        }
        message(sender, "no-permission", Map.of());
        return false;
    }

    private boolean rate(CommandSender sender, String action) {
        long now = clock.millis();
        String key = Actor.of(sender).key() + ":" + action;
        Long allowed = readCooldowns.get(key);
        if (allowed != null && allowed > now) {
            message(sender, "rate-limited", Map.of());
            return false;
        }
        if (readCooldowns.size() > 512) {
            readCooldowns.entrySet().removeIf(entry -> entry.getValue() <= now);
        }
        if (!readCooldowns.containsKey(key) && readCooldowns.size() >= 1024) {
            message(sender, "rate-limited", Map.of());
            return false;
        }
        readCooldowns.put(key, now + config.readCooldownMillis());
        return true;
    }

    private Target target(CommandSender sender, String input) {
        KnownPlayerRegistry.Resolution resolution = knownPlayers.resolve(input);
        if (resolution.status() == KnownPlayerRegistry.Status.EXACT) {
            return new Target(
                    resolution.identity().uuid(),
                    resolution.identity().name());
        }
        message(sender,
                resolution.status() == KnownPlayerRegistry.Status.AMBIGUOUS
                        ? "ambiguous-player" : "unknown-player",
                Map.of());
        return null;
    }

    private MoneyAmount amount(CommandSender sender, String input, boolean zeroAllowed) {
        try {
            MoneyAmount amount = MoneyAmount.parse(input);
            MoneyConfig limits = money.config().orElseThrow();
            if ((!zeroAllowed && !amount.isPositive())
                    || amount.compareTo(limits.maximumBalance()) > 0) {
                throw new IllegalArgumentException("Amount outside operator bounds.");
            }
            return amount;
        } catch (IllegalArgumentException | java.util.NoSuchElementException exception) {
            message(sender, "invalid-amount", Map.of());
            return null;
        }
    }

    private String reason(CommandSender sender, String[] args, int start) {
        String value = Normalizer.normalize(
                String.join(" ", java.util.Arrays.copyOfRange(args, start, args.length)),
                Normalizer.Form.NFC).trim();
        if (value.isBlank() || value.length() > config.maximumReasonLength()
                || value.codePoints().anyMatch(Character::isISOControl)
                || value.chars().anyMatch(character -> Character.isSurrogate((char) character))) {
            message(sender, "invalid-reason", Map.of());
            return null;
        }
        return value;
    }

    private UUID uuid(CommandSender sender, String input) {
        try {
            return UUID.fromString(input);
        } catch (IllegalArgumentException exception) {
            message(sender, "invalid-uuid", Map.of());
            return null;
        }
    }

    private int page(CommandSender sender, String input) {
        try {
            int page = Integer.parseInt(input);
            if (page < 1 || page > 100_000) {
                throw new NumberFormatException();
            }
            return page;
        } catch (NumberFormatException exception) {
            message(sender, "invalid-page", Map.of());
            return -1;
        }
    }

    private OperatorConfirmationStore.Issued put(Pending value) {
        return confirmations.issue(
                value.actor().key(), value.expiresAtMillis(), value);
    }

    private Pending take(Actor actor, Class<? extends Pending> type) {
        return confirmations.takeForActor(actor.key(), type);
    }

    private long expiresAt() {
        return Math.addExact(clock.millis(), config.confirmationSeconds() * 1000L);
    }

    private void message(CommandSender sender, String key, Map<String, String> values) {
        sender.sendMessage(component(sender, key, values));
    }

    private Component component(
            CommandSender sender,
            String key,
            Map<String, String> values
    ) {
        Map<String, String> tokens = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, String> value : values.entrySet()) {
            tokens.put("%" + value.getKey() + "%", value.getValue());
        }
        return ConfigText.parse(config.message(key), tokens);
    }

    private void confirmationActions(
            CommandSender sender,
            String confirmCommand,
            String cancelCommand
    ) {
        Component confirm = component(sender, "confirmation-confirm-button", Map.of())
                .clickEvent(ClickEvent.runCommand(confirmCommand))
                .hoverEvent(HoverEvent.showText(component(
                        sender,
                        "confirmation-confirm-hover",
                        Map.of("command", confirmCommand))));
        Component cancel = component(sender, "confirmation-cancel-button", Map.of())
                .clickEvent(ClickEvent.runCommand(cancelCommand))
                .hoverEvent(HoverEvent.showText(component(
                        sender,
                        "confirmation-cancel-hover",
                        Map.of("command", cancelCommand))));
        sender.sendMessage(confirm.append(Component.space()).append(cancel));
        if (!(sender instanceof Player)) {
            message(sender, "confirmation-console", Map.of(
                    "confirm", confirmCommand,
                    "cancel", cancelCommand));
        }
    }

    private String knownPlayerName(UUID playerId) {
        KnownPlayerRegistry.Resolution resolution = knownPlayers.resolve(playerId.toString());
        return resolution.status() == KnownPlayerRegistry.Status.EXACT
                ? resolution.identity().name()
                : "Unknown player";
    }

    private static String displayListingId(CommandSender sender, UUID listingId) {
        String value = listingId.toString();
        return sender instanceof Player ? value.substring(0, 8) : value;
    }

    private void unavailable(CommandSender sender, Throwable failure, String action) {
        message(sender, "unavailable", Map.of());
        if (failure != null) {
            plugin.getLogger().log(
                    Level.WARNING,
                    action + " failed closed: " + safeFailure(failure),
                    failure);
        }
    }

    private String safeFailure(Throwable failure) {
        String value = failure.getMessage();
        if (value == null || value.isBlank()) {
            return failure.getClass().getSimpleName();
        }
        value = value.replaceAll("[\\r\\n\\t]", " ");
        return value.length() > 192 ? value.substring(0, 192) : value;
    }

    private void main(Runnable action) {
        if (closing || !plugin.isEnabled()) {
            return;
        }
        if (Bukkit.isPrimaryThread()) {
            action.run();
        } else {
            try {
                plugin.getServer().getScheduler().runTask(plugin, action);
            } catch (RuntimeException exception) {
                if (!closing) {
                    plugin.getLogger().log(
                            Level.WARNING,
                            "Could not return economy operator callback to the main thread.",
                            exception);
                }
            }
        }
    }

    private void withActor(Actor actor, java.util.function.Consumer<CommandSender> action) {
        CommandSender sender = actor.sender(plugin);
        if (sender != null) {
            action.accept(sender);
        }
    }

    private static String exact(MoneyAmount amount) {
        return "$" + amount.format();
    }

    private static String[] tail(String[] args) {
        return java.util.Arrays.copyOfRange(args, 1, args.length);
    }

    private static List<String> starts(String prefix, List<String> values) {
        String normalized = prefix.toLowerCase(Locale.ROOT);
        return values.stream()
                .filter(value -> value.startsWith(normalized))
                .sorted()
                .toList();
    }

    private sealed interface Pending permits PendingMoney, PendingAuction {
        Actor actor();

        long expiresAtMillis();
    }

    private record PendingMoney(
            Actor actor,
            long expiresAtMillis,
            Target target,
            MoneyAdminAdjustment adjustment,
            MoneyAmount oldBalance,
            MoneyAmount resulting,
            AtomicBoolean submitted
    ) implements Pending {
    }

    private record PendingAuction(
            Actor actor,
            long expiresAtMillis,
            AuctionOperatorModels.Inspection inspection,
            AuctionOperatorModels.AdminCancel request,
            AtomicBoolean submitted
    ) implements Pending {
    }

    private record Target(UUID uuid, String name) {
    }

    private record Actor(String key, String type, String auditId, String name) {
        static Actor of(CommandSender sender) {
            if (sender instanceof Player player) {
                return new Actor(
                        "PLAYER:" + player.getUniqueId(),
                        "PLAYER",
                        player.getUniqueId().toString(),
                        player.getName());
            }
            return new Actor("CONSOLE", "CONSOLE", "console", "CONSOLE");
        }

        CommandSender sender(ShotzokCorePlugin plugin) {
            if ("CONSOLE".equals(type)) {
                return plugin.getServer().getConsoleSender();
            }
            UUID uuid;
            try {
                uuid = UUID.fromString(auditId);
            } catch (IllegalArgumentException exception) {
                return null;
            }
            Player player = plugin.getServer().getPlayer(uuid);
            return player != null && player.isOnline() ? player : null;
        }
    }
}
