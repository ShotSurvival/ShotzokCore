package com.shotzok.tpa;

final class TpaConfirmationPolicy {
    private TpaConfirmationPolicy() {
    }

    static boolean shouldOpen(boolean enabledByPlayer, boolean destinationSafe, boolean forceForUnsafe) {
        return enabledByPlayer || (forceForUnsafe && !destinationSafe);
    }
}
