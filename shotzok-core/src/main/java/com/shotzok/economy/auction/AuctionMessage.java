package com.shotzok.economy.auction;

import java.util.Objects;

public record AuctionMessage(String text, AuctionMessageDelivery delivery) {
    public AuctionMessage {
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(delivery, "delivery");
    }
}
