package com.shotzok.economy.sell;

import java.util.Objects;
import net.kyori.adventure.text.Component;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

final class SellFeedbackDispatcher {
    private SellFeedbackDispatcher() {
    }

    static void send(
            CommandSender sender,
            SellMessageDelivery delivery,
            Component component
    ) {
        Objects.requireNonNull(sender, "sender");
        Objects.requireNonNull(delivery, "delivery");
        Objects.requireNonNull(component, "component");
        if (delivery == SellMessageDelivery.DISABLED) {
            return;
        }
        if (delivery == SellMessageDelivery.ACTION_BAR
                && sender instanceof Player player) {
            player.sendActionBar(component);
            return;
        }
        sender.sendMessage(component);
    }
}
