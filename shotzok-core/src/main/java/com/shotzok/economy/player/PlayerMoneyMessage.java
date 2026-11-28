package com.shotzok.economy.player;

import java.util.Objects;

public record PlayerMoneyMessage(String text, PlayerMoneyMessageDelivery delivery) {
    public PlayerMoneyMessage {
        text = Objects.requireNonNull(text, "text");
        delivery = Objects.requireNonNull(delivery, "delivery");
    }
}
