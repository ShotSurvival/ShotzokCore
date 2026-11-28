package com.shotzok.bounty;

import com.shotzok.economy.auction.AuctionSearchInputMode;
import com.shotzok.settings.ClientSupport;
import java.util.ArrayList;
import java.util.List;

/**
 * Chooses the Add Bounty input providers to try, in order.
 *
 * <p>Bedrock never receives a Java dialog, a legacy Java client never receives a dialog or a
 * Bedrock form, and Anvil is always appended last so there is always a working provider.</p>
 */
public final class BountyInputRouter {
    private BountyInputRouter() {
    }

    public static List<AuctionSearchInputMode> route(
            ClientSupport.ClientCapabilities capabilities,
            boolean shouldUseDialog,
            BountyAddInputConfig config
    ) {
        if (capabilities.bedrock()) {
            return chain(config.bedrock(), AuctionSearchInputMode.SIGN, config.fallback());
        }
        if (shouldUseDialog) {
            return chain(config.modernJava(), config.fallback());
        }
        return chain(config.legacyJava(), config.fallback());
    }

    private static List<AuctionSearchInputMode> chain(AuctionSearchInputMode... values) {
        List<AuctionSearchInputMode> result = new ArrayList<>();
        for (AuctionSearchInputMode value : values) {
            if (!result.contains(value)) {
                result.add(value);
            }
        }
        if (!result.contains(AuctionSearchInputMode.ANVIL)) {
            result.add(AuctionSearchInputMode.ANVIL);
        }
        return List.copyOf(result);
    }
}
