package com.shotzok.economy.bank;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** Main-thread inventory coordinator. Database intent always precedes mutation. */
public final class CashTransfers {
    public interface Port {
        boolean ready(UUID player);
        byte[] inventory(UUID player);
        boolean hasReceipt(CashPlan plan);
        void applyAndSave(CashPlan plan);
        void save(UUID player);
        CompletableFuture<Boolean> verify(CashPlan plan);
        void feedback(UUID player, String message);
        void completed(CashPlan plan, boolean announce);
        void failure(UUID player, Throwable failure);
    }
    private final BankPersistenceService store;
    private final Port port;
    private final Consumer<Runnable> dispatch;
    private final Map<UUID, CashPlan> pending = new HashMap<>();
    private final Set<UUID> blocked = new HashSet<>();
    private final Set<UUID> inFlight = new HashSet<>();
    private final Set<UUID> held = new HashSet<>();
    private final Set<UUID> recovered = new HashSet<>();
    /** Plans whose prepare call failed without a result; storage may or may not hold them. */
    private final Map<UUID, CashPlan> unresolved = new HashMap<>();
    private final Map<UUID, CompletableFuture<Boolean>> completions = new HashMap<>();
    private boolean active = true;

    public CashTransfers(BankPersistenceService store, Port port, Consumer<Runnable> dispatch) {
        this.store = store; this.port = port; this.dispatch = dispatch;
    }
    public boolean blocked(UUID player) { return active && blocked.contains(player); }
    public void retry(UUID player) { held.remove(player); recovered.remove(player); recover(player); }
    public void close() { active = false; completions.values().forEach(future -> future.completeExceptionally(new IllegalStateException("Cash stopped"))); completions.clear(); }

    public CompletableFuture<Boolean> exchange(CashPlan plan, boolean existing) {
        var future = completions.computeIfAbsent(plan.operation(), ignored -> new CompletableFuture<>());
        if (existing) { pending.put(plan.player(), plan); blocked.add(plan.player()); recover(plan.player()); }
        else begin(plan);
        return future;
    }
    private void finish(CashPlan plan, boolean success) {
        var future = completions.remove(plan.operation()); if (future != null) future.complete(success);
    }

    public void begin(CashPlan plan) {
        if (!active || blocked(plan.player()) || !port.ready(plan.player())) { port.feedback(plan.player(), "busy"); finish(plan, false); return; }
        blocked.add(plan.player()); inFlight.add(plan.player());
        store.prepareCash(plan).whenComplete((result, failure) -> dispatch.accept(() -> {
            inFlight.remove(plan.player()); if (!active) return;
            if (failure != null || result == null) {
                // Routing conflicts, refused admission and rolled-back or unknown commits all
                // land here. Stay blocked until storage says whether this exact operation exists.
                unresolved.put(plan.player(), plan); port.failure(plan.player(), failure); return;
            }
            if (!result.prepared()) {
                blocked.remove(plan.player());
                finish(plan, false);
                port.feedback(plan.player(), rejection(result));
                return;
            }
            if (result.state() == CashResult.State.COMPLETED) { blocked.remove(plan.player()); finish(plan, true); return; }
            pending.put(plan.player(), plan); resume(plan.player());
        }));
    }

    /** Also called at join, before allowing cash interactions; resumes exact pending operations. */
    public void recover(UUID player) {
        if (!active || held.contains(player) || inFlight.contains(player)) return;
        if (pending.containsKey(player)) { resume(player); return; }
        CashPlan uncertain = unresolved.get(player);
        if (uncertain != null) { resolve(player, uncertain); return; }
        if (recovered.contains(player) && !blocked.contains(player)) return;
        blocked.add(player); inFlight.add(player);
        store.pendingCash(player).whenComplete((plan, failure) -> dispatch.accept(() -> {
            inFlight.remove(player); if (!active) return;
            if (failure != null || plan == null) { port.failure(player, failure); return; }
            if (plan.isEmpty()) { blocked.remove(player); recovered.add(player); return; }
            pending.put(player, plan.get()); resume(player);
        }));
    }

