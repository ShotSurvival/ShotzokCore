package com.shotzok.economy.bank;

import com.shotzok.core.*;
import com.shotzok.core.message.MessageDelivery;
import com.shotzok.core.text.ConfigText;
import com.shotzok.core.ui.EconomyUiNavigation;
import com.shotzok.economy.money.*;
import com.shotzok.economy.sell.*;
import com.shotzok.economy.shop.ShopQuantity;
import io.papermc.paper.event.player.AsyncChatEvent;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.*;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.event.player.PlayerQuitEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import org.bukkit.*;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.*;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitTask;

/** Bank presentation and main-thread inventory adapter; money stays in the existing ledger. */
public final class ShotzokBankModule implements Listener {
    private final ShotzokCorePlugin plugin;
    private final ShotzokMoneyModule money;
    private final Map<UUID, Menu> menus = new HashMap<>();
    private final Map<UUID, WithdrawalInput> withdrawalInputs = new ConcurrentHashMap<>();
    private final NamespacedKey receipt = NamespacedKey.fromString("shotzokcore:cash_operation");
    private final NamespacedKey phase = NamespacedKey.fromString("shotzokcore:cash_phase");
    private final NamespacedKey manifest = NamespacedKey.fromString("shotzokcore:cash_manifest");
    private final NamespacedKey control = NamespacedKey.fromString("shotzokcore:sell_ui_control");
    private BankConfig config;
    private BankPersistenceService store;
    private CashTransfers transfers;
    private PlayerInventoryBarrier barrier;
    private CashGuards guards;
    private CashStacks stacks;
    private CashPresentation presentation;
    private DupeReviewMenu review;
    private PlayerDataDurabilityVerifier verifier;
    private BukkitTask task;
    private boolean active;
    private boolean taxInFlight;
    private long taxCursor;
    private final com.shotzok.reports.WebhookDispatcher webhooks = new com.shotzok.reports.WebhookDispatcher();
    private boolean webhookInFlight;
    private long nextWebhookAttempt;
    private int webhookFailures;
    private final Map<String, Resolution> confirmations = new HashMap<>();
    private final Map<UUID, CashCheckout> fundingCheckouts = new HashMap<>();
    private final Map<UUID, ReturnView> returnToBank = new HashMap<>();
    private final Map<UUID, CompletableFuture<Boolean>> sellPayouts = new HashMap<>();

    /** Called on the main thread before the original, idempotent checkout API. */
    public CompletableFuture<Boolean> checkout(CashCheckout checkout) {
        // A Bank that failed to start cannot touch cash, so every purchase is Bank-only:
        // the caller's ordinary idempotent debit decides. A cash plan left prepared by an
        // earlier run keeps its reservation and settles the same operation idempotently
        // once the Bank recovers, so its converted value can only land in the bank.
        if (!active) return CompletableFuture.completedFuture(true);
        CompletableFuture<Boolean> result = new CompletableFuture<>();
        if (fundingCheckouts.putIfAbsent(checkout.player(), checkout) != null) return CompletableFuture.failedFuture(new IllegalStateException("Cash checkout busy"));
        store.cashOperation(checkout.cashOperation()).whenComplete((existing, failure) -> main(() -> {
            if (failure != null) { result.completeExceptionally(failure); return; }
            if (existing.isPresent()) {
                var operation = existing.get();
                if (!checkout.equals(operation.plan().checkout())) { result.completeExceptionally(new IllegalStateException("Checkout conflict")); return; }
                if (operation.result().state() == CashResult.State.COMPLETED) { result.complete(true); return; }
                if (!operation.result().prepared()) { result.complete(false); return; }
                transfers.exchange(operation.plan(), true).whenComplete((done, error) -> complete(result, done, error)); return;
            }
            store.checkoutRecorded(checkout.operation()).whenComplete((recorded, readFailure) -> main(() -> {
            if (readFailure != null) { result.completeExceptionally(readFailure); return; }
            if (Boolean.TRUE.equals(recorded)) { result.complete(true); return; }
            Player player = Bukkit.getPlayer(checkout.player());
            if (player == null || !player.isOnline() || transfers.blocked(checkout.player())) { result.complete(false); return; }
            FundingPreferences.Mode mode = FundingPreferences.get(player, checkout.kind());
            if (mode == FundingPreferences.Mode.BANK) { result.complete(true); return; }
            ItemStack[] before = player.getInventory().getStorageContents();
            ItemStack[] after = Arrays.stream(before).map(item -> item == null ? null : item.clone()).toArray(ItemStack[]::new);
            List<CashToken> inputs = new ArrayList<>(); Set<UUID> serials = new HashSet<>(); long value = 0;
            for (int slot = 0; slot < after.length && value < checkout.priceCents(); slot++) {
                if (!CashItems.marked(after[slot])) continue;
                var tokens = CashItems.claims(after[slot]);
                if (tokens.isEmpty() || !CashItems.validAmount(after[slot], tokens.get())
                        || tokens.get().stream().anyMatch(token -> !serials.add(token.serial()))) {
                    message(player, "invalid-cash"); result.complete(false); return;
                }
                int count = tokens.get().size();
                if (CashItems.physical(after[slot])) {
                    long needed = checkout.priceCents() - value;
                    count = (int) Math.min(count, 1 + (needed - 1) / tokens.get().getFirst().denominationCents());
                }
                inputs.addAll(tokens.get().subList(0, count));
                for (var token : tokens.get().subList(0, count)) value = Math.addExact(value, token.valueCents());
                after[slot] = count == tokens.get().size() ? null : stack(tokens.get().subList(count, tokens.get().size()));
            }
            if (mode == FundingPreferences.Mode.CASH && value < checkout.priceCents()) { message(player, "insufficient-funds"); result.complete(false); return; }
            if (inputs.isEmpty()) { result.complete(true); return; }
            var plan = new CashPlan(checkout.cashOperation(), checkout.player(), CashPlan.Kind.CHECKOUT, inputs, List.of(),
                    ItemStack.serializeItemsAsBytes(before), ItemStack.serializeItemsAsBytes(after), checkout);
            // Money Shop's owned purchase screen contains only controls; its inventory barrier
            // holds them still while cash is saved. Keep that screen and its selected quantity.
            if (!keepsShopPurchaseView(checkout.player())) {
                menus.remove(player.getUniqueId()); player.closeInventory();
            }
            transfers.exchange(plan, false).whenComplete((done, error) -> complete(result, done, error));
            }));
        }));
        return result.whenComplete((done, failure) -> fundingCheckouts.remove(checkout.player(), checkout));
    }
    private boolean keepsShopPurchaseView(UUID player) {
        CashCheckout checkout = fundingCheckouts.get(player);
        return checkout != null && checkout.kind() == CashCheckout.Kind.SHOP && plugin.hasShopPurchaseView(player);
    }
    private static void complete(CompletableFuture<Boolean> target, Boolean result, Throwable error) {
        if (error != null) target.completeExceptionally(error); else target.complete(Boolean.TRUE.equals(result));
    }
    private void toggleFunding(Player player, CashCheckout.Kind kind, Menu menu) {
        FundingPreferences.cycle(player, kind);
        putFunding(player, kind, menu); sound(player, "navigate");
    }
    private void putFunding(Player player, CashCheckout.Kind kind, Menu menu) {
        put(menu, kind == CashCheckout.Kind.SHOP ? "shop-funding" : "auction-funding",
                Map.of("mode", config.text("funding-labels." + FundingPreferences.get(player, kind).name().toLowerCase(Locale.ROOT))));
    }

    public ShotzokBankModule(ShotzokCorePlugin plugin, ShotzokMoneyModule money) { this.plugin = plugin; this.money = money; }

