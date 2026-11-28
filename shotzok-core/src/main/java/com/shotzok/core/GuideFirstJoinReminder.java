package com.shotzok.core;

import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;

final class GuideFirstJoinReminder {
    private GuideFirstJoinReminder() {
    }

    static boolean shouldStart(Player player, boolean enabled) {
        return enabled && !player.hasPlayedBefore();
    }

    static void schedule(
            Plugin plugin,
            BukkitScheduler scheduler,
            Player player,
            Component message,
            long delayTicks,
            long durationTicks,
            long intervalTicks
    ) {
        long duration = Math.max(1L, durationTicks);
        long delay = Math.max(0L, Math.min(delayTicks, duration - 1L));
        long interval = Math.max(1L, Math.min(intervalTicks, duration));
        scheduler.runTaskLater(
                plugin,
                () -> show(scheduler, plugin, player, message, duration - delay, interval),
                delay);
    }

    private static void show(
            BukkitScheduler scheduler,
            Plugin plugin,
            Player player,
            Component message,
            long remainingTicks,
            long intervalTicks
    ) {
        if (!player.isOnline()) {
            return;
        }
        player.sendActionBar(message);
        if (remainingTicks <= intervalTicks) {
            return;
        }
        scheduler.runTaskLater(
                plugin,
                () -> show(
                        scheduler,
                        plugin,
                        player,
                        message,
                        remainingTicks - intervalTicks,
                        intervalTicks),
                intervalTicks);
    }
}
