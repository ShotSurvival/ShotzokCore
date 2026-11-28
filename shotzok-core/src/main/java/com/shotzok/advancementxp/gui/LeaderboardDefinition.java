package com.shotzok.advancementxp.gui;

import org.bukkit.Material;

public record LeaderboardDefinition(
        String id,
        String type,
        String name,
        Material material,
        String currency,
        String statistic,
        int slot,
        boolean enabled
) {
}
