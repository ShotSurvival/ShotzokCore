package com.shotzok.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.entity.Warden;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.junit.jupiter.api.Test;

class SettingsEffectsTest {
    @org.junit.jupiter.api.BeforeAll
    static void bootstrap() {
        com.shotzok.economy.sell.PaperRegistryTestBootstrap.install();
    }

    @Test
    void nightVisionUsesTheInfiniteDurationSentinel() {
        assertEquals(PotionEffect.INFINITE_DURATION, SettingsEffects.nightVisionDuration());
    }

    @Test
    void turningNightVisionOffRemovesOnlyTheSettingsEffect() {
        Player own = mock(Player.class);
        when(own.getPotionEffect(PotionEffectType.NIGHT_VISION))
                .thenReturn(SettingsEffects.settingsNightVision());
        SettingsEffects.applyNightVision(own, false);
        verify(own).removePotionEffect(PotionEffectType.NIGHT_VISION);

        Player brewed = mock(Player.class);
        when(brewed.getPotionEffect(PotionEffectType.NIGHT_VISION)).thenReturn(
                new PotionEffect(PotionEffectType.NIGHT_VISION, 9600, 0));
        SettingsEffects.applyNightVision(brewed, false);
        verify(brewed, never()).removePotionEffect(PotionEffectType.NIGHT_VISION);

        Player otherPluginInfinite = mock(Player.class);
        when(otherPluginInfinite.getPotionEffect(PotionEffectType.NIGHT_VISION)).thenReturn(
                new PotionEffect(PotionEffectType.NIGHT_VISION, PotionEffect.INFINITE_DURATION, 0, false, true, true));
        SettingsEffects.applyNightVision(otherPluginInfinite, false);
        verify(otherPluginInfinite, never()).removePotionEffect(PotionEffectType.NIGHT_VISION);

        Player none = mock(Player.class);
        SettingsEffects.applyNightVision(none, false);
        verify(none, never()).removePotionEffect(PotionEffectType.NIGHT_VISION);
    }

    @Test
    void clearingBlockedTargetsAlsoClearsWardenAngerMemory() {
        Player player = mock(Player.class);
        World world = mock(World.class);
        Warden warden = mock(Warden.class);
        when(player.getWorld()).thenReturn(world);
        when(world.getEntities()).thenReturn(List.of(warden));

        SettingsEffects.clearBlockedMobTargets(player, settings(false, true));

        verify(warden).clearAnger(player);
    }

    private PlayerSettings settings(boolean mobTargeting, boolean phantomTargeting) {
        return new PlayerSettings(
                true, true, true, true, true,
                true, true, true, true, true,
                true, false, true, true,
                mobTargeting, phantomTargeting,
                false, false, false,
                true, true, true, true);
    }
}
