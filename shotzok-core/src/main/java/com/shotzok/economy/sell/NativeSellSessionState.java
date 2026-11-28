package com.shotzok.economy.sell;

public enum NativeSellSessionState {
    OPEN,
    PREPARED,
    FINISHED,
    RESTORED,
    MANUAL_HOLD;

    public boolean terminal() {
        return this == FINISHED || this == RESTORED || this == MANUAL_HOLD;
    }

    public boolean canTransitionTo(NativeSellSessionState target) {
        return switch (this) {
            case OPEN -> target == PREPARED || target == RESTORED || target == MANUAL_HOLD;
            case PREPARED -> target == FINISHED || target == RESTORED || target == MANUAL_HOLD;
            case FINISHED, RESTORED, MANUAL_HOLD -> false;
        };
    }
}
