package com.shotzok.afk;

final class RewardNotificationPolicy {
    private RewardNotificationPolicy() {
    }

    static boolean shouldNotify(boolean includesAfkAreaReward, boolean passiveNotificationEnabled) {
        return includesAfkAreaReward || passiveNotificationEnabled;
    }
}
