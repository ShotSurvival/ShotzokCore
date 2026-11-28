package com.shotzok.afk;

enum RewardMode {
    NONE(false),
    AFK_NORMAL(true),
    PASSIVE_RANKED(false);

    private final boolean afkArea;

    RewardMode(boolean afkArea) {
        this.afkArea = afkArea;
    }

    boolean afkArea() {
        return afkArea;
    }

    static RewardMode forPlayer(boolean insideAfkArea, boolean ranked) {
        if (insideAfkArea) {
            return AFK_NORMAL;
        }
        return ranked ? PASSIVE_RANKED : NONE;
    }
}
