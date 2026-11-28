package com.shotzok.core.message;

import java.util.Map;
import java.util.Objects;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/** Delivers configured feedback while honoring blank and disabled contracts. */
public final class ConfiguredMessageDispatcher {
    private ConfiguredMessageDispatcher() {
    }

    public static void send(
            CommandSender sender,
            ConfiguredMessage message,
            Map<String, String> literalPlaceholders
    ) {
        send(sender, message, literalPlaceholders, true);
    }

    /**
     * The chat preference suppresses CHAT only; security/status ACTION_BAR
     * feedback remains available.
     */
    public static void send(
            CommandSender sender,
            ConfiguredMessage message,
            Map<String, String> literalPlaceholders,
            boolean chatEnabled
    ) {
        Objects.requireNonNull(sender, "sender");
        Objects.requireNonNull(message, "message");
        Objects.requireNonNull(literalPlaceholders, "literalPlaceholders");
        if (!message.sendsPacket()
                || message.delivery() == MessageDelivery.CHAT && !chatEnabled) {
            return;
        }
        var rendered = message.render(literalPlaceholders);
        if (message.delivery() == MessageDelivery.ACTION_BAR
                && sender instanceof Player player) {
            player.sendActionBar(rendered);
            return;
        }
        sender.sendMessage(rendered);
    }
}
