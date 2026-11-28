package com.shotzok.economy.auction;

import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.sell.SellPriceSnapshot;
import java.util.Optional;
import java.util.function.Supplier;
import org.bukkit.inventory.ItemStack;

/** Resolves display-only worth from the immutable in-memory Sell snapshot. */
final class AuctionListingWorthResolver {
    private final Supplier<Optional<SellPriceSnapshot>> snapshots;

    AuctionListingWorthResolver(Supplier<Optional<SellPriceSnapshot>> snapshots) {
        this.snapshots = java.util.Objects.requireNonNull(snapshots, "snapshots");
    }

    Optional<SellPriceSnapshot> snapshot() {
        try {
            Optional<SellPriceSnapshot> snapshot = snapshots.get();
            return snapshot == null ? Optional.empty() : snapshot;
        } catch (IllegalStateException exception) {
            return Optional.empty();
        }
    }

    Optional<MoneyAmount> resolve(
            Optional<SellPriceSnapshot> snapshot,
            ItemStack stack
    ) {
        if (snapshot.isEmpty() || stack == null || stack.getType().isAir()
                || stack.getAmount() <= 0) {
            return Optional.empty();
        }
        try {
            MoneyAmount worth = snapshot.orElseThrow()
                    .stackValue(stack.getType(), stack.getAmount());
            return worth.isPositive() ? Optional.of(worth) : Optional.empty();
        } catch (IllegalArgumentException | ArithmeticException exception) {
            return Optional.empty();
        }
    }
}
