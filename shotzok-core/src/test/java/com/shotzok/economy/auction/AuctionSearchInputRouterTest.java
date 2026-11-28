package com.shotzok.economy.auction;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.shotzok.settings.ClientSupport;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AuctionSearchInputRouterTest {
    private static final AuctionSearchInputConfig CONFIG = new AuctionSearchInputConfig(
            AuctionSearchInputMode.DIALOG,
            AuctionSearchInputMode.FORM,
            AuctionSearchInputMode.SIGN,
            AuctionSearchInputMode.ANVIL,
            Duration.ofSeconds(60),
            "Search Auction",
            "Search",
            "placeholder",
            "Cancel",
            "Search",
            300,
            "Search Auction",
            "Search",
            "placeholder",
            "Enter search",
            "");

    @Test
    void bedrockFormPrecedesJavaDialogAndFallsBackThroughSign() {
        assertEquals(
                List.of(
                        AuctionSearchInputMode.FORM,
                        AuctionSearchInputMode.SIGN,
                        AuctionSearchInputMode.ANVIL),
                AuctionSearchInputRouter.route(
                        new ClientSupport.ClientCapabilities(true, Integer.MAX_VALUE),
                        false,
                        CONFIG));
    }

    @Test
    void modernJavaUsesDialogThenAnvil() {
        assertEquals(
                List.of(AuctionSearchInputMode.DIALOG, AuctionSearchInputMode.ANVIL),
                AuctionSearchInputRouter.route(
                        new ClientSupport.ClientCapabilities(false, 771),
                        true,
                        CONFIG));
    }

    @Test
    void legacyJavaUsesSignThenAnvil() {
        assertEquals(
                List.of(AuctionSearchInputMode.SIGN, AuctionSearchInputMode.ANVIL),
                AuctionSearchInputRouter.route(
                        new ClientSupport.ClientCapabilities(false, 770),
                        false,
                        CONFIG));
    }

    @Test
    void explicitAnvilNeverOpensMultipleProviders() {
        AuctionSearchInputConfig anvil = new AuctionSearchInputConfig(
                AuctionSearchInputMode.ANVIL,
                AuctionSearchInputMode.ANVIL,
                AuctionSearchInputMode.ANVIL,
                AuctionSearchInputMode.ANVIL,
                Duration.ofSeconds(60),
                "Search Auction",
                "Search",
                "",
                "Cancel",
                "Search",
                300,
                "Search Auction",
                "Search",
                "",
                "Enter search",
                "");
        assertEquals(
                List.of(AuctionSearchInputMode.ANVIL),
                AuctionSearchInputRouter.route(
                        new ClientSupport.ClientCapabilities(false, null),
                        true,
                        anvil));
    }

    @Test
    void optionalBedrockApisCanBeAbsentWithoutClassloadingFailure() {
        boolean sent = new AuctionAdaptiveSearchInput.ReflectiveBedrockFormBackend().send(
                UUID.randomUUID(),
                CONFIG,
                "",
                ignored -> {
                },
                () -> {
                });
        assertEquals(false, sent);
    }
}
