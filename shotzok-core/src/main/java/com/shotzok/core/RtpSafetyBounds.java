package com.shotzok.core;

final class RtpSafetyBounds {
    private RtpSafetyBounds() {
    }

    static int minimumTeleportY(int worldMinimumHeight, int portalMinimumY, int configuredMinimumY) {
        return Math.max(Math.max(worldMinimumHeight + 1, portalMinimumY), configuredMinimumY);
    }
}
