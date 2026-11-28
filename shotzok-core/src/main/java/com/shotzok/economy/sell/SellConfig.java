package com.shotzok.economy.sell;

import com.shotzok.core.sound.ConfiguredSound;
import java.util.Objects;

public record SellConfig(
        boolean enabled,
        String title,
        String currencySymbol,
        SellMessage playerOnlyMessage,
        SellMessage noPermissionMessage,
        SellMessage unavailableMessage,
        SellMessage invalidItemMessage,
        SellMessage emptyMessage,
        SellMessage preparingMessage,
        SellMessage successMessage,
        SellMessage retainedMessage,
        /**
         * Played the instant /sell is accepted, before the window exists.
         *
         * <p>Opening commits a durable baseline of the player's inventory to
         * SQLite first, and that database runs synchronous=FULL, so there is
         * one fsync between the command and the chest. The wait is the
         * guarantee - lose it and a crash in that gap loses items - but a
         * silent wait reads as a command that did nothing. This is the
         * acknowledgement; openSound still marks the window actually opening.
         */
        ConfiguredSound openingSound,
        ConfiguredSound openSound,
        ConfiguredSound successSound,
        ConfiguredSound failureSound,
        SellHistoryConfig history,
        SellWorthProjectionConfig worthProjection,
        SellPriceSnapshot prices
) {
    public SellConfig {
        title = requireText(title, "title");
        currencySymbol = requireText(currencySymbol, "currencySymbol");
        Objects.requireNonNull(worthProjection, "worthProjection");
        Objects.requireNonNull(playerOnlyMessage, "playerOnlyMessage");
        Objects.requireNonNull(noPermissionMessage, "noPermissionMessage");
        Objects.requireNonNull(unavailableMessage, "unavailableMessage");
        Objects.requireNonNull(invalidItemMessage, "invalidItemMessage");
        Objects.requireNonNull(emptyMessage, "emptyMessage");
        Objects.requireNonNull(preparingMessage, "preparingMessage");
        Objects.requireNonNull(successMessage, "successMessage");
        Objects.requireNonNull(retainedMessage, "retainedMessage");
        Objects.requireNonNull(openingSound, "openingSound");
        Objects.requireNonNull(openSound, "openSound");
        Objects.requireNonNull(successSound, "successSound");
        Objects.requireNonNull(failureSound, "failureSound");
        Objects.requireNonNull(history, "history");
        Objects.requireNonNull(prices, "prices");
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank() || value.length() > 512) {
            throw new IllegalArgumentException("Invalid sell configuration text: " + name);
        }
        return value;
    }
}