    /**
     * Reads only the bank-tax collection period and hands it to Money before the Money
     * database starts, so any posting made before this module enables collects on the
     * configured boundary. A missing or invalid file is reported later by {@link #onEnable()}.
     */
    public void primeTaxPeriod() {
        var path = plugin.getDataFolder().toPath().resolve("bank.yml");
        if (!Files.exists(path)) return;
        try {
            money.setBankTaxPeriodDays(TaxSchedule.read(StrictYamlConfigLoader.load(path).yaml()).periodDays());
        } catch (IOException | RuntimeException ignored) {
            // onEnable validates the whole file and disables the Bank with the full reason.
        }
    }

    private String periodRate(int dailyBasisPoints) {
        int days = config == null ? 1 : config.taxPeriodDays();
        return new java.math.BigDecimal((long) dailyBasisPoints * days).movePointLeft(2).stripTrailingZeros().toPlainString();
    }

    /**
     * A Bank window title. {@code %tax-in%} is the time until the next tax collection,
     * which is the same for every account: collections fall on fixed UTC-midnight
     * boundaries every configured period.
     */
    private net.kyori.adventure.text.Component menuTitle(String key) {
        String text = config.text(key);
        if (text.contains("%tax-in%")) {
            long now = System.currentTimeMillis();
            text = text.replace("%tax-in%", taxCountdown(now, BankTaxAccrual.nextCollection(now, config.taxPeriodDays()),
                    config.yaml().getString("gui.tax-countdown.day", "d"), config.yaml().getString("gui.tax-countdown.hour", "h"),
                    config.yaml().getString("gui.tax-countdown.minute", "m")));
        }
        return ConfigText.parse(text);
    }

    /** Largest two units until {@code next}: 1d 5h, 5h 20m or 20m, rounded up to a whole minute. */
    static String taxCountdown(long now, long next, String day, String hour, String minute) {
        long minutes = Math.max(1L, (Math.max(0L, next - now) + 59_999L) / 60_000L);
        long days = minutes / 1440L, hours = minutes % 1440L / 60L, mins = minutes % 60L;
        if (days > 0) return days + day + (hours > 0 ? " " + hours + hour : "");
        if (hours > 0) return hours + hour + (mins > 0 ? " " + mins + minute : "");
        return mins + minute;
    }

    private String periodHours() {
        return Integer.toString((config == null ? 1 : config.taxPeriodDays()) * 24);
    }

