package com.shotzok.challenges;

import java.util.Map;
import org.bukkit.configuration.file.YamlConfiguration;

final class ChallengeObjectiveMigration {
    private static final Map<String, Replacement> REPLACEMENTS = Map.of(
            "definitions.farming.wheat.objective",
            new Replacement("Harvest %target% wheat", "Collect %target% wheat"),
            "definitions.farming.sweet-berries.objective",
            new Replacement("Harvest %target% sweet berries", "Collect %target% sweet berries"),
            "definitions.mining.cobblestone.objective",
            new Replacement("Mine %target% cobblestone", "Collect %target% cobblestone"),
            "definitions.mining.basalt.objective",
            new Replacement("Mine %target% basalt", "Collect %target% basalt"),
            "definitions.mining.stone.objective",
            new Replacement("Mine %target% stone", "Collect %target% stone"),
            "definitions.mining.dirt.objective",
            new Replacement("Dig %target% dirt", "Collect %target% dirt"),
            "definitions.mining.netherrack.objective",
            new Replacement("Mine %target% netherrack", "Collect %target% netherrack"));

    private ChallengeObjectiveMigration() {
    }

    static boolean migrate(YamlConfiguration config) {
        boolean changed = false;
        for (Map.Entry<String, Replacement> entry : REPLACEMENTS.entrySet()) {
            Replacement replacement = entry.getValue();
            if (replacement.oldValue().equals(config.getString(entry.getKey(), ""))) {
                config.set(entry.getKey(), replacement.newValue());
                changed = true;
            }
        }
        return changed;
    }

    private record Replacement(String oldValue, String newValue) {
    }
}
