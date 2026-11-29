package com.shotzok.advancementxp.gui;

import com.shotzok.advancementxp.config.PluginConfig;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

public final class GuiSound {
    private GuiSound() {
    }

    public static void play(JavaPlugin plugin, PluginConfig config, Player player, String path) {
        if (!config.bool(path + ".enabled", true)) {
            return;
        }
        String soundName = config.string(path + ".sound", "UI_BUTTON_CLICK");
        float volume = (float) config.decimal(path + ".volume", 1.0D);
        float pitch = (float) config.decimal(path + ".pitch", 1.0D);
        try {
            Sound sound = com.shotzok.core.sound.ConfiguredSoundAdapter.byName(soundName);
            player.playSound(player.getLocation(), sound, volume, pitch);
        } catch (IllegalArgumentException ignored) {
            plugin.getLogger().warning("Invalid GUI sound in config at " + path + ".sound: " + soundName);
        }
    }
}
