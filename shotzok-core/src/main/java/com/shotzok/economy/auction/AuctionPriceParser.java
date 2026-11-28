package com.shotzok.economy.auction;

import com.shotzok.economy.money.CompactMoneyParser;
import com.shotzok.economy.money.MoneyAmount;

/**
 * Auction-facing view of the shared compact Money parser.
 *
 * <p>Kept as a named seam so Auction call sites stay readable; the parsing rules live in
 * {@link CompactMoneyParser} so Auction and Bounty can never drift apart.</p>
 */
final class AuctionPriceParser {
    private AuctionPriceParser() {
    }

    static MoneyAmount parse(String input) {
        return CompactMoneyParser.parse(input);
    }
}
