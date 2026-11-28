package com.shotzok.challenges;

import com.shotzok.challenges.ChallengeMenuHolder.BackTarget;

record ChallengeNavigationButton(int slot, String itemPath, boolean enabled) {
    static ChallengeNavigationButton resolve(
            BackTarget target,
            int backSlot,
            int closeSlot,
            boolean closeEnabled
    ) {
        return target == BackTarget.NONE
                ? new ChallengeNavigationButton(closeSlot, "gui.close-item", closeEnabled)
                : new ChallengeNavigationButton(backSlot, "gui.back-item", true);
    }
}
