package com.shotzok.economy.money;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Posted Money activity inside one time window, read from the ledger.
 *
 * <p>Amounts are cents credited in that window: Sell payouts to players
 * ({@code SELL}), Auction House sale proceeds to sellers
 * ({@code AUCTION_SETTLEMENT}), bank tax burned into {@code bank_tax_sink}
 * ({@code BANK_TAX}), {@code /pay} tax burned into {@code payment_tax_sink}
 * ({@code TAXED_PLAYER_TRANSFER}) and Money received by players through
 * {@code /pay} ({@code PLAYER_TRANSFER} and {@code TAXED_PLAYER_TRANSFER}).
 * Counts are distinct ledger operations.
 */
public record MoneyActivity(
        long sellCents,
        long sellCount,
        long auctionCents,
        long auctionCount,
        long bankTaxCents,
        long paymentTaxCents,
        long transferCents,
        long transferCount,
        List<Seller> topSellers
) {
    public static final MoneyActivity EMPTY = new MoneyActivity(0, 0, 0, 0, 0, 0, 0, 0, List.of());

    public MoneyActivity {
        topSellers = List.copyOf(topSellers);
    }

    /** One player's Sell payouts in the window. */
    public record Seller(UUID playerId, long cents) {
        public Seller {
            Objects.requireNonNull(playerId, "playerId");
        }
    }
}
