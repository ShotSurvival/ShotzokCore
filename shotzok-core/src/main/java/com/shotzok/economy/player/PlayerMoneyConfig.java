package com.shotzok.economy.player;

import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.core.sound.ConfiguredSound;
import java.util.Map;
import java.util.Objects;

record PlayerMoneyConfig(
        boolean enabled,
        boolean allowOfflinePayments,
        long cooldownMillis,
        MoneyAmount minimumPayment,
        MoneyAmount maximumPayment,
        String balancePermission,
        String balanceOthersPermission,
        String payPermission,
        String payTogglePermission,
        Map<PlayerMoneyMessageKey, PlayerMoneyMessage> messages,
        ConfiguredSound successSound,
        ConfiguredSound failureSound,
        ConfiguredSound toggleSound
) {
    PlayerMoneyConfig {
        Objects.requireNonNull(minimumPayment, "minimumPayment");
        Objects.requireNonNull(maximumPayment, "maximumPayment");
        messages = Map.copyOf(messages);
        if (cooldownMillis < 0L || cooldownMillis > 3_600_000L) {
            throw new IllegalArgumentException("Payment cooldown must be between 0 and 3600000 ms.");
        }
        if (!minimumPayment.isPositive() || minimumPayment.compareTo(maximumPayment) > 0) {
            throw new IllegalArgumentException("Payment limits are invalid.");
        }
        balancePermission = permission(balancePermission);
        balanceOthersPermission = permission(balanceOthersPermission);
        payPermission = permission(payPermission);
        payTogglePermission = permission(payTogglePermission);
        Objects.requireNonNull(successSound, "successSound");
        Objects.requireNonNull(failureSound, "failureSound");
        Objects.requireNonNull(toggleSound, "toggleSound");
        for (PlayerMoneyMessageKey key : PlayerMoneyMessageKey.values()) {
            if (!messages.containsKey(key)) {
                throw new IllegalArgumentException("Missing Money command message " + key.path() + ".");
            }
        }
    }

    PlayerMoneyMessage message(PlayerMoneyMessageKey key) {
        return messages.get(key);
    }

    private static String permission(String value) {
        String result = text(value, "permission");
        if (!result.matches("[a-z0-9._-]{3,96}")) {
            throw new IllegalArgumentException("Money command permission is malformed.");
        }
        return result;
    }

    private static String text(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " cannot be blank.");
        }
        return value;
    }
}
