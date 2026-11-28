package com.shotzok.economy.sell.projection;

import com.shotzok.economy.money.MoneyAmount;
import java.util.Objects;
import java.util.Optional;

/**
 * Presentation-only context boundary. Phase 2 uses SELL_WORTH and SUPPRESSED;
 * a later AH may supply LISTING_PRICE without changing server ItemStacks.
 */
public record WorthProjectionContext(
        Mode mode,
        Optional<MoneyAmount> listingPrice
) {
    public WorthProjectionContext {
        Objects.requireNonNull(mode, "mode");
        listingPrice = Objects.requireNonNull(listingPrice, "listingPrice");
        if ((mode == Mode.LISTING_PRICE) != listingPrice.isPresent()) {
            throw new IllegalArgumentException("Worth projection context is inconsistent.");
        }
    }

    public static WorthProjectionContext sellWorth() {
        return new WorthProjectionContext(Mode.SELL_WORTH, Optional.empty());
    }

    public static WorthProjectionContext suppressed() {
        return new WorthProjectionContext(Mode.SUPPRESSED, Optional.empty());
    }

    public static WorthProjectionContext listingPrice(MoneyAmount amount) {
        return new WorthProjectionContext(
                Mode.LISTING_PRICE,
                Optional.of(Objects.requireNonNull(amount, "amount")));
    }

    public enum Mode {
        SELL_WORTH,
        LISTING_PRICE,
        SUPPRESSED
    }
}
