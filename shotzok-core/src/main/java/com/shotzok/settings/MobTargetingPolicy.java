package com.shotzok.settings;

final class MobTargetingPolicy {
    private MobTargetingPolicy() {
    }

    static boolean blocks(boolean phantom, boolean mob, PlayerSettings settings) {
        if (phantom && !settings.phantomTargeting()) {
            return true;
        }
        return mob && !settings.mobTargeting();
    }
}
