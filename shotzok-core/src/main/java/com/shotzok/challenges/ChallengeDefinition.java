package com.shotzok.challenges;

import java.util.List;
import org.bukkit.Material;
import org.bukkit.entity.EntityType;

public record ChallengeDefinition(
        String id,
        ChallengeCategory category,
        String name,
        String objective,
        Material icon,
        long target,
        long xp,
        Material itemMaterial,
        List<Material> blockMaterials,
        List<EntityType> entityTypes,
        boolean requireMature,
        int automaticMaximumAmount
) {
}
