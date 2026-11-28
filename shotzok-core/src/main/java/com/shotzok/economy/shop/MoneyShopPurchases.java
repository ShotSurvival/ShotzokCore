package com.shotzok.economy.shop;

import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.MoneyTransactionResult;
import com.shotzok.economy.money.MoneyTransactionStatus;
import com.shotzok.economy.shop.MoneyShopJournal.Purchase;
import com.shotzok.economy.shop.MoneyShopJournal.Stage;
import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** Main-thread coordinator; async ledger callbacks return through the supplied dispatcher. */
final class MoneyShopPurchases {
    interface Journal {
        Map<UUID, Purchase> load() throws IOException;
        void save(Purchase purchase) throws IOException;
    }

    interface Port {
        boolean online(UUID player);
        boolean fits(Purchase purchase);
        String inventoryHash(UUID player);
        boolean hasReceipt(Purchase purchase);
        /** Insert exact vanilla items, set the player receipt, and synchronously save playerdata. */
        void deliverAndSave(Purchase purchase);
        void savePlayer(UUID player);
        CompletableFuture<Boolean> verifyDelivery(Purchase purchase);
        CompletableFuture<MoneyTransactionResult> debit(Purchase purchase);
        void feedback(UUID player, String key, Purchase purchase);
        void failure(UUID player, Exception failure);
    }

    private final Journal journal;
    private final Port port;
    private final Consumer<Runnable> dispatch;
    private final Map<UUID, Purchase> pending;
    private final Set<UUID> inFlight = new HashSet<>();
    private final Set<UUID> held = new HashSet<>();
    private final Set<UUID> notified = new HashSet<>();
    private final Set<UUID> fullNotified = new HashSet<>();
    private boolean accepting = true;

    MoneyShopPurchases(Journal journal, Port port, Consumer<Runnable> dispatch) throws IOException {
        this.journal = journal;
        this.port = port;
        this.dispatch = dispatch;
        this.pending = new HashMap<>(journal.load());
    }

    void close() { accepting = false; }

    boolean inventoryBlocked(UUID player) {
        Purchase purchase = pending.get(player);
        return accepting && purchase != null && purchase.stage() == Stage.INTENT;
    }

    void buy(UUID player, String material, int quantity, MoneyAmount unitPrice) {
        ShopQuantity.requirePurchase(material, quantity);
        if (!accepting || !port.online(player)) return;
        if (pending.containsKey(player) || held.contains(player)) {
            port.feedback(player, "busy", pending.get(player));
            return;
        }
        Purchase purchase = new Purchase(player, UUID.randomUUID(), material, quantity,
                MoneyAmount.ofCents(Math.multiplyExact(unitPrice.cents(), quantity)), Stage.PENDING, "");
        try {
            if (!port.fits(purchase)) {
                port.feedback(player, "inventory-full", purchase);
                return;
            }
            save(purchase); // No Money call can happen before its immutable retry payload is durable.
            resume(player);
        } catch (IOException | RuntimeException exception) {
            hold(player, exception);
        }
    }

    void resume(UUID player) {
        if (!accepting || held.contains(player) || inFlight.contains(player) || !port.online(player)) return;
        Purchase purchase = pending.get(player);
        if (purchase == null) return;
        try {
            if (purchase.stage() != Stage.PENDING) {
                deliver(purchase);
                return;
            }
            inFlight.add(player);
            port.debit(purchase).whenComplete((result, failure) -> dispatch.accept(() -> {
                inFlight.remove(player);
                if (!accepting) return; // Persisted PENDING will reconcile with the same operation on restart.
                if (failure != null || result == null) {
                    // Stays PENDING and retries the same operation; explain the wait once.
                    notifyWaiting(purchase);
                    return;
                }
                try {
                    if (!purchase.operation().equals(result.transactionId())) {
                        throw new IOException("Mismatched shop debit acknowledgement.");
                    }
                    if (result.applied()) {
                        Purchase paid = purchase.at(Stage.PAID, "");
                        save(paid);
                        if (port.online(player)) deliver(paid);
                    } else if (definitivelyRejected(result.status())) {
                        finish(purchase);
                        port.feedback(player, result.status() == MoneyTransactionStatus.INSUFFICIENT_FUNDS
                                ? "insufficient-funds" : "unavailable", purchase);
                    } else if (result.status() == MoneyTransactionStatus.CONFLICTING_IDEMPOTENCY_KEY) {
                        throw new IOException("Conflicting shop purchase operation; manual review required.");
                    } else {
                        notifyWaiting(purchase);
                    }
                    // Unavailable/unknown outcomes remain PENDING; NEVER replace their UUID or refund on a guess.
                } catch (IOException | RuntimeException exception) {
                    hold(player, exception);
                }
            }));
        } catch (IOException | RuntimeException exception) {
            inFlight.remove(player);
            hold(player, exception);
        }
    }

