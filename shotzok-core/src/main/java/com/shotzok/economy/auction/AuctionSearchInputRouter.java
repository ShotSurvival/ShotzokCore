package com.shotzok.economy.auction;

import com.shotzok.settings.ClientSupport;
import java.util.List;

final class AuctionSearchInputRouter {
    private AuctionSearchInputRouter() {
    }

    static List<AuctionSearchInputMode> route(
            ClientSupport.ClientCapabilities capabilities,
            boolean shouldUseDialog,
            AuctionSearchInputConfig config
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
        java.util.ArrayList<AuctionSearchInputMode> result = new java.util.ArrayList<>();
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
