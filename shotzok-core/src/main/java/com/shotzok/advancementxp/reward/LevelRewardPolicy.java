package com.shotzok.advancementxp.reward;

public final class LevelRewardPolicy {
    private LevelRewardPolicy() {
    }

    public static boolean isUnlocked(int playerLevel, int rewardLevel, int maximumLevel) {
        if (rewardLevel < 1 || rewardLevel > maximumLevel) {
            return false;
        }
        return playerLevel > rewardLevel
                || (rewardLevel == maximumLevel && playerLevel >= maximumLevel);
    }
}