    private void deliver(Purchase purchase) throws IOException {
        if (purchase.stage() == Stage.INTENT) {
            if (port.hasReceipt(purchase)) {
                port.savePlayer(purchase.player());
                verifyDelivery(purchase);
                return;
            }
            if (!purchase.beforeHash().equals(port.inventoryHash(purchase.player()))) {
                throw new IOException("Shop delivery inventory proof is ambiguous; manual review required.");
            }
        }
        if (!port.fits(purchase)) {
            // Already paid: retain delivery entitlement until space becomes available.
            // The recovery timer retries every five seconds, so say it once per
            // order (re-armed on rejoin) rather than once per retry.
            if (fullNotified.add(purchase.operation())) {
                port.feedback(purchase.player(), "inventory-full", purchase);
            }
            return;
        }
        Purchase intent = purchase.at(Stage.INTENT, port.inventoryHash(purchase.player()));
        save(intent);
        port.deliverAndSave(intent);
        verifyDelivery(intent);
    }

    private void verifyDelivery(Purchase purchase) {
        UUID player = purchase.player();
        inFlight.add(player);
        port.verifyDelivery(purchase).whenComplete((verified, failure) -> dispatch.accept(() -> {
            inFlight.remove(player);
            if (!accepting) return;
            try {
                if (failure != null || !Boolean.TRUE.equals(verified)) {
                    throw new IOException("Shop playerdata delivery marker was not proven durable.", failure);
                }
                finish(purchase);
                port.feedback(player, "success", purchase);
            } catch (IOException | RuntimeException exception) {
                hold(player, exception);
            }
        }));
    }

    private void save(Purchase purchase) throws IOException {
        journal.save(purchase);
        pending.put(purchase.player(), purchase);
    }

    private void finish(Purchase purchase) throws IOException {
        journal.save(purchase.at(Stage.DONE, purchase.beforeHash()));
        pending.remove(purchase.player());
        notified.remove(purchase.operation());
        fullNotified.remove(purchase.operation());
    }

    /**
     * Re-arms the one-time "inventory-full" notice for a player who left, so a
     * paid order that still does not fit is explained again after they rejoin.
     */
    void playerLeft(UUID player) {
        Purchase purchase = pending.get(player);
        if (purchase != null) fullNotified.remove(purchase.operation());
    }

    /** One "unavailable" notice per unsettled operation, not one per 5-second retry. */
    private void notifyWaiting(Purchase purchase) {
        if (notified.add(purchase.operation())) port.feedback(purchase.player(), "unavailable", purchase);
    }

    private void hold(UUID player, Exception exception) {
        held.add(player);
        port.failure(player, exception);
        port.feedback(player, "recovery-hold", pending.get(player));
    }

    private static boolean definitivelyRejected(MoneyTransactionStatus status) {
        return switch (status) {
            case INSUFFICIENT_FUNDS, INVALID_AMOUNT, INVALID_REQUEST, ACCOUNT_BLOCKED,
                    BALANCE_LIMIT_EXCEEDED, STALE_BALANCE -> true;
            default -> false;
        };
    }
}
