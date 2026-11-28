package com.shotzok.tpa;

final class TpaAutoAcceptPolicy {
    private TpaAutoAcceptPolicy() {
    }

    static boolean shouldAccept(boolean enabled, boolean destinationSafe, boolean safeOnly) {
        return enabled && (destinationSafe || !safeOnly);
    }
}
