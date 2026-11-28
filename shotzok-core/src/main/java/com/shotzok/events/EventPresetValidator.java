package com.shotzok.events;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public final class EventPresetValidator {
    private EventPresetValidator() {
    }

    public static List<String> validate(EventPreset preset, Set<String> themes, Set<String> kits) {
        List<String> errors = new ArrayList<>();
        if (preset.name().isBlank()) errors.add("name");
        if (!themes.contains(preset.themeId())) errors.add("theme");
        if (!kits.contains(preset.kitId())) errors.add("kit");
        if (preset.minimumRadius() < 1 || preset.startRadius() <= preset.minimumRadius()
                || preset.startRadius() > 29_999_984) {
            errors.add("radius");
        }
        if (preset.shrinkDelaySeconds() < 0 || preset.shrinkBlocks() < 1 || preset.shrinkIntervalSeconds() < 1) {
            errors.add("shrink");
        }
        if (preset.minimumPlayers() < 2 || preset.maximumPlayers() < preset.minimumPlayers()) errors.add("players");
        if (preset.maximumWinners() < 1 || preset.maximumWinners() >= preset.minimumPlayers()
                || preset.maximumWinners() > preset.maximumPlayers()) {
            errors.add("winners");
        }
        if (preset.joinSeconds() < 10) errors.add("join-time");
        if (preset.disconnectPolicy() == DisconnectPolicy.GRACE && preset.disconnectGraceSeconds() < 10) {
            errors.add("disconnect");
        }
        return List.copyOf(errors);
    }
}
