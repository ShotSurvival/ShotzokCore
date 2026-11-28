package com.shotzok.settings;

import org.bukkit.entity.Mob;
import org.bukkit.entity.Phantom;
import org.bukkit.entity.Player;
import org.bukkit.entity.Warden;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

public final class SettingsEffects {
    private SettingsEffects() {
    }

    public static void apply(Player player, PlayerSettings settings) {
        applyNightVision(player, settings.nightVision());
        clearBlockedMobTargets(player, settings);
    }

    public static void applyNightVision(Player player, boolean enabled) {
        if (enabled) {
            player.addPotionEffect(settingsNightVision());
            return;
        }
        /*
         * Off means "remove the effect this preference added", not "remove any
         * Night Vision". A brewed potion, a beacon-style grant or another
         * plugin's effect survives joins, respawns and /settings reload.
         */
        if (isSettingsNightVision(player.getPotionEffect(PotionEffectType.NIGHT_VISION))) {
            player.removePotionEffect(PotionEffectType.NIGHT_VISION);
        }
    }

    static PotionEffect settingsNightVision() {
        return new PotionEffect(
                PotionEffectType.NIGHT_VISION,
                nightVisionDuration(),
                NIGHT_VISION_AMPLIFIER,
                true,
                false,
                false);
    }

    /** Matches exactly the signature {@link #settingsNightVision()} creates. */
    static boolean isSettingsNightVision(PotionEffect effect) {
        return effect != null
                && effect.getType().equals(PotionEffectType.NIGHT_VISION)
                && effect.isInfinite()
                && effect.getAmplifier() == NIGHT_VISION_AMPLIFIER
                && effect.isAmbient()
                && !effect.hasParticles()
                && !effect.hasIcon();
    }

    private static final int NIGHT_VISION_AMPLIFIER = 0;

    static int nightVisionDuration() {
        return PotionEffect.INFINITE_DURATION;
    }

    public static void clearBlockedMobTargets(Player player, PlayerSettings settings) {
        for (org.bukkit.entity.Entity entity : player.getWorld().getEntities()) {
            if (!(entity instanceof Mob mob)
                    || !MobTargetingPolicy.blocks(
                            entity instanceof Phantom,
                            true,
                            settings)) {
                continue;
            }
            clearMobTarget(mob, player);
        }
    }

    static void clearMobTarget(Mob mob, Player player) {
        if (mob instanceof Warden warden) warden.clearAnger(player);
        if (player.equals(mob.getTarget())) {
            mob.setTarget(null);
            mob.getPathfinder().stopPathfinding();
        }
    }
}
