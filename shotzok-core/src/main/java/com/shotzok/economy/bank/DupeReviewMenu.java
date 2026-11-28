package com.shotzok.economy.bank;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.PlayerNames;
import com.shotzok.core.text.ConfigText;
import io.papermc.paper.event.player.AsyncChatEvent;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.*;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.*;
import org.bukkit.persistence.PersistentDataType;

/** Reports-style staff queue, case details, bounded history and explicit financial confirmation. */
final class DupeReviewMenu implements Listener {
    private final ShotzokCorePlugin plugin;
    private final ShotzokBankModule bank;
    private final BankPersistenceService store;
    private final Map<UUID, View> views = new HashMap<>();
    private final Map<UUID, Input> inputs = new ConcurrentHashMap<>();
    private final Map<UUID, Queue> queues = new HashMap<>();
    private boolean active = true;
    private final DupePresentation presentation;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("dd MMM HH:mm 'UTC'", Locale.ENGLISH).withZone(ZoneOffset.UTC);
    DupeReviewMenu(ShotzokCorePlugin plugin, ShotzokBankModule bank, BankPersistenceService store) {
        this.plugin = plugin; this.bank = bank; this.store = store;
        presentation = new DupePresentation(key -> text("labels." + key));
    }
    private String text(String path) { return bank.config().text("review." + path); }
    private boolean allowed(Player player, boolean resolve) {
        return active && player.isOnline() && player.hasPermission(bank.config().text("permissions." + (resolve ? "resolve" : "review")))
                && player.hasPermission(bank.config().text("permissions.review"));
    }
    private void main(Runnable task) { if (active && plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, () -> { if (active) task.run(); }); }
    void close() {
        active = false; inputs.clear(); queues.clear();
        for (UUID id : List.copyOf(views.keySet())) { Player player = Bukkit.getPlayer(id); if (player != null) player.closeInventory(); }
        views.clear(); HandlerList.unregisterAll(this);
    }
    Map<String, String> values(DupeCase entry) {
        Map<String, String> values = new HashMap<>();
        values.put("case", "" + entry.id()); values.put("value", bank.format(entry.valueCents()));
        values.put("status", text("statuses." + entry.status())); values.put("reviewer", presentation.actor(entry.reviewer()));
        values.put("players", presentation.players(entry.detectionEvidence())); values.put("time", TIME.format(Instant.ofEpochMilli(entry.updatedAtMillis())));
        values.put("hold", text("labels." + (entry.frozen() ? "frozen" : "released")));
        values.put("reason", text("reasons." + (entry.detectionAction().equals("REUSE") ? "REUSE" : "DUPLICATE")));
        values.put("detail", presentation.readable(entry.latestEvidence())); values.put("evidence", presentation.readable(entry.detectionEvidence()));
        return values;
    }
    String readable(String value) { return presentation.readable(value); }
    String actor(String value) { return presentation.actor(value); }
    void open(Player player) {
        inputs.remove(player.getUniqueId()); Queue queue = new Queue(); queues.put(player.getUniqueId(), queue); list(player, queue);
    }
    void detail(Player player, long id) {
        if (!allowed(player, false)) return;
        inputs.remove(player.getUniqueId());
        View view = view(player, "detail", 27); view.caseId = id;
        put(view, "back", Map.of());
        store.cashCases(id + 1, 1).whenComplete((entries, failure) -> main(() -> {
            if (!current(player, view)) return;
            if (failure != null || entries.isEmpty() || entries.getFirst().id() != id) { bank.message(player, "unavailable"); return; }
            view.entry = entries.getFirst(); var values = values(view.entry);
            for (String key : List.of("summary", "assign", "evidence", "notes", "history", "release", "reissue", "resolve")) put(view, key, values);
        }));
    }
    private void list(Player player, Queue queue) {
        if (!allowed(player, false)) return;
        View view = view(player, "list", 54); view.queue = queue;
        put(view, "close", Map.of()); put(view, "filter", Map.of("filter", text("filters." + queue.filter)));
        if (!queue.previous.isEmpty()) put(view, "previous", Map.of());
        store.cashCases(queue.before, 46, queue.filter).whenComplete((entries, failure) -> main(() -> {
            if (!current(player, view)) return;
            if (failure != null) { bank.message(player, "unavailable"); return; }
            if (entries.isEmpty()) put(view, "empty", Map.of());
            for (int index = 0; index < Math.min(45, entries.size()); index++) {
                DupeCase entry = entries.get(index); view.cases.put(index, entry.id()); view.inventory.setItem(index, icon("entry", values(entry)));
            }
            if (entries.size() > 45) { view.next = entries.get(44).id(); put(view, "next", Map.of()); }
        }));
    }
    void history(Player player, long id, long before, boolean notes, Deque<Long> previous) {
        if (!allowed(player, false)) return;
        View view = view(player, notes ? "notes" : "history", 54); view.caseId = id; view.before = before; view.previous = new ArrayDeque<>(previous);
        put(view, "history-back", Map.of()); if (notes) put(view, "add-note", Map.of());
        if (!previous.isEmpty()) put(view, "previous", Map.of());
        loadHistory(player, view, before, notes, new ArrayList<>());
    }
    private void loadHistory(Player player, View view, long cursor, boolean notes, List<CashCaseEvent> collected) {
        store.cashCaseHistory(view.caseId, cursor).whenComplete((events, failure) -> main(() -> {
            if (!current(player, view)) return;
            if (failure != null) { bank.message(player, "unavailable"); return; }
            for (var event : events) if (!notes || event.action().equals("NOTE")) collected.add(event);
            if (notes && collected.size() < 10 && events.size() == 10) {
                loadHistory(player, view, events.getLast().id(), true, collected); return;
            }
            for (int i = 0; i < Math.min(10, collected.size()); i++) {
                var event = collected.get(i); Map<String, String> values = new HashMap<>();
                values.put("actor", presentation.actor(event.actor())); values.put("time", TIME.format(Instant.ofEpochMilli(event.atMillis())));
                values.put("action", text("actions." + (Set.of("ASSIGN", "NOTE", "RESOLVE", "DISMISS", "RELEASE", "REISSUE", "DUPLICATE", "REUSE").contains(event.action()) ? event.action() : "UNKNOWN")));
                values.put("detail", presentation.readable(event.detail())); view.inventory.setItem(i, icon("event", values));
            }
            if (collected.isEmpty()) put(view, "empty", Map.of());
            if (collected.size() >= 10 || events.size() == 10) {
                view.next = collected.size() >= 10 ? collected.get(9).id() : events.getLast().id(); put(view, "next", Map.of());
            }
        }));
    }
    private void evidence(Player player, DupeCase entry) {
        View view = view(player, "evidence", 27); view.caseId = entry.id(); view.entry = entry;
        put(view, "summary", values(entry)); put(view, "evidence-text", values(entry)); put(view, "back", Map.of());
    }
    private void request(Player player, DupeCase entry, String action) {
        if (!allowed(player, !action.equals("NOTE"))) return;
        if (action.equals("REISSUE")) input(player, entry.id(), "recipient", recipient -> {
            if (!PlayerNames.valid(recipient)) { bank.message(player, "review-invalid-player"); detail(player, entry.id()); return; }
            OfflinePlayer target = Bukkit.getOfflinePlayerIfCached(recipient);
            if (target == null || !target.hasPlayedBefore() && !target.isOnline()) { bank.message(player, "review-invalid-player"); detail(player, entry.id()); return; }
            input(player, entry.id(), "reason", reason -> confirm(player, entry, action, target.getUniqueId(), reason));
        });
        else input(player, entry.id(), action.equals("NOTE") ? "note" : "reason", reason -> {
            if (action.equals("NOTE")) update(player, entry.id(), "NOTE", reason);
            else confirm(player, entry, action, null, reason);
        });
    }
    void confirm(Player player, DupeCase entry, String action, UUID recipient, String reason) {
        if (!allowed(player, true)) return;
        View view = view(player, "confirm", 27); view.caseId = entry.id(); view.entry = entry;
        view.action = action; view.recipient = recipient; view.reason = reason; view.operation = UUID.randomUUID(); view.expires = System.nanoTime() + 30_000_000_000L;
        Map<String, String> values = values(entry); values.put("action", text("actions." + action));
        values.put("target", recipient == null ? text("labels.existing-holders") : presentation.actor(recipient.toString()));
        values.put("reason", presentation.readable(reason)); values.put("effect", text("effects." + action));
        put(view, "confirm-summary", values); put(view, "confirm", values); put(view, "cancel", values);
    }
    private void apply(Player player, View view) {
        if (view.busy || !allowed(player, true) || System.nanoTime() > view.expires) { bank.message(player, "review-expired"); return; }
        view.busy = true;
        store.resolveCash(view.caseId, view.entry.updatedAtMillis(), view.operation, view.recipient,
                player.getUniqueId().toString(), view.action, view.reason).whenComplete((result, failure) -> main(() -> {
            if (!current(player, view)) return;
            if (failure == null && result != null && result.state() == CashResult.State.COMPLETED) bank.message(player, "resolution-complete");
            else bank.message(player, "review-failed", Map.of("reason", failureText(result == null ? "OUTCOME_UNKNOWN" : result.failureCode())));
            detail(player, view.caseId);
        }));
    }
    private String failureText(String code) {
        String value = bank.config().yaml().getString("review.failures." + code);
        return value == null ? text("failures.DEFAULT") : value;
    }
    private void update(Player player, long id, String action, String detail) {
        if (!allowed(player, action.equals("RESOLVE"))) return;
        store.reviewCash(id, player.getUniqueId().toString(), action, detail).whenComplete((done, failure) -> main(() -> {
            if (!allowed(player, false)) return;
            bank.message(player, failure == null && Boolean.TRUE.equals(done) ? "case-updated" : "unavailable");
            View current = views.get(player.getUniqueId());
            if (current == null || current.caseId == id) detail(player, id);
        }));
    }
    private void input(Player player, long id, String kind, Consumer<String> callback) {
        View view = view(player, "input", 27); view.caseId = id;
        Input pending = new Input(UUID.randomUUID(), id, kind, callback, System.nanoTime() + 120_000_000_000L);
        inputs.put(player.getUniqueId(), pending);
        Bukkit.getScheduler().runTaskLater(plugin, () -> inputs.remove(player.getUniqueId(), pending), 2400);
        put(view, "input-chat", Map.of("prompt", text("input." + kind))); put(view, "back", Map.of());
        if (plugin.bankDialogs(player)) {
            var submit = ActionButton.builder(ConfigText.parse(text("input.submit"))).action(DialogAction.customClick((response, audience) -> {
                if (audience instanceof Player clicked && clicked.getUniqueId().equals(player.getUniqueId()))
                    main(() -> accept(clicked, pending, response.getText("value")));
            }, ClickCallback.Options.builder().uses(1).lifetime(Duration.ofMinutes(2)).build())).build();
            var cancel = ActionButton.builder(ConfigText.parse(text("input.cancel"))).action(DialogAction.customClick((response, audience) -> {
                if (audience instanceof Player clicked && clicked.getUniqueId().equals(player.getUniqueId())) main(() -> {
                    if (inputs.remove(clicked.getUniqueId(), pending)) { clicked.closeDialog(); detail(clicked, id); }
                });
            }, ClickCallback.Options.builder().uses(1).lifetime(Duration.ofMinutes(2)).build())).build();
            player.showDialog(Dialog.create(factory -> factory.empty().base(DialogBase.builder(ConfigText.parse(text("input." + kind)))
                    .canCloseWithEscape(true).pause(false).afterAction(DialogBase.DialogAfterAction.CLOSE)
                    .inputs(List.of(DialogInput.text("value", ConfigText.parse(text("input." + kind))).maxLength(kind.equals("recipient") ? PlayerNames.MAX_LENGTH : 900).build())).build())
                    .type(DialogType.multiAction(List.of(submit), cancel, 1))));
        }
    }
    private void accept(Player player, Input expected, String value) {
        if (!inputs.remove(player.getUniqueId(), expected) || !allowed(player, false)) return;
        player.closeDialog();
        String cleaned = value == null ? "" : value.strip();
        if (System.nanoTime() > expected.expires || cleaned.equalsIgnoreCase(text("input.cancel-word"))) { detail(player, expected.id); return; }
        if (cleaned.isEmpty() || cleaned.length() > 900 || cleaned.indexOf('\n') >= 0) { bank.message(player, "review-invalid-input"); detail(player, expected.id); return; }
        expected.callback.accept(cleaned);
    }
    @EventHandler(priority = EventPriority.LOWEST)
    public void chat(AsyncChatEvent event) {
        Input pending = inputs.get(event.getPlayer().getUniqueId()); if (pending == null || !pending.chat) return;
        event.setCancelled(true);
        String value = PlainTextComponentSerializer.plainText().serialize(event.message());
        main(() -> accept(event.getPlayer(), pending, value));
    }
    @EventHandler public void quit(PlayerQuitEvent event) { UUID id = event.getPlayer().getUniqueId(); inputs.remove(id); views.remove(id); queues.remove(id); }
    @EventHandler public void closeInventory(InventoryCloseEvent event) {
        if (event.getInventory().getHolder(false) instanceof View view) views.remove(event.getPlayer().getUniqueId(), view);
    }
    @EventHandler public void drag(InventoryDragEvent event) { if (event.getView().getTopInventory().getHolder(false) instanceof View) event.setCancelled(true); }
    @EventHandler public void click(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder(false) instanceof View view)) return;
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player) || !current(player, view) || view.busy || !event.isLeftClick() && !event.isRightClick()) return;
        int slot = event.getRawSlot();
        if (slot < 0 || slot >= view.inventory.getSize()) return;
        if (view.kind.equals("list")) {
            if (view.cases.containsKey(slot)) { detail(player, view.cases.get(slot)); return; }
            if (at(slot, "close")) { player.closeInventory(); return; }
            if (at(slot, "filter")) { var filters = List.of("OPEN", "INVESTIGATING", "CLOSED", "ALL"); view.queue.filter = filters.get((filters.indexOf(view.queue.filter) + 1) % filters.size()); view.queue.before = 0; view.queue.previous.clear(); list(player, view.queue); }
            else if (at(slot, "next") && view.next > 0) { view.queue.previous.push(view.queue.before); view.queue.before = view.next; list(player, view.queue); }
            else if (at(slot, "previous") && !view.queue.previous.isEmpty()) { view.queue.before = view.queue.previous.pop(); list(player, view.queue); }
            return;
        }
        if (view.kind.equals("confirm")) {
            if (at(slot, "confirm")) apply(player, view); else if (at(slot, "cancel")) detail(player, view.caseId); return;
        }
        if (view.kind.equals("history") || view.kind.equals("notes")) {
            if (at(slot, "history-back")) detail(player, view.caseId);
            else if (at(slot, "add-note") && view.kind.equals("notes")) input(player, view.caseId, "note", note -> update(player, view.caseId, "NOTE", note));
            else if (at(slot, "next") && view.next > 0) { view.previous.push(view.before); history(player, view.caseId, view.next, view.kind.equals("notes"), view.previous); }
            else if (at(slot, "previous") && !view.previous.isEmpty()) { long before = view.previous.pop(); history(player, view.caseId, before, view.kind.equals("notes"), view.previous); }
            return;
        }
        if (at(slot, "back")) {
            inputs.remove(player.getUniqueId());
            if (view.kind.equals("detail")) list(player, queues.computeIfAbsent(player.getUniqueId(), ignored -> new Queue()));
            else detail(player, view.caseId); return;
        }
        if (view.kind.equals("input")) {
            if (at(slot, "input-chat")) { Input pending = inputs.get(player.getUniqueId()); if (pending != null) { pending.chat = true; player.closeInventory(); bank.message(player, "review-input", Map.of("prompt", text("input." + pending.kind))); } }
            return;
        }
        if (view.entry == null || !view.kind.equals("detail")) return;
        if (at(slot, "assign")) update(player, view.caseId, "ASSIGN", text("labels.assigned-note"));
        else if (at(slot, "evidence")) evidence(player, view.entry);
        else if (at(slot, "history") || at(slot, "notes")) history(player, view.caseId, 0, at(slot, "notes"), new ArrayDeque<>());
        else for (String action : List.of("release", "reissue", "resolve")) if (at(slot, action)) {
            if (!allowed(player, true)) bank.message(player, "no-permission"); else request(player, view.entry, action.toUpperCase(Locale.ROOT));
        }
    }
    private boolean current(Player player, View view) { return allowed(player, false) && views.get(player.getUniqueId()) == view && player.getOpenInventory().getTopInventory() == view.inventory; }
    private View view(Player player, String kind, int size) {
        View view = new View(kind); view.inventory = Bukkit.createInventory(view, size, ConfigText.parse(text("titles." + kind)));
        views.put(player.getUniqueId(), view); player.openInventory(view.inventory); return view;
    }
    private int slot(String key) { return bank.config().yaml().getInt("review.buttons." + key + ".slot"); }
    private boolean at(int slot, String key) { return slot == slot(key); }
    private void put(View view, String key, Map<String, String> values) { view.inventory.setItem(slot(key), icon(key, values)); }
    private ItemStack icon(String key, Map<String, String> values) {
        String path = "review.buttons." + key;
        var yaml = bank.config().yaml(); ItemStack item = new ItemStack(Material.valueOf(yaml.getString(path + ".material")));
        var meta = item.getItemMeta(); meta.displayName(ConfigText.item(yaml.getString(path + ".name"), values));
        List<net.kyori.adventure.text.Component> lore = new ArrayList<>();
        for (String line : yaml.getStringList(path + ".lore")) {
            if (line.isEmpty()) continue;
            String longKey = line.contains("%detail%") ? "detail" : line.contains("%evidence%") ? "evidence" : null;
            if (longKey == null) lore.add(ConfigText.item(line, values));
            else for (String part : DupePresentation.wrap(values.getOrDefault(longKey, ""), 52)) {
                var segment = new HashMap<>(values); segment.put(longKey, part); lore.add(ConfigText.item(line, segment));
            }
        }
        meta.lore(lore); meta.getPersistentDataContainer().set(NamespacedKey.fromString("shotzokcore:sell_ui_control"), PersistentDataType.BYTE, (byte) 1); item.setItemMeta(meta); return item;
    }
    private static final class Queue { String filter = "OPEN"; long before; final Deque<Long> previous = new ArrayDeque<>(); }
    private static final class View implements InventoryHolder {
        final String kind; Inventory inventory; Queue queue; DupeCase entry; long caseId, before, next, expires;
        Map<Integer, Long> cases = new HashMap<>(); Deque<Long> previous = new ArrayDeque<>();
        UUID operation, recipient; String action, reason; boolean busy;
        View(String kind) { this.kind = kind; }
        public Inventory getInventory() { return inventory; }
    }
    private static final class Input {
        final UUID nonce; final long id, expires; final String kind; final Consumer<String> callback; volatile boolean chat;
        Input(UUID nonce, long id, String kind, Consumer<String> callback, long expires) { this.nonce = nonce; this.id = id; this.kind = kind; this.callback = callback; this.expires = expires; }
    }
}
