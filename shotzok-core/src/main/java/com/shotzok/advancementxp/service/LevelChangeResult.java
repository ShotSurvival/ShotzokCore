package com.shotzok.advancementxp.service;

import java.util.List;

public record LevelChangeResult(long xpChanged, List<Integer> gainedLevels) {
    public boolean leveledUp() {
        return !gainedLevels.isEmpty();
    }
}
