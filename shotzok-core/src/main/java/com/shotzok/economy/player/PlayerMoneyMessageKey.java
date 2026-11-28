package com.shotzok.economy.player;

enum PlayerMoneyMessageKey {
    PLAYER_ONLY("player-only", PlayerMoneyMessageDelivery.CHAT),
    NO_PERMISSION("no-permission", PlayerMoneyMessageDelivery.CHAT),
    USAGE_BALANCE("usage-balance", PlayerMoneyMessageDelivery.CHAT),
    USAGE_PAY("usage-pay", PlayerMoneyMessageDelivery.CHAT),
    BALANCE("balance", PlayerMoneyMessageDelivery.ACTION_BAR),
    BALANCE_OTHER("balance-other", PlayerMoneyMessageDelivery.ACTION_BAR),
    UNKNOWN_PLAYER("unknown-player", PlayerMoneyMessageDelivery.CHAT),
    AMBIGUOUS_PLAYER("ambiguous-player", PlayerMoneyMessageDelivery.CHAT),
    INVALID_AMOUNT("invalid-amount", PlayerMoneyMessageDelivery.CHAT),
    AMOUNT_OUT_OF_RANGE("amount-out-of-range", PlayerMoneyMessageDelivery.CHAT),
    SELF_PAYMENT("self-payment", PlayerMoneyMessageDelivery.CHAT),
    RECIPIENT_OFFLINE("recipient-offline", PlayerMoneyMessageDelivery.CHAT),
    RECIPIENT_DISABLED("recipient-disabled", PlayerMoneyMessageDelivery.CHAT),
    COOLDOWN("cooldown", PlayerMoneyMessageDelivery.CHAT),
    PAYMENT_SENT("payment-sent", PlayerMoneyMessageDelivery.ACTION_BAR),
    PAYMENT_RECEIVED("payment-received", PlayerMoneyMessageDelivery.ACTION_BAR),
    INSUFFICIENT_FUNDS("insufficient-funds", PlayerMoneyMessageDelivery.CHAT),
    UNAVAILABLE("unavailable", PlayerMoneyMessageDelivery.CHAT),
    OUTCOME_UNKNOWN("outcome-unknown", PlayerMoneyMessageDelivery.CHAT),
    TOGGLE_ACCEPTING("toggle-accepting", PlayerMoneyMessageDelivery.ACTION_BAR),
    TOGGLE_REJECTING("toggle-rejecting", PlayerMoneyMessageDelivery.ACTION_BAR),
    TOGGLE_PENDING("toggle-pending", PlayerMoneyMessageDelivery.CHAT),
    TOGGLE_SAVE_FAILED("toggle-save-failed", PlayerMoneyMessageDelivery.CHAT);

    private final String path;
    private final PlayerMoneyMessageDelivery fallback;

    PlayerMoneyMessageKey(String path, PlayerMoneyMessageDelivery fallback) {
        this.path = path;
        this.fallback = fallback;
    }

    String path() {
        return path;
    }

    PlayerMoneyMessageDelivery fallback() {
        return fallback;
    }
}
