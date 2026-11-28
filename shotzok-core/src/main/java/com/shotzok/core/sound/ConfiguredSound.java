package com.shotzok.core.sound;

import java.util.Objects;
import org.bukkit.Sound;
import org.bukkit.entity.Player;

/** A validated, individually switchable player sound from an owner-managed config. */
public record ConfiguredSound(
        boolean enabled,
        Sound sound,
        float volume,
        float pitch
) {
    public ConfiguredSound {
        Objects.requireNonNull(sound, "sound");
        if (!Float.isFinite(volume) || volume < 0.0F || volume > 10.0F
                || !Float.isFinite(pitch) || pitch < 0.0F || pitch > 2.0F) {
            throw new IllegalArgumentException("Invalid configured sound volume or pitch.");
        }
    }

    /**
     * The same cue, switched off.
     *
     * <p>For an optional cue an owner's config does not mention yet. The
     * record needs a real {@link Sound} even when nothing will be played, and
     * borrowing one from a cue that was configured avoids a registry lookup
     * just to represent silence.
     */
    public ConfiguredSound disabled() {
        return enabled ? new ConfiguredSound(false, sound, volume, pitch) : this;
    }

    public void play(Player player) {
        Objects.requireNonNull(player, "player");
        if (enabled) {
            player.playSound(player.getLocation(), sound, volume, pitch);
        }
    }
}
