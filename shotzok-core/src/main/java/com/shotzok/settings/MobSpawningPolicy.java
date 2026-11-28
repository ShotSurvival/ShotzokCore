package com.shotzok.settings;

import java.util.Locale;
import java.util.Set;

final class MobSpawningPolicy {
    private MobSpawningPolicy() {
    }

    static boolean blocks(boolean spawningEnabled, boolean hostile, String spawnReason, Set<String> blockedReasons) {
        if (spawningEnabled || !hostile || spawnReason == null) {
            return false;
        }
        return blockedReasons.contains(spawnReason.toUpperCase(Locale.ROOT));
    }
}
