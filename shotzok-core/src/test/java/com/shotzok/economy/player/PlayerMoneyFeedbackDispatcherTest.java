package com.shotzok.economy.player;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.util.Map;
import net.kyori.adventure.text.Component;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

class PlayerMoneyFeedbackDispatcherTest {
    @Test
    void actionBarUsesPlayerActionBarAndConsoleFallsBackToChat() {
        Player player = mock(Player.class);
        CommandSender console = mock(CommandSender.class);
        PlayerMoneyMessage message = new PlayerMoneyMessage(
                "<green>%amount%</green>",
                PlayerMoneyMessageDelivery.ACTION_BAR);

        PlayerMoneyFeedbackDispatcher.send(player, message, Map.of("amount", "$1.50"));
        PlayerMoneyFeedbackDispatcher.send(console, message, Map.of("amount", "$1.50"));

        verify(player).sendActionBar(any(Component.class));
        verify(player, never()).sendMessage(any(Component.class));
        verify(console).sendMessage(any(Component.class));
    }

    @Test
    void chatAndDisabledAreDeterministic() {
        Player player = mock(Player.class);
        PlayerMoneyFeedbackDispatcher.send(
                player,
                new PlayerMoneyMessage("chat", PlayerMoneyMessageDelivery.CHAT),
                Map.of());
        PlayerMoneyFeedbackDispatcher.send(
                player,
                new PlayerMoneyMessage("off", PlayerMoneyMessageDelivery.DISABLED),
                Map.of());

        verify(player).sendMessage(any(Component.class));
        verify(player, never()).sendActionBar(any(Component.class));
    }

    @Test
    void paymentConfirmationMirrorsActionBarIntoChatWhenEnabled() {
        Player player = mock(Player.class);
        PlayerMoneyFeedbackDispatcher.sendPaymentConfirmation(
                player,
                new PlayerMoneyMessage(
                        "<green>%amount%</green>",
                        PlayerMoneyMessageDelivery.ACTION_BAR),
                Map.of("amount", "$25"),
                true);

        verify(player).sendActionBar(any(Component.class));
        verify(player).sendMessage(any(Component.class));
    }

    @Test
    void paymentConfirmationKeepsActionBarOnlyWhenPersonalSettingDisabled() {
        Player player = mock(Player.class);
        PlayerMoneyFeedbackDispatcher.sendPaymentConfirmation(
                player,
                new PlayerMoneyMessage(
                        "<green>%amount%</green>",
                        PlayerMoneyMessageDelivery.ACTION_BAR),
                Map.of("amount", "$25"),
                false);

        verify(player).sendActionBar(any(Component.class));
        verify(player, never()).sendMessage(any(Component.class));
    }

    @Test
    void paymentConfirmationStillHonorsChatAndDisabledOverrides() {
        Player chat = mock(Player.class);
        Player disabled = mock(Player.class);
        PlayerMoneyFeedbackDispatcher.sendPaymentConfirmation(
                chat,
                new PlayerMoneyMessage("chat", PlayerMoneyMessageDelivery.CHAT),
                Map.of(),
                false);
        PlayerMoneyFeedbackDispatcher.sendPaymentConfirmation(
                disabled,
                new PlayerMoneyMessage("off", PlayerMoneyMessageDelivery.DISABLED),
                Map.of(),
                true);

        verify(chat).sendMessage(any(Component.class));
        verify(chat, never()).sendActionBar(any(Component.class));
        verify(disabled, never()).sendMessage(any(Component.class));
        verify(disabled, never()).sendActionBar(any(Component.class));
    }
}
