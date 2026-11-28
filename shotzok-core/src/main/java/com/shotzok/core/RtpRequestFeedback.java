package com.shotzok.core;

import org.bukkit.Location;
import org.bukkit.entity.Player;

interface RtpRequestFeedback {
    void warmup(Player player, int seconds);

    void searching(Player player);

    void cooldown(Player player, long remainingSeconds);

    void busy(Player player);

    void unavailable(Player player);

    void cancelled(Player player, RtpCancellationReason reason);

    void failed(Player player);

    void success(Player player, Location destination);
}
