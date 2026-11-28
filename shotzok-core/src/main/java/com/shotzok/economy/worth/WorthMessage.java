package com.shotzok.economy.worth;

import com.shotzok.economy.auction.AuctionMessageDelivery;
import java.util.Objects;

record WorthMessage(String text, AuctionMessageDelivery delivery) {
    WorthMessage {
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(delivery, "delivery");
    }
}
