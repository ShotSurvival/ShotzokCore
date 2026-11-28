package com.shotzok.advancementxp.gui;

import java.util.UUID;

public record LeaderboardEntry(
        UUID uuid,
        String name,
        double value,
        String displayValue
) {
}
