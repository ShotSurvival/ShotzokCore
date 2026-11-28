package com.shotzok.economy.sell;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import net.kyori.adventure.text.Component;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

class SellFeedbackDispatcherTest {
    private static final Component MESSAGE = Component.text("safe");

    @Test
    void actionBarUsesPlayerActionBar() {
        Player player = mock(Player.class);

        SellFeedbackDispatcher.send(
                player,
                SellMessageDelivery.ACTION_BAR,
                MESSAGE);

        verify(player).sendActionBar(MESSAGE);
        verify(player, never()).sendMessage(MESSAGE);
    }

    @Test
    void chatUsesNormalSenderOutput() {
        Player player = mock(Player.class);

        SellFeedbackDispatcher.send(player, SellMessageDelivery.CHAT, MESSAGE);

        verify(player).sendMessage(MESSAGE);
        verify(player, never()).sendActionBar(MESSAGE);
    }

    @Test
    void disabledProducesNoPlayerOutput() {
        Player player = mock(Player.class);

        SellFeedbackDispatcher.send(
                player,
                SellMessageDelivery.DISABLED,
                MESSAGE);

        verify(player, never()).sendMessage(MESSAGE);
        verify(player, never()).sendActionBar(MESSAGE);
    }

    @Test
    void actionBarFallsBackToReadableConsoleOutput() {
        CommandSender console = mock(CommandSender.class);

        SellFeedbackDispatcher.send(
                console,
                SellMessageDelivery.ACTION_BAR,
                MESSAGE);

        verify(console).sendMessage(MESSAGE);
    }
}