    /**
     * Settles a prepare call that failed without a result. Only an authoritative answer
     * for this exact operation releases its checkout: absent or rejected completes it
     * unsuccessfully, a prepared row resumes normally. A failed lookup keeps the player
     * blocked and is retried by the next recover.
     */
    private void resolve(UUID player, CashPlan plan) {
        blocked.add(player); inFlight.add(player);
        store.cashOperation(plan.operation()).whenComplete((operation, failure) -> dispatch.accept(() -> {
            inFlight.remove(player); if (!active) return;
            if (failure != null || operation == null) { port.failure(player, failure); return; }
            if (operation.isPresent() && !operation.get().plan().operation().equals(plan.operation())) {
                hold(player, new IllegalStateException("Cash operation lookup returned a different operation")); return;
            }
            unresolved.remove(player);
            if (operation.isPresent() && operation.get().result().state() == CashResult.State.PREPARED) {
                pending.put(player, operation.get().plan()); resume(player); return;
            }
            boolean completed = operation.isPresent() && operation.get().result().state() == CashResult.State.COMPLETED;
            finish(plan, completed);
            if (!completed) port.feedback(player, operation.isEmpty() ? "unavailable" : rejection(operation.get().result()));
            // Release only after the ordinary durable scan confirms nothing else is pending.
            recover(player);
        }));
    }
    /** Maps a stored rejection code to its Bank message key. */
    static String rejection(CashResult result) {
        return switch (result.failureCode()) {
            case "CASH_FROZEN" -> "cash-frozen";
            case "BANK_TAX_RESERVED" -> "tax-reserved";
            case "INSUFFICIENT_FUNDS" -> "insufficient-funds";
            // A deposit or checkout credit that would exceed the maximum Money balance.
            case "PLAYER_BALANCE_LIMIT", "BALANCE_LIMIT_EXCEEDED" -> "balance-limit";
            // Another transfer for this player is still pending.
            case "BUSY" -> "busy";
            // Transient: a freshly issued serial collided; nothing moved, trying again works.
            case "SERIAL_CONFLICT" -> "retry";
            default -> "invalid-cash";
        };
    }
    private void resume(UUID player) {
        if (!active || held.contains(player) || inFlight.contains(player) || !port.ready(player)) return;
        CashPlan plan = pending.get(player); if (plan == null) return;
        try {
            if (port.hasReceipt(plan)) port.save(player);
            else {
                if (!Arrays.equals(port.inventory(player), plan.before())) {
                    hold(player, new IllegalStateException("Cash inventory differs from durable before-image")); return;
                }
                port.applyAndSave(plan);
            }
            inFlight.add(player);
            port.verify(plan).whenComplete((verified, failure) -> dispatch.accept(() -> {
                inFlight.remove(player); if (!active) return;
                if (failure != null || !Boolean.TRUE.equals(verified)) {
                    hold(player, failure == null ? new IllegalStateException("Cash playerdata save is unproven") : failure); return;
                }
                inFlight.add(player);
                store.completeCash(plan.operation(), player, plan.hash()).whenComplete((result, completionFailure) -> dispatch.accept(() -> {
                    inFlight.remove(player); if (!active) return;
                    if (completionFailure != null || result == null) { port.failure(player, completionFailure); return; }
                    if (result.state() != CashResult.State.COMPLETED) {
                        hold(player, new IllegalStateException("Cash completion held: " + result.failureCode())); return;
                    }
                    pending.remove(player); blocked.remove(player); recovered.add(player);
                    // Sell awaits its internal cash exchange. Its own +sale action bar is
                    // already visible, so do not replace it with a Bank withdrawal message.
                    boolean announce = !completions.containsKey(plan.operation());
                    finish(plan, true);
                    if (plan.checkout() == null) port.completed(plan, announce);
                }));
            }));
        } catch (RuntimeException failure) { hold(player, failure); }
    }
    private void hold(UUID player, Throwable failure) {
        held.add(player); blocked.add(player); port.failure(player, failure); port.feedback(player, "recovery-hold");
    }
}
