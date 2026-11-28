package com.shotzok.economy.sell;

import java.util.Objects;

public record SellMessage(String text, SellMessageDelivery delivery) {
    public SellMessage {
        if (text == null || text.length() > 512) {
            throw new IllegalArgumentException("Invalid sell message text.");
        }
        Objects.requireNonNull(delivery, "delivery");
    }
}
