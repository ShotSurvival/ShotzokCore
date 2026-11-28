package com.shotzok.economy.money;

import java.util.Objects;
import java.util.UUID;

public record PlayerMoneyAccount(UUID playerId) implements MoneyAccountRef {
    public PlayerMoneyAccount {
        Objects.requireNonNull(playerId, "playerId");
    }

    @Override
    public String stableKey() {
        return "player:" + playerId;
    }
}