    public void onEnable() {
        try {
            var path = plugin.getDataFolder().toPath().resolve("bank.yml");
            if (!Files.exists(path)) plugin.saveResource("bank.yml", false);
            config = BankConfig.read(StrictYamlConfigLoader.load(path).yaml());
            store = money.bankPersistence().orElseThrow();
            var worlds = Bukkit.getWorlds();
            if (worlds.isEmpty()) throw new IOException("Primary world unavailable");
            verifier = new PlayerDataFileDurabilityVerifier(Bukkit.getWorldContainer().toPath(),
                    worlds.getFirst().getWorldFolder().toPath().resolve("playerdata"), 1024, plugin.getLogger());
            transfers = new CashTransfers(store, new TransferPort(), this::main);
            barrier = new PlayerInventoryBarrier(this::blocked);
            guards = new CashGuards(this, plugin);
            stacks = new CashStacks(this, plugin);
            presentation = new CashPresentation(this);
            review = new DupeReviewMenu(plugin, this, store);
            active = true;
            Bukkit.getPluginManager().registerEvents(this, plugin);
            Bukkit.getPluginManager().registerEvents(barrier, plugin);
            Bukkit.getPluginManager().registerEvents(guards, plugin);
            Bukkit.getPluginManager().registerEvents(stacks, plugin);
            Bukkit.getPluginManager().registerEvents(review, plugin);
            Bukkit.getOnlinePlayers().forEach(player -> transfers.recover(player.getUniqueId()));
            store.configureBankTax(config.taxBasisPoints(), config.taxPeriodDays()).whenComplete((accepted, failure) -> main(() -> {
                if (failure != null) plugin.getLogger().log(Level.SEVERE, "Bank tax configuration failed; preserved policy remains authoritative", failure);
                else if (!Boolean.TRUE.equals(accepted)) plugin.getLogger().warning("The configured bank tax rate could not replace the stored schedule "
                        + "(accruals already reach the scheduled rate, e.g. after a clock rollback); preserved policy remains authoritative");
            }));
            task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20, 20);
        } catch (IOException | RuntimeException failure) {
            plugin.getLogger().log(Level.SEVERE, "Bank unavailable: configuration or recovery initialization failed", failure);
            onDisable();
        }
    }

    public void onDisable() {
        active = false;
        List.copyOf(sellPayouts.values()).forEach(result -> result.complete(false));
        sellPayouts.clear();
        confirmations.clear(); returnToBank.clear(); fundingCheckouts.clear(); withdrawalInputs.clear();
        if (task != null) task.cancel();
        if (transfers != null) transfers.close();
        if (barrier != null) HandlerList.unregisterAll(barrier);
        if (guards != null) HandlerList.unregisterAll(guards);
        if (stacks != null) HandlerList.unregisterAll(stacks);
        if (review != null) review.close();
        HandlerList.unregisterAll(this);
        closeMenus();
        if (verifier != null) verifier.shutdown(1000);
    }

    private void tick() {
        confirmations.entrySet().removeIf(entry -> System.nanoTime() > entry.getValue().expires());
        Bukkit.getOnlinePlayers().forEach(player -> transfers.recover(player.getUniqueId()));
        presentation.scanOne();
        guards.scanOne();
        dispatchWebhook();
        if (!taxInFlight) {
            taxInFlight = true;
            store.sweepBankTax(taxCursor, config.yaml().getInt("tax.sweep-page-size")).whenComplete((cursor, failure) -> main(() -> {
                taxInFlight = false;
                if (failure == null) taxCursor = cursor;
            }));
        }
    }

    private void dispatchWebhook() {
        if (plugin.discordOwnsDelivery("dupes")) return;
        if (webhookInFlight || System.nanoTime() < nextWebhookAttempt) return;
        String endpoint = System.getenv(config.text("webhook.environment-variable"));
        if (endpoint == null || endpoint.isBlank()) return;
        webhookInFlight = true;
        BankConfig alertConfig = config;
        store.cashNotifications().whenComplete((entries, readFailure) -> main(() -> {
            if (readFailure != null || entries == null || entries.isEmpty()) { webhookInFlight = false; nextWebhookAttempt = System.nanoTime() + 10_000_000_000L; return; }
            DupeCase entry = entries.getFirst();
            var values = caseValues(entry);
            CompletableFuture<Boolean> delivery;
            if (alertConfig.webhook() != null) delivery = webhooks.sendEmbed(endpoint, alertConfig.webhook().render(entry, values));
            else {
                String content = alertConfig.text("webhook.title") + "\n" + alertConfig.text("webhook.content");
                for (var value : values.entrySet()) content = content.replace("%" + value.getKey() + "%", value.getValue());
                delivery = webhooks.sendContent(endpoint, content);
            }
            delivery.whenComplete((sent, failure) -> {
                CompletableFuture<Boolean> acknowledged = failure == null && Boolean.TRUE.equals(sent)
                        ? store.acknowledgeCashNotification(entry.id(), entry.updatedAtMillis()) : CompletableFuture.completedFuture(false);
                acknowledged.whenComplete((done, ackFailure) -> main(() -> {
                    webhookInFlight = false;
                    webhookFailures = ackFailure == null && Boolean.TRUE.equals(done) ? 0 : Math.min(6, webhookFailures + 1);
                    nextWebhookAttempt = System.nanoTime() + Math.min(60, 1L << webhookFailures) * 1_000_000_000L;
                }));
            });
        }));
    }

    public static boolean handlesCommand(String command) {
        return switch (command.toLowerCase(Locale.ROOT)) {
            case "bank", "dupe", "deposit", "withdraw" -> true;
            default -> false;
        };
    }

    private static String[] bankArguments(String command, String[] args) {
        if (!command.equalsIgnoreCase("deposit") && !command.equalsIgnoreCase("withdraw")) return args;
        String[] expanded = new String[args.length + 1];
        expanded[0] = command.toLowerCase(Locale.ROOT);
        System.arraycopy(args, 0, expanded, 1, args.length);
        return expanded;
    }

    public boolean onCommand(CommandSender sender, String command, String[] args) {
        args = bankArguments(command, args);
        if (config == null) return true;
        if (!active) { message(sender, "unavailable"); return true; }
        if (command.equals("dupe")) return dupe(sender, args);
        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            if (!sender.hasPermission(config.text("permissions.reload"))) { message(sender, "no-permission"); return true; }
            reload(sender); return true;
        }
        if (!(sender instanceof Player player)) { message(sender, "player-only"); return true; }
        if (!available(player)) return true;
        boolean origin = Arrays.asList(args).contains("__menu");
        try {
            if (args.length == 0 || args.length == 1 && origin) open(player, origin, false);
            else if (args[0].equalsIgnoreCase("deposit") && args.length == 2 && args[1].equalsIgnoreCase("all"))
                transfer(player, CashPlan.Kind.DEPOSIT, 0, true);
            else if (args[0].equalsIgnoreCase("withdraw") && args.length == 2 && args[1].equalsIgnoreCase("all"))
                withdrawAll(player);
            else if (args[0].equalsIgnoreCase("deposit") && args.length <= 2) {
                int count = 0;
                if (args.length == 2) {
                    try { count = Integer.parseInt(args[1]); }
                    catch (NumberFormatException invalid) { message(player, "deposit-amount"); return true; }
                    if (count <= 0) { message(player, "deposit-amount"); return true; }
                }
                transfer(player, CashPlan.Kind.DEPOSIT, count);
            }
            else if (args[0].equalsIgnoreCase("withdraw") && args.length == 1) open(player, false, true);
            else if (args[0].equalsIgnoreCase("withdraw") && args.length == 2) withdraw(player, args[1]);
            else message(player, "usage");
        } catch (IllegalArgumentException failure) { message(player, "usage"); }
        return true;
    }

    public List<String> tabComplete(CommandSender sender, String command, String[] args) {
        args = bankArguments(command, args);
        if (config != null && args.length == 2 && !command.equals("dupe")
                && (args[0].equalsIgnoreCase("deposit") || args[0].equalsIgnoreCase("withdraw"))) {
            return "all".startsWith(args[1].toLowerCase(Locale.ROOT)) ? List.of("all") : List.of();
        }
        if (config == null || args.length != 1) return List.of();
        List<String> options = command.equals("dupe") ? List.of("help", "view", "history", "retry", "note", "resolve", "dismiss", "release", "reissue", "confirm", "reload")
                : sender.hasPermission(config.text("permissions.reload")) ? List.of("deposit", "withdraw", "reload") : List.of("deposit", "withdraw");
        if (command.equals("dupe") && !sender.hasPermission(config.text("permissions.review"))) return List.of();
        String prefix = args[0].toLowerCase(Locale.ROOT);
        return options.stream().filter(value -> value.startsWith(prefix)).toList();
    }

    private void open(Player player, boolean origin, boolean amount) { open(player, origin, amount, 1); }
    private void open(Player player, boolean origin, boolean amount, int bills) {
        withdrawalInputs.remove(player.getUniqueId());
        String title = amount ? "gui.amount-title" : "gui.title";
        Menu menu = reuse(player, origin, amount ? Screen.AMOUNT : Screen.BANK, title);
        boolean reused = menu != null;
        if (!reused) {
            menu = new Menu(player.getUniqueId(), origin, amount ? Screen.AMOUNT : Screen.BANK);
            menu.inventory = Bukkit.createInventory(menu, 27, menuTitle(title));
            menu.title = title;
        }
        menu.bills = Math.min(bills, config.maximumBills());
        int generation = ++menu.generation;
        menus.put(menu.owner, menu);
        Menu shown = menu;
        if (amount) renderWithdrawal(menu);
        else {
            for (String button : List.of("deposit", "withdraw", origin ? "back" : "close")) put(menu, button, Map.of());
            putFunding(player, CashCheckout.Kind.SHOP, menu); putFunding(player, CashCheckout.Kind.AUCTION, menu);
            put(menu, "balance", Map.of("balance", "…", "available", "…", "tax", "…", "balance-exact", "…", "available-exact", "…",
                    "tax-exact", "…", "rate", "…", "period", periodHours()));
            store.bankSnapshot(menu.owner).whenComplete((snapshot, failure) -> main(() -> {
                // The window is reused across screens, so a late balance must still belong to this render.
                if (menus.get(shown.owner) != shown || shown.generation != generation || !player.isOnline()) return;
                if (failure != null) { message(player, "unavailable"); return; }
                put(shown, "balance", Map.of("balance", menuAmount(snapshot.balanceCents()), "available", menuAmount(snapshot.availableCents()),
                        "tax", menuAmount(snapshot.nextTaxCents()), "balance-exact", format(snapshot.balanceCents()),
                        "available-exact", format(snapshot.availableCents()), "tax-exact", format(snapshot.nextTaxCents()),
                        "rate", periodRate(snapshot.dailyBasisPoints()), "period", periodHours()));
            }));
        }
        if (reused) sound(player, "navigate");
        else { player.openInventory(menu.inventory); sound(player, "open"); }
    }

    /**
     * Switching Bank screens reuses the window the player already has open: a new window
     * makes the client close and reopen the screen, recentering the mouse on every click.
     * Only the title is resent when it differs. Returns null when no own Bank window is open.
     */
    /** The player's own Bank window: every click in it is cancelled, so a transfer may run with it open. */
    private static boolean ownBankView(Player player) {
        Inventory top = openTop(player);
        return top != null && top.getHolder(false) instanceof Menu menu && menu.owner.equals(player.getUniqueId());
    }
    private static Inventory openTop(Player player) {
        InventoryView view = player.getOpenInventory();
        return view == null ? null : view.getTopInventory();
    }
    private Menu reuse(Player player, boolean origin, Screen screen, String title) {
        Inventory top = openTop(player);
        if (top == null || !(top.getHolder(false) instanceof Menu open)
                || !open.owner.equals(player.getUniqueId()) || open.inventory.getSize() != 27) return null;
        open.origin = origin; open.screen = screen; open.inventory.clear();
        if (!title.equals(open.title)) {
            player.getOpenInventory().setTitle(LegacyComponentSerializer.legacySection().serialize(menuTitle(title)));
            open.title = title;
        }
        return open;
    }

    private int maximumWithdrawalBills() {
        return (int) Math.min(36L * config.maximumBills(), MoneyAmount.HARD_MAX_CENTS / config.denomination());
    }
    private void renderWithdrawal(Menu menu) {
        menu.inventory.clear();
        long total = Math.multiplyExact(config.denomination(), menu.bills);
        var values = Map.of("quantity", "" + menu.bills, "denomination", format(config.denomination()),
                "total", menuTotal(total), "total-exact", format(total));
        var preview = icon(config.buttons().get("amount"), values);
        preview.setAmount(menu.bills);
        if (config.buttons().get("amount").slot() != BankConfig.HIDDEN) menu.inventory.setItem(config.buttons().get("amount").slot(), preview);
        put(menu, "cancel", values); put(menu, "confirm", values);
        for (var step : config.steps()) {
            if (step.plusSlot() != BankConfig.HIDDEN && ShopQuantity.canAdjust(menu.bills, step.amount(), config.maximumBills()))
                menu.inventory.setItem(step.plusSlot(), icon(config.buttons().get("increase"), Map.of("amount", "" + step.amount())));
            if (step.minusSlot() != BankConfig.HIDDEN && ShopQuantity.canAdjust(menu.bills, -step.amount(), config.maximumBills()))
                menu.inventory.setItem(step.minusSlot(), icon(config.buttons().get("decrease"), Map.of("amount", "" + step.amount())));
        }
    }

    private boolean available(Player player) {
        if (!active || !player.isOnline() || !config.yaml().getBoolean("enabled")) { message(player, "unavailable"); return false; }
        if (!player.hasPermission(config.text("permissions.use"))) { message(player, "no-permission"); return false; }
        UUID id = player.getUniqueId();
        if (blocked(id) || plugin.hasEventInventory(id) || plugin.hasShopInventoryTransfer(id)
                || plugin.hasSellInventoryTransfer(id) || plugin.hasAuctionInventoryTransfer(id)) { message(player, "busy"); return false; }
        return true;
    }

    private void requestWithdrawal(Player player, Menu menu) {
        int bills = menu.bills;
        Menu input = reuse(player, menu.origin, Screen.INPUT, "gui.amount-title");
        boolean reused = input != null;
        if (!reused) {
            input = new Menu(menu.owner, menu.origin, Screen.INPUT);
            input.inventory = Bukkit.createInventory(input, 27, menuTitle("gui.amount-title"));
            input.title = "gui.amount-title";
        }
        input.bills = bills; input.generation++;
        menus.put(input.owner, input); put(input, "input", Map.of()); put(input, "cancel", Map.of());
        if (!reused) player.openInventory(input.inventory);
        var pending = new WithdrawalInput(menu.origin, menu.bills, System.nanoTime() + 120_000_000_000L);
        withdrawalInputs.put(player.getUniqueId(), pending);
        Bukkit.getScheduler().runTaskLater(plugin, () -> withdrawalInputs.remove(player.getUniqueId(), pending), 2400);
        if (!plugin.bankDialogs(player)) return;
        var submit = ActionButton.builder(ConfigText.parse(config.text("withdraw-input.submit"))).action(DialogAction.customClick((response, audience) -> {
            if (audience instanceof Player clicked && clicked.getUniqueId().equals(player.getUniqueId()))
                main(() -> acceptWithdrawal(clicked, pending, response.getText("amount")));
        }, ClickCallback.Options.builder().uses(1).lifetime(Duration.ofMinutes(2)).build())).build();
        var cancel = ActionButton.builder(ConfigText.parse(config.text("withdraw-input.cancel"))).action(DialogAction.customClick((response, audience) -> {
            if (audience instanceof Player clicked && clicked.getUniqueId().equals(player.getUniqueId())) main(() -> {
                if (withdrawalInputs.remove(clicked.getUniqueId(), pending)) { clicked.closeDialog(); open(clicked, menu.origin, true, menu.bills); }
            });
        }, ClickCallback.Options.builder().uses(1).lifetime(Duration.ofMinutes(2)).build())).build();
        player.showDialog(Dialog.create(factory -> factory.empty().base(DialogBase.builder(menuTitle("gui.amount-title"))
                .canCloseWithEscape(true).pause(false).afterAction(DialogBase.DialogAfterAction.CLOSE)
                .inputs(List.of(DialogInput.text("amount", ConfigText.parse(config.text("withdraw-input.label"))).maxLength(24).build())).build())
                .type(DialogType.multiAction(List.of(submit), cancel, 1))));
    }

    private void acceptWithdrawal(Player player, WithdrawalInput expected, String value) {
        if (!withdrawalInputs.remove(player.getUniqueId(), expected)) return;
        player.closeDialog();
        if (!available(player)) return;
        String cleaned = value == null ? "" : value.strip();
        if (System.nanoTime() > expected.expires || cleaned.equalsIgnoreCase(config.text("withdraw-input.cancel-word"))) {
            open(player, expected.origin, true, expected.bills); return;
        }
        int bills = parseWithdrawal(player, cleaned);
        if (bills > config.maximumBills()) {
            message(player, "withdraw-menu-limit", Map.of("maximum", "" + config.maximumBills(),
                    "value", format(Math.multiplyExact(config.denomination(), config.maximumBills()))));
            bills = 0;
        }
        open(player, expected.origin, true, bills > 0 ? bills : expected.bills);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void withdrawalChat(AsyncChatEvent event) {
        WithdrawalInput pending = withdrawalInputs.get(event.getPlayer().getUniqueId());
        if (pending == null || !pending.chat) return;
        event.setCancelled(true);
        String amount = PlainTextComponentSerializer.plainText().serialize(event.message());
        main(() -> acceptWithdrawal(event.getPlayer(), pending, amount));
    }
    @EventHandler public void quit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        withdrawalInputs.remove(id);
        // A checkout that never reached a durable cash plan must not freeze the player
        // after rejoining. Anything prepared, unresolved or held keeps its barrier.
        if (transfers == null || !transfers.blocked(id)) fundingCheckouts.remove(id);
    }

    static long withdrawalBills(String input, long denomination) {
        long cents = CompactMoneyParser.parsePositive(input).cents();
        if (cents % denomination != 0) throw new IllegalArgumentException("Withdraw whole bills only");
        return cents / denomination;
    }

    /**
     * {@code /withdraw all}: as many whole bills as the available balance pays for and the
     * inventory can hold, topping up existing stacks of the same denomination first.
     */
    private void withdrawAll(Player player) {
        store.bankSnapshot(player.getUniqueId()).whenComplete((snapshot, failure) -> main(() -> {
            if (!player.isOnline()) return;
            if (failure != null || snapshot == null) { message(player, "unavailable"); return; }
            if (!available(player)) return;
            int bills = withdrawAllBills(snapshot.availableCents(), config.denomination(),
                    withdrawalCapacity(player.getInventory().getStorageContents()), maximumWithdrawalBills());
            if (bills <= 0) {
                message(player, snapshot.availableCents() < config.denomination() ? "insufficient-funds" : "inventory-full");
                return;
            }
            transfer(player, CashPlan.Kind.WITHDRAW, bills);
        }));
    }
    static int withdrawAllBills(long availableCents, long denomination, long capacity, int maximum) {
        return (int) Math.max(0L, Math.min(Math.min(availableCents / denomination, capacity), maximum));
    }
    /** How many new bills fit: empty slots hold a full stack, same-denomination stacks their free space. */
    long withdrawalCapacity(ItemStack[] slots) {
        long denomination = config.denomination(); int maximum = config.maximumBills(); long capacity = 0;
        for (ItemStack item : slots) {
            if (item == null || item.getType().isAir()) { capacity += maximum; continue; }
            if (!CashItems.physical(item)) continue;
            var claims = CashItems.claims(item);
            if (claims.isEmpty() || !CashItems.validAmount(item, claims.get())) continue;
            if (claims.get().stream().allMatch(token -> token.denominationCents() == denomination))
                capacity += Math.max(0, maximum - claims.get().size());
        }
        return capacity;
    }
    private boolean withdraw(Player player, String amount) {
        int bills = parseWithdrawal(player, amount);
        return bills > 0 && transfer(player, CashPlan.Kind.WITHDRAW, bills);
    }
    private int parseWithdrawal(Player player, String amount) {
        final long bills;
        try { bills = withdrawalBills(amount, config.denomination()); }
        catch (IllegalArgumentException invalid) {
            message(player, "withdraw-amount", Map.of("denomination", format(config.denomination()))); return 0;
        }
        if (bills > maximumWithdrawalBills()) { message(player, "inventory-full"); return 0; }
        return (int) bills;
    }

    private void put(Menu menu, String key, Map<String, String> values) {
        var button = config.buttons().get(key); if (button.slot() == BankConfig.HIDDEN) return; menu.inventory.setItem(button.slot(), icon(button, values));
    }
    private ItemStack icon(BankConfig.Button button, Map<String, String> values) {
        var item = new ItemStack(button.material()); var meta = item.getItemMeta();
        meta.displayName(ConfigText.item(button.name(), values));
        meta.lore(button.lore().stream().filter(line -> !line.isEmpty()).map(line -> ConfigText.item(line, values)).toList());
        meta.getPersistentDataContainer().set(control, PersistentDataType.BYTE, (byte) 1); item.setItemMeta(meta); return item;
    }

    @EventHandler public void click(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder(false) instanceof Menu menu)) return;
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player) || !menu.owner.equals(player.getUniqueId())
                || menus.get(menu.owner) != menu || blocked(menu.owner) || !event.isLeftClick() && !event.isRightClick()) return;
        if (!available(player)) return;
        int slot = event.getRawSlot();
        if (menu.screen == Screen.AMOUNT) {
            if (!event.isLeftClick() || event.isShiftClick()) return;
            if (at(slot, "cancel")) open(player, menu.origin, false);
            else if (at(slot, "confirm")) transfer(player, CashPlan.Kind.WITHDRAW, menu.bills);
            else if (at(slot, "amount")) requestWithdrawal(player, menu);
            else for (var step : config.steps()) {
                int delta = slot < 0 ? 0 : slot == step.plusSlot() ? step.amount() : slot == step.minusSlot() ? -step.amount() : 0;
                if (ShopQuantity.canAdjust(menu.bills, delta, config.maximumBills())) {
                    menu.bills = ShopQuantity.adjust(menu.bills, delta, config.maximumBills());
                    renderWithdrawal(menu); sound(player, "navigate"); break;
                }
            }
        } else if (menu.screen == Screen.INPUT) {
            if (at(slot, "cancel")) open(player, menu.origin, true, menu.bills);
            else if (at(slot, "input")) {
                WithdrawalInput pending = withdrawalInputs.get(menu.owner);
                if (pending == null) { requestWithdrawal(player, menu); pending = withdrawalInputs.get(menu.owner); }
                pending.chat = true; menus.remove(menu.owner); player.closeDialog(); player.closeInventory();
                message(player, "withdraw-input", Map.of("cancel", config.text("withdraw-input.cancel-word")));
            }
        } else if (at(slot, "withdraw")) open(player, menu.origin, true);
        else if (at(slot, "shop-funding")) toggleFunding(player, CashCheckout.Kind.SHOP, menu);
        else if (at(slot, "auction-funding")) toggleFunding(player, CashCheckout.Kind.AUCTION, menu);
        else if (at(slot, "deposit")) transfer(player, CashPlan.Kind.DEPOSIT, 0);
        else if (at(slot, menu.origin ? "back" : "close")) {
            menus.remove(menu.owner); player.closeInventory(); if (menu.origin) player.performCommand("menu");
        }
    }

    @EventHandler public void drag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder(false) instanceof Menu) event.setCancelled(true);
    }
    @EventHandler public void close(InventoryCloseEvent event) {
        if (!(event.getInventory().getHolder(false) instanceof Menu menu) || !(event.getPlayer() instanceof Player player)) return;
        if (menus.get(menu.owner) != menu) return;
        menus.remove(menu.owner); withdrawalInputs.remove(menu.owner);
        if (menu.origin) EconomyUiNavigation.returnAfterPlayerClose(plugin, event, () -> !menus.containsKey(menu.owner),
                () -> !blocked(menu.owner), () -> player.performCommand("menu"));
    }
    @EventHandler public void join(PlayerJoinEvent event) { if (active) transfers.recover(event.getPlayer().getUniqueId()); }
    private boolean at(int slot, String button) { return slot >= 0 && slot == config.buttons().get(button).slot(); }

    void depositHeldFromClick(Player player) {
        if (available(player) && EconomyUiNavigation.isOrdinaryPlayerView(player)) {
            transfer(player, CashPlan.Kind.DEPOSIT, player.isSneaking() ? 0 : 1);
        }
    }

    /** Only the live durable Sell receipt triggers conversion. Challenge receipts remain unchanged. */
    public CompletableFuture<Boolean> paySellCash(CompletedSellReceipt receipt) {
        var inFlight = sellPayouts.get(receipt.saleId());
        if (inFlight != null) return inFlight;
        Player player = Bukkit.getPlayer(receipt.playerId());
        if (!canPaySellCash(player) || receipt.total().cents() <= config.sellPayoutThreshold()) {
            return CompletableFuture.completedFuture(false);
        }
        var result = new CompletableFuture<Boolean>();
        sellPayouts.put(receipt.saleId(), result);
        result.whenComplete((paid, failure) -> sellPayouts.remove(receipt.saleId(), result));
        UUID operation = sellPayoutOperation(receipt.saleId());
        store.cashOperation(operation).whenComplete((existing, lookupFailure) -> main(() -> {
            if (lookupFailure != null || existing == null || existing.isPresent()) {
                result.complete(false);
                // The original transfer owns any pending delivery and resumes through normal recovery.
                return;
            }
            if (!canPaySellCash(player)) { result.complete(false); return; }
            store.bankSnapshot(receipt.playerId()).whenComplete((balance, failure) -> main(() -> {
                if (failure != null || balance == null || !canPaySellCash(player)) { result.complete(false); return; }
                int bills = sellPayoutBills(receipt.total().cents(), config.sellPayoutThreshold(),
                        config.denomination(), balance.availableCents(),
                        withdrawalCapacity(player.getInventory().getStorageContents()), maximumWithdrawalBills());
                if (bills == 0 || !transfer(player, CashPlan.Kind.WITHDRAW, bills, false, operation, result)) {
                    result.complete(false);
                }
            }));
        }));
        return result;
    }

    private boolean canPaySellCash(Player player) {
        if (!active || config == null || !config.yaml().getBoolean("enabled") || player == null
                || !player.isOnline() || player.isDead() || Bukkit.getPlayer(player.getUniqueId()) != player
                || !player.hasPermission(config.text("permissions.use"))
                || !plugin.sellCashPayoutEnabled(player.getUniqueId())
                || !EconomyUiNavigation.isOrdinaryPlayerView(player)) return false;
        UUID id = player.getUniqueId();
        return !blocked(id) && !plugin.hasEventInventory(id) && !plugin.hasShopInventoryTransfer(id)
                && !plugin.hasSellInventoryTransfer(id) && !plugin.hasAuctionInventoryTransfer(id);
    }

    static UUID sellPayoutOperation(UUID sale) {
        return UUID.nameUUIDFromBytes(("shotzokcore:sell-cash:" + sale)
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    static int sellPayoutBills(long saleCents, long threshold, long denomination,
            long availableCents, long capacity, int maximum) {
        return saleCents <= threshold ? 0 : withdrawAllBills(
                Math.min(saleCents, availableCents), denomination, capacity, maximum);
    }

    boolean transfer(Player player, CashPlan.Kind kind, int bills) { return transfer(player, kind, bills, false); }

    /** {@code depositAll} deposits every valid cash stack in the 36 storage slots instead of only the held one. */
    boolean transfer(Player player, CashPlan.Kind kind, int bills, boolean depositAll) {
        return transfer(player, kind, bills, depositAll, UUID.randomUUID(), null);
    }

    private boolean transfer(Player player, CashPlan.Kind kind, int bills, boolean depositAll, UUID operation,
            CompletableFuture<Boolean> completion) {
        if (kind != CashPlan.Kind.WITHDRAW && kind != CashPlan.Kind.DEPOSIT) throw new IllegalArgumentException("Unsupported Bank action");
        if (kind == CashPlan.Kind.WITHDRAW && (bills < 1 || bills > 36 * config.maximumBills()) || bills < 0) throw new IllegalArgumentException();
        ItemStack[] before = player.getInventory().getStorageContents();
        ItemStack[] after = Arrays.stream(before).map(item -> item == null ? null : item.clone()).toArray(ItemStack[]::new);
        List<CashToken> inputs = new ArrayList<>(), outputs = new ArrayList<>();
        if (kind == CashPlan.Kind.WITHDRAW) {
            for (int i = 0; i < bills; i++) outputs.add(CashToken.issue(config.denomination(), 1));
        } else if (kind == CashPlan.Kind.DEPOSIT && depositAll) {
            for (int slot = 0; slot < before.length; slot++) {
                if (!CashItems.marked(before[slot])) continue;
                try {
                    CashDeposit deposit = CashDeposit.select(before[slot], 0);
                    inputs.addAll(deposit.inputs()); after[slot] = stack(deposit.remainder());
                } catch (CashDeposit.Rejected invalid) {
                    // An unreadable stack stays where it is; the rest is still deposited.
                }
            }
            if (inputs.isEmpty()) { message(player, "no-cash"); return false; }
        } else if (kind == CashPlan.Kind.DEPOSIT) {
            int heldSlot = player.getInventory().getHeldItemSlot();
            try {
                CashDeposit deposit = CashDeposit.select(before[heldSlot], bills);
                inputs.addAll(deposit.inputs()); after[heldSlot] = stack(deposit.remainder());
            } catch (CashDeposit.Rejected invalid) { message(player, invalid.getMessage()); return false; }
        }
        Map<Long, List<CashToken>> groups = new LinkedHashMap<>();
        for (var token : outputs) groups.computeIfAbsent(token.denominationCents(), ignored -> new ArrayList<>()).add(token);
        for (var group : groups.values()) {
            // Top up existing bills of the same denomination first, like picking the stack
            // up would; existing identities are kept, only new bills are appended.
            int from = topUpExisting(after, group, config.maximumBills());
            while (from < group.size()) {
                int size = Math.min(config.maximumBills(), group.size() - from);
                int empty = -1;
                for (int slot = 0; slot < after.length; slot++) if (after[slot] == null || after[slot].getType().isAir()) { empty = slot; break; }
                if (empty < 0) { message(player, "inventory-full"); return false; }
                after[empty] = stack(group.subList(from, from + size)); from += size;
            }
        }
        CashPlan plan = new CashPlan(operation, player.getUniqueId(), kind, inputs, outputs,
                ItemStack.serializeItemsAsBytes(before), ItemStack.serializeItemsAsBytes(after));
        Menu previous = menus.remove(player.getUniqueId());
        if (previous != null) returnToBank.put(player.getUniqueId(), new ReturnView(previous.origin, previous.screen == Screen.AMOUNT, previous.bills));
        withdrawalInputs.remove(player.getUniqueId());
        // The Bank window may stay open: it cancels every click and the inventory barrier
        // holds the player while the transfer runs; completion then refreshes it in place.
        Inventory top = openTop(player);
        boolean bankOpen = previous != null && top != null && top.getHolder(false) == previous;
        if (!bankOpen) player.closeInventory();
        if (completion == null) transfers.begin(plan);
        else transfers.exchange(plan, false).whenComplete((paid, failure) -> {
            if (failure != null) completion.completeExceptionally(failure);
            else completion.complete(paid);
        });
        return true;
    }

    /**
     * Appends newly issued bills to existing valid stacks of the same denomination in
     * {@code slots}, keeping every existing identity. Returns how many bills were placed.
     */
    int topUpExisting(ItemStack[] slots, List<CashToken> bills, int capacity) {
        if (bills.isEmpty()) return 0;
        long denomination = bills.getFirst().denominationCents();
        int placed = 0;
        for (int slot = 0; slot < slots.length && placed < bills.size(); slot++) {
            ItemStack item = slots[slot];
            if (!CashItems.physical(item)) continue;
            var claims = CashItems.claims(item);
            if (claims.isEmpty() || !CashItems.validAmount(item, claims.get())) continue;
            List<CashToken> existing = claims.get();
            if (existing.isEmpty() || existing.size() >= capacity
                    || existing.stream().anyMatch(token -> token.denominationCents() != denomination)) continue;
            int take = Math.min(capacity - existing.size(), bills.size() - placed);
            List<CashToken> merged = new ArrayList<>(existing); merged.addAll(bills.subList(placed, placed + take));
            slots[slot] = stack(merged); placed += take;
        }
        return placed;
    }

    ItemStack stack(List<CashToken> tokens) {
        if (tokens.isEmpty()) return null;
        return CashItems.stack(tokens, Material.valueOf(config.text("cash.material")), config.text("cash.name"),
                config.yaml().getStringList("cash.lore"), format(tokens.getFirst().denominationCents()),
                format(tokens.stream().mapToLong(CashToken::valueCents).reduce(0L, Math::addExact)), config.cashGlint());
    }

    private boolean dupe(CommandSender sender, String[] args) {
        if (!sender.hasPermission(config.text("permissions.review"))) { message(sender, "no-permission"); return true; }
        if (args.length == 0 && sender instanceof Player player) { review.open(player); return true; }
        if (args.length == 1 && args[0].equalsIgnoreCase("help")) { message(sender, "dupe-usage"); return true; }
        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            if (sender.hasPermission(config.text("permissions.reload"))) reload(sender); else message(sender, "no-permission"); return true;
        }
        try {
            if (args.length == 2 && args[0].equalsIgnoreCase("retry")) {
                if (!sender.hasPermission(config.text("permissions.resolve"))) { message(sender, "no-permission"); return true; }
                Player target = Bukkit.getPlayerExact(args[1]); if (target == null) throw new IllegalArgumentException();
                plugin.getLogger().info("Cash recovery retry requested by " + sender.getName() + " for " + target.getUniqueId());
                transfers.retry(target.getUniqueId()); message(sender, "case-updated"); return true;
            }
            if (args.length == 2 && args[0].equalsIgnoreCase("confirm")) {
                String actor = sender instanceof Player player ? player.getUniqueId().toString() : "console";
                Resolution resolution = confirmations.remove(actor);
                if (!sender.hasPermission(config.text("permissions.resolve")) || resolution == null
                        || !resolution.operation().toString().equals(args[1]) || System.nanoTime() > resolution.expires()) {
                    message(sender, "resolution-rejected", Map.of("reason", "CONFIRMATION_EXPIRED")); return true;
                }
                store.resolveCash(resolution.entry().id(), resolution.entry().updatedAtMillis(), resolution.operation(),
                        resolution.recipient(), actor, resolution.action(), resolution.reason()).whenComplete((result, failure) -> main(() -> {
                    if (failure != null || result == null) message(sender, "resolution-rejected", Map.of("reason", "OUTCOME_UNKNOWN"));
                    else if (result.state() == CashResult.State.COMPLETED) message(sender, "resolution-complete");
                    else message(sender, "resolution-rejected", Map.of("reason", result.failureCode()));
                })); return true;
            }
            if (args.length >= 2) {
                long id = Long.parseLong(args[1]); if (id <= 0 || id == Long.MAX_VALUE) throw new IllegalArgumentException();
                if (args[0].equalsIgnoreCase("history") && args.length <= 3) {
                    long before = args.length == 3 ? Long.parseLong(args[2]) : 0; if (before < 0) throw new IllegalArgumentException();
                    if (sender instanceof Player player) { review.history(player, id, before, false, new ArrayDeque<>()); return true; }
                    history(sender, id, before); return true;
                }
                if (args[0].equalsIgnoreCase("release") && args.length >= 3 || args[0].equalsIgnoreCase("reissue") && args.length >= 4) {
                    if (!sender.hasPermission(config.text("permissions.resolve"))) { message(sender, "no-permission"); return true; }
                    String action = args[0].toUpperCase(Locale.ROOT);
                    OfflinePlayer target = null;
                    if (action.equals("REISSUE")) {
                        if (!com.shotzok.core.PlayerNames.valid(args[2])) throw new IllegalArgumentException();
                        target = Bukkit.getOfflinePlayerIfCached(args[2]);
                        if (target == null || !target.hasPlayedBefore() && !target.isOnline()) throw new IllegalArgumentException();
                    }
                    UUID recipient = target == null ? null : target.getUniqueId();
                    String targetName = target == null ? "existing holders" : target.getName();
                    String reason = String.join(" ", Arrays.copyOfRange(args, recipient == null ? 2 : 3, args.length));
                    if (reason.length() > 900) throw new IllegalArgumentException();
                    String actor = sender instanceof Player player ? player.getUniqueId().toString() : "console";
                    store.cashCases(id + 1, 1).whenComplete((entries, failure) -> main(() -> {
                        if (failure != null || entries.isEmpty() || entries.getFirst().id() != id) { message(sender, "unavailable"); return; }
                        if (sender instanceof Player player) { review.confirm(player, entries.getFirst(), action, recipient, reason); return; }
                        Resolution resolution = new Resolution(entries.getFirst(), UUID.randomUUID(), recipient, action, reason, System.nanoTime() + 30_000_000_000L);
                        confirmations.put(actor, resolution);
                        message(sender, "resolution-confirm", Map.of("case", "" + id, "action", action, "target", Objects.requireNonNullElse(targetName, ""),
                                "reason", reason, "code", resolution.operation().toString()));
                    })); return true;
                }
                if (args[0].equalsIgnoreCase("view")) {
                    if (sender instanceof Player player) { review.detail(player, id); return true; }
                    store.cashCases(id + 1, 1).whenComplete((entries, failure) -> main(() -> {
                        if (failure != null || entries.isEmpty() || entries.getFirst().id() != id) message(sender, "unavailable");
                        else message(sender, "case-detail", caseValues(entries.getFirst()));
                    })); return true;
                }
                String action = args[0].toUpperCase(Locale.ROOT);
                if (args.length >= 3 && Set.of("NOTE", "RESOLVE", "DISMISS").contains(action)) {
                    if (!action.equals("NOTE") && !sender.hasPermission(config.text("permissions.resolve"))) { message(sender, "no-permission"); return true; }
                    String actor = sender instanceof Player player ? player.getUniqueId().toString() : "console";
                    String reason = String.join(" ", Arrays.copyOfRange(args, 2, args.length));
                    if (reason.length() > 1024) throw new IllegalArgumentException();
                    store.reviewCash(id, actor, action, reason).whenComplete((done, failure) -> main(() ->
                            message(sender, failure == null && Boolean.TRUE.equals(done) ? "case-updated" : "unavailable")));
                    return true;
                }
            }
        } catch (IllegalArgumentException ignored) { }
        message(sender, "dupe-usage"); return true;
    }

    private void history(CommandSender sender, long id, long before) {
        store.cashCaseHistory(id, before).whenComplete((events, failure) -> main(() -> {
            if (!sender.hasPermission(config.text("permissions.review"))) return;
            if (failure != null) { message(sender, "unavailable"); return; }
            for (var event : events) message(sender, "case-event", Map.of("case", "" + id, "event", "" + event.id(), "actor", review.actor(event.actor()),
                    "action", event.action(), "detail", review.readable(event.detail()), "time", java.time.Instant.ofEpochMilli(event.atMillis()).toString()));
            if (!events.isEmpty()) message(sender, "case-history-next", Map.of("case", "" + id, "event", "" + events.getLast().id()));
        }));
    }
    private Map<String, String> caseValues(DupeCase entry) {
        return review.values(entry);
    }

    public BankPersistenceService discordStore() { return store; }
    public String discordPermission(boolean resolve) { return config.text(resolve ? "permissions.resolve" : "permissions.review"); }
    public com.shotzok.discord.DiscordCase discordCase(DupeCase entry, List<CashCaseEvent> history) {
        var source = caseValues(entry);
        var values = new HashMap<String, String>();
        values.put("summary", source.getOrDefault("detail", ""));
        values.put("category", source.getOrDefault("reason", entry.detectionAction()));
        values.put("players", source.getOrDefault("players", ""));
        values.put("assigned", source.getOrDefault("reviewer", ""));
        values.put("value", source.getOrDefault("value", ""));
        values.put("hold", source.getOrDefault("hold", ""));
        values.put("evidence", source.getOrDefault("evidence", entry.latestEvidence()));
        return new com.shotzok.discord.DiscordCase("dupe", Long.toString(entry.id()), entry.updatedAtMillis(), entry.status(), values,
                history.stream().map(event -> new com.shotzok.discord.DiscordCase.History(event.atMillis(), review.actor(event.actor()), event.action(), event.detail())).toList());
    }

    private void reload(CommandSender sender) {
        try {
            var candidate = BankConfig.read(StrictYamlConfigLoader.load(plugin.getDataFolder().toPath().resolve("bank.yml")).yaml());
            store.configureBankTax(candidate.taxBasisPoints(), candidate.taxPeriodDays()).whenComplete((done, failure) -> main(() -> {
                if (failure != null || !Boolean.TRUE.equals(done)) {
                    // Money applies the period only together with an accepted rate.
                    message(sender, "reload-failed");
                    return;
                }
                money.setBankTaxPeriodDays(candidate.taxPeriodDays());
                closeMenus(); if (review != null) review.close(); config = candidate;
                review = new DupeReviewMenu(plugin, this, store); Bukkit.getPluginManager().registerEvents(review, plugin); message(sender, "reloaded");
            }));
        } catch (IOException failure) { message(sender, "reload-failed"); }
    }
    private void closeMenus() {
        var current = List.copyOf(menus.values()); menus.clear(); withdrawalInputs.clear();
        for (Menu menu : current) { Player player = Bukkit.getPlayer(menu.owner); if (player != null && player.getOpenInventory().getTopInventory() == menu.inventory) player.closeInventory(); }
    }
    public boolean blocked(UUID player) { return fundingCheckouts.containsKey(player) || transfers != null && transfers.blocked(player); }
    public int paymentTaxBasisPoints() {
        return config == null ? 0 : new java.math.BigDecimal(config.text("tax.payment-percent")).movePointRight(2).intValueExact();
    }
    /**
     * Shown after a taxed /pay, replacing the plain "payment sent" action bar. Amounts are
     * abbreviated exactly ($1m, $2.304m); the -exact placeholders keep the full value.
     * {@code %recipient%} and {@code %player%} are the player who was paid.
     */
    public void paymentFeedback(Player player, PaymentTax payment, String recipient) {
        if (!payment.tax().isPositive()) return;
        String symbol = config.text("currency-symbol");
        Map<String, String> values = new HashMap<>();
        values.put("gross", transferAmount(payment.gross().cents(), symbol));
        values.put("received", transferAmount(payment.received().cents(), symbol));
        values.put("tax", transferAmount(payment.tax().cents(), symbol));
        values.put("gross-exact", format(payment.gross().cents()));
        values.put("received-exact", format(payment.received().cents()));
        values.put("tax-exact", format(payment.tax().cents()));
        values.put("recipient", recipient); values.put("player", recipient);
        message(player, "payment-summary", values);
    }
    BankConfig config() { return config; }
    String format(long cents) { return SellValueFormatter.exact(MoneyAmount.ofCents(cents), config.text("currency-symbol")); }
    /** Bank menu amounts: abbreviated like 12.1m or 12k unless gui.compact-numbers is false. %*-exact% keeps the full value. */
    String menuAmount(long cents) {
        if (!config.yaml().getBoolean("gui.compact-numbers", true)) return format(cents);
        return compactAmount(cents, config.text("currency-symbol"));
    }
    /** Withdrawal totals abbreviate only when that loses nothing, so the confirm button is never rounded. */
    String menuTotal(long cents) {
        if (!config.yaml().getBoolean("gui.compact-numbers", true)) return format(cents);
        return transferAmount(cents, config.text("currency-symbol"));
    }
    static String compactAmount(long cents, String symbol) {
        return symbol + SellValueFormatter.compact(MoneyAmount.ofCents(cents), "").toLowerCase(Locale.ROOT);
    }
    void taxReservedMessage(Player player) {
        store.bankSnapshot(player.getUniqueId()).whenComplete((snapshot, failure) -> main(() -> {
            if (!player.isOnline() || Bukkit.getPlayer(player.getUniqueId()) != player) return;
            if (failure != null || snapshot == null) { message(player, "unavailable"); return; }
            message(player, "tax-reserved", Map.of("balance", format(snapshot.balanceCents()),
                    "available", format(snapshot.availableCents()), "tax", format(snapshot.reservedTaxCents())));
        }));
    }
    void message(CommandSender sender, String key) { message(sender, key, Map.of()); }
    void message(CommandSender sender, String key, Map<String, String> values) {
        if (config == null) return;
        var message = config.messages().get(key); if (message == null || !message.sendsPacket()) return;
        if (sender instanceof Player player && message.delivery() == MessageDelivery.ACTION_BAR) player.sendActionBar(message.render(values));
        else sender.sendMessage(message.render(values));
    }
    private void sound(Player player, String key) { config.sounds().get(key).play(player); }
    void flag(CashToken token, String action, String evidence) {
        flagStack(List.of(token), action, evidence);
    }
    void flagStack(List<CashToken> tokens, String action, String evidence) {
        store.flagCashStack(tokens, action, evidence).whenComplete((id, failure) -> main(() -> {
            if (failure != null) plugin.getLogger().log(Level.SEVERE, "Cash duplicate evidence could not be persisted", failure);
        }));
    }
    private void main(Runnable runnable) { if (active && plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, () -> { if (active) runnable.run(); }); }

    private final class TransferPort implements CashTransfers.Port {
        private Player player(UUID id) { Player player = Bukkit.getPlayer(id); if (player == null) throw new IllegalStateException("Player offline"); return player; }
        public boolean ready(UUID id) {
            Player player = Bukkit.getPlayer(id);
            return player != null && player.isOnline() && !player.isDead()
                    && !plugin.hasEventInventory(id) && !plugin.hasShopInventoryTransfer(id)
                    && !plugin.hasSellInventoryTransfer(id) && (!plugin.hasAuctionInventoryTransfer(id) || fundingCheckouts.containsKey(id))
                    && (EconomyUiNavigation.isOrdinaryPlayerView(player) || keepsShopPurchaseView(id) || ownBankView(player));
        }
        public byte[] inventory(UUID id) { return ItemStack.serializeItemsAsBytes(player(id).getInventory().getStorageContents()); }
        public boolean hasReceipt(CashPlan plan) {
            var data = player(plan.player()).getPersistentDataContainer();
            return plan.operation().toString().equals(data.get(receipt, PersistentDataType.STRING))
                    && "CASH_TRANSFERRED".equals(data.get(phase, PersistentDataType.STRING))
                    && Arrays.equals(plan.hash(), data.get(manifest, PersistentDataType.BYTE_ARRAY));
        }
        public void applyAndSave(CashPlan plan) {
            Player player = player(plan.player());
            player.getInventory().setStorageContents(ItemStack.deserializeItemsFromBytes(plan.after()));
            var data = player.getPersistentDataContainer();
            data.set(receipt, PersistentDataType.STRING, plan.operation().toString());
            data.set(phase, PersistentDataType.STRING, "CASH_TRANSFERRED");
            data.set(manifest, PersistentDataType.BYTE_ARRAY, plan.hash()); player.saveData();
        }
        public void save(UUID id) { player(id).saveData(); }
        public CompletableFuture<Boolean> verify(CashPlan plan) {
            return verifier.verify(plan.player(), new PlayerDataDurabilityVerifier.Marker(plan.operation(), "CASH_TRANSFERRED", plan.hash(),
                    receipt.toString(), phase.toString(), manifest.toString())).thenApply(PlayerDataDurabilityVerifier.Result::verified);
        }
        public void feedback(UUID id, String key) { feedback(id, key, Map.of(), false); }
        public void completed(CashPlan plan, boolean announce) {
            if (announce) {
                String key = switch (plan.kind()) { case WITHDRAW -> "withdrawn"; case DEPOSIT -> "deposited"; default -> "success"; };
                feedback(plan.player(), key, Map.of("amount", transferAmount(plan.valueCents(), config.text("currency-symbol")),
                        "exact-amount", format(plan.valueCents())), true);
            } else {
                plugin.refreshMoneyPresentation(plan.player());
            }
        }
        private void feedback(UUID id, String key, Map<String, String> values, boolean success) {
            Player player = Bukkit.getPlayer(id); if (player == null) return;
            if (key.equals("tax-reserved")) taxReservedMessage(player); else message(player, key, values);
            sound(player, success ? "success" : "failure"); plugin.refreshMoneyPresentation(id);
            ReturnView previous = returnToBank.remove(id);
            boolean bankOpen = ownBankView(player);
            if (previous != null && !blocked(id) && (bankOpen || EconomyUiNavigation.isOrdinaryPlayerView(player)))
                open(player, previous.origin(), previous.amount(), previous.bills());
        }
        public void failure(UUID player, Throwable failure) { plugin.getLogger().log(Level.SEVERE, "Cash transfer pending for " + player + "; preserve Money and playerdata", failure); }
    }
    private static final long[] TRANSFER_SCALES = {100_000_000_000_000L, 100_000_000_000L, 100_000_000L, 100_000L};
    private static final String[] TRANSFER_SUFFIXES = {"t", "b", "m", "k"};

    /**
     * A transfer amount abbreviated at its largest unit with up to three decimals, such as
     * $2.304m or $17k. A completed transfer is never rounded: an amount that does not fit
     * three decimals is written in full with thousands separators, such as $1,234,567.89.
     */
    static String transferAmount(long cents, String symbol) {
        for (int index = 0; index < TRANSFER_SCALES.length; index++) {
            long scale = TRANSFER_SCALES[index];
            if (cents < scale) continue;
            long unit = scale / 1000L;
            if (cents % unit != 0) break;
            long whole = cents / scale, thousandths = cents % scale / unit;
            String decimals = thousandths == 0 ? "" : ("." + String.format(Locale.ROOT, "%03d", thousandths)).replaceAll("0+$", "");
            return symbol + whole + decimals + TRANSFER_SUFFIXES[index];
        }
        String exact = SellValueFormatter.exact(MoneyAmount.ofCents(cents), "");
        int dot = exact.indexOf('.');
        String integer = dot < 0 ? exact : exact.substring(0, dot);
        StringBuilder grouped = new StringBuilder();
        for (int i = 0; i < integer.length(); i++) {
            if (i > 0 && (integer.length() - i) % 3 == 0) grouped.append(',');
            grouped.append(integer.charAt(i));
        }
        return symbol + grouped + (dot < 0 ? "" : exact.substring(dot));
    }
    private static final class WithdrawalInput {
        final boolean origin; final int bills; final long expires; volatile boolean chat;
        WithdrawalInput(boolean origin, int bills, long expires) { this.origin = origin; this.bills = bills; this.expires = expires; }
    }
    private record ReturnView(boolean origin, boolean amount, int bills) { }
    private enum Screen { BANK, AMOUNT, INPUT }
    private record Resolution(DupeCase entry, UUID operation, UUID recipient, String action, String reason, long expires) { }
    private static final class Menu implements InventoryHolder {
        final UUID owner; boolean origin; Screen screen;
        int bills = 1; int generation; String title; Inventory inventory;
        Menu(UUID owner, boolean origin, Screen screen) { this.owner = owner; this.origin = origin; this.screen = screen; }
        public Inventory getInventory() { return inventory; }
    }
}
