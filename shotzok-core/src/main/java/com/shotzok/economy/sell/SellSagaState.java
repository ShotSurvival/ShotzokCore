package com.shotzok.economy.sell;

public enum SellSagaState {
    PREPARED,
    ESCROWED,
    RETURN_PENDING,
    COMPLETED,
    CANCELLED,
    RETURNED,
    MANUAL_HOLD;

    public boolean terminal() {
        return this == COMPLETED || this == CANCELLED || this == RETURNED || this == MANUAL_HOLD;
    }

    public boolean canTransitionTo(SellSagaState target) {
        return switch (this) {
            case PREPARED -> target == ESCROWED || target == CANCELLED || target == MANUAL_HOLD;
            case ESCROWED -> target == COMPLETED || target == RETURN_PENDING || target == MANUAL_HOLD;
            case RETURN_PENDING -> target == RETURNED || target == MANUAL_HOLD;
            case COMPLETED, CANCELLED, RETURNED, MANUAL_HOLD -> false;
        };
    }
}
