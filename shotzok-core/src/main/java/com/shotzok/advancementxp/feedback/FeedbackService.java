package com.shotzok.advancementxp.feedback;

import com.shotzok.advancementxp.config.PluginConfig;
import com.shotzok.advancementxp.service.LevelChangeResult;
import com.shotzok.advancementxp.text.Text;
import com.shotzok.settings.api.ShotzokSettingsApi;
import java.time.Duration;
import net.kyori.adventure.title.Title;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

public final class FeedbackService {
    private final JavaPlugin plugin;
    private PluginConfig config;

    public FeedbackService(JavaPlugin plugin, PluginConfig config) {
        this.plugin = plugin;
        this.config = config;
    }

    public void setConfig(PluginConfig config) {
        this.config = config;
    }

    public void sendXpFeedback(Player player, long xp, LevelChangeResult result) {
        sendXpFeedback(player, xp, result, "feedback.actionbar.text", "&a+%xp% XP &7(Advancement Complete!)");
    }

    public void sendQuestXpFeedback(Player player, long xp, LevelChangeResult result) {
        sendXpFeedback(player, xp, result, "daily-quests.claim-actionbar.text", "&a+%xp% XP &7(Daily Quest!)");
    }

    public void sendChallengeXpFeedback(Player player, long xp, LevelChangeResult result) {
        sendXpFeedback(player, xp, result, "challenges.claim-actionbar.text", "&a+%xp% XP &7(Challenge!)");
    }

    private void sendXpFeedback(Player player, long xp, LevelChangeResult result, String textPath, String fallback) {
        if (!feedbackAllowed(player)) {
            return;
        }
        if (config.bool("feedback.actionbar.enabled", true)) {
            String actionbar = config.string(textPath, fallback)
                    .replace("%xp%", String.valueOf(xp));
            if (!actionbar.isBlank()) {
                player.sendActionBar(Text.component(actionbar));
            }
        }
        if (!result.leveledUp()) {
            return;
        }
        for (int level : result.gainedLevels()) {
            sendLevelUpFeedback(player, level);
            plugin.getLogger().info(player.getName() + " reached AdvancementXP level " + level + ".");
        }
    }

    private void sendLevelUpFeedback(Player player, int level) {
        if (config.bool("feedback.level-up.title-enabled", true)) {
            String title = config.string("feedback.level-up.title", "&6LEVEL UP!");
            String subtitle = config.string("feedback.level-up.subtitle", "&fYou reached Level &e%level%&f!")
                    .replace("%level%", String.valueOf(level));
            if (!title.isBlank() || !subtitle.isBlank()) {
                player.showTitle(Title.title(
                        Text.component(title),
                        Text.component(subtitle),
                        Title.Times.times(Duration.ofMillis(250), Duration.ofMillis(1750), Duration.ofMillis(500))
                ));
            }
        }
        if (config.bool("feedback.level-up.sound-enabled", true)) {
            playSound(player, config.string("feedback.level-up.sound", "ENTITY_PLAYER_LEVELUP"));
        }
        if (config.bool("feedback.level-up.particle-enabled", true)) {
            spawnParticles(player, config.string("feedback.level-up.particle", "HAPPY_VILLAGER"));
        }
    }

    private void playSound(Player player, String soundName) {
        try {
            Sound sound = com.shotzok.core.sound.ConfiguredSoundAdapter.byName(soundName);
            player.playSound(player.getLocation(), sound, 1.0F, 1.0F);
        } catch (IllegalArgumentException ignored) {
            plugin.getLogger().warning("Invalid level-up sound in config: " + soundName);
        }
    }

    private void spawnParticles(Player player, String particleName) {
        try {
            Particle particle = Particle.valueOf(particleName);
            int count = Math.max(1, config.integer("feedback.level-up.particle-count", 20));
            player.getWorld().spawnParticle(particle, player.getLocation().add(0, 1, 0), count, 0.5, 0.6, 0.5, 0.02);
        } catch (IllegalArgumentException ignored) {
            plugin.getLogger().warning("Invalid level-up particle in config: " + particleName);
        }
    }

    private boolean feedbackAllowed(Player player) {
        if (plugin instanceof ShotzokSettingsApi api) {
            return api.advancementFeedbackEnabled(player.getUniqueId());
        }
        org.bukkit.plugin.Plugin settings = plugin.getServer().getPluginManager().getPlugin("ShotzokSettings");
        if (settings == null || !settings.isEnabled()) {
            return true;
        }
        if (settings instanceof ShotzokSettingsApi api) {
            return api.advancementFeedbackEnabled(player.getUniqueId());
        }
        plugin.getLogger().warning("ShotzokSettings is loaded but does not expose the expected API; level feedback will stay enabled.");
        return true;
    }
}
