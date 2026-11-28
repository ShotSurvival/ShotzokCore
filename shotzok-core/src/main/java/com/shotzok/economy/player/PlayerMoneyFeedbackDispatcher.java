package com.shotzok.economy.player;

import com.shotzok.core.text.ConfigText;
import java.util.Map;
import java.util.Objects;
import net.kyori.adventure.text.Component;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

final class PlayerMoneyFeedbackDispatcher {
    private PlayerMoneyFeedbackDispatcher() {
    }

    static void send(
            CommandSender sender,
            PlayerMoneyMessage configured,
            Map<String, String> placeholders
    ) {
        Objects.requireNonNull(sender, "sender");
        Objects.requireNonNull(configured, "configured");
        Objects.requireNonNull(placeholders, "placeholders");
        if (configured.delivery() == PlayerMoneyMessageDelivery.DISABLED
                || configured.text().isBlank()) {
            return;
        }
        Component component = ConfigText.parse(
                configured.text(), tokens(placeholders));
        if (configured.delivery() == PlayerMoneyMessageDelivery.ACTION_BAR
                && sender instanceof Player player) {
            player.sendActionBar(component);
            return;
        }
        sender.sendMessage(component);
    }

    static void sendPaymentConfirmation(
            CommandSender sender,
            PlayerMoneyMessage configured,
            Map<String, String> placeholders,
            boolean mirrorToChat
    ) {
        Objects.requireNonNull(sender, "sender");
        Objects.requireNonNull(configured, "configured");
        Objects.requireNonNull(placeholders, "placeholders");
        if (configured.delivery() != PlayerMoneyMessageDelivery.ACTION_BAR
                || !(sender instanceof Player player)
                || configured.text().isBlank()) {
            send(sender, configured, placeholders);
            return;
        }
        Component component = ConfigText.parse(
                configured.text(), tokens(placeholders));
        player.sendActionBar(component);
        if (mirrorToChat) {
            player.sendMessage(component);
        }
    }

    private static Map<String, String> tokens(
            Map<String, String> placeholders
    ) {
        Map<String, String> tokens = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, String> entry : placeholders.entrySet()) {
            tokens.put("%" + entry.getKey() + "%", entry.getValue());
        }
        return tokens;
    }
}
