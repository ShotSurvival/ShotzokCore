package com.shotzok.advancementxp.quest;

import java.util.List;
import org.bukkit.Material;
import org.bukkit.entity.EntityType;

public record DailyQuestDefinition(
        String id,
        DailyQuestType type,
        String name,
        List<String> lore,
        Material icon,
        int target,
        long xp,
        List<Material> materials,
        List<EntityType> entityTypes
) {
}
