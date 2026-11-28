package com.shotzok.core.sound;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ConfiguredSoundTest {
    @BeforeAll
    static void bootstrap() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void disabledCueIsSilent() {
        Player player = mock(Player.class);
        Sound sound = mock(Sound.class);

        new ConfiguredSound(false, sound, 0.65F, 1.3F).play(player);

        verify(player, never()).playSound(
                org.mockito.ArgumentMatchers.any(Location.class),
                org.mockito.ArgumentMatchers.any(Sound.class),
                org.mockito.ArgumentMatchers.anyFloat(),
                org.mockito.ArgumentMatchers.anyFloat());
    }

    @Test
    void enabledCueUsesExactConfiguredVolumeAndPitch() {
        Player player = mock(Player.class);
        Location location = mock(Location.class);
        Sound sound = mock(Sound.class);
        when(player.getLocation()).thenReturn(location);

        new ConfiguredSound(true, sound, 0.65F, 1.3F).play(player);

        verify(player).playSound(location, sound, 0.65F, 1.3F);
    }

    @Test
    void rejectsUnsafeVolumeAndPitch() {
        Sound sound = mock(Sound.class);

        assertThrows(IllegalArgumentException.class,
                () -> new ConfiguredSound(true, sound, -0.1F, 1.0F));
        assertThrows(IllegalArgumentException.class,
                () -> new ConfiguredSound(true, sound, 1.0F, 2.1F));
    }
}
