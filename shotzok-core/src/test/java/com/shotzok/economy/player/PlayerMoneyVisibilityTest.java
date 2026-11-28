package com.shotzok.economy.player;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

class PlayerMoneyVisibilityTest {
    @Test void vanishedRecipientIsOfflineToSendersWhoCannotSeeThem() {
        Player sender = mock(Player.class);
        Player staff = mock(Player.class);
        when(staff.isOnline()).thenReturn(true);
        when(sender.canSee(staff)).thenReturn(false);
        assertFalse(ShotzokPlayerMoneyModule.visibleOnline(sender, staff));
        when(sender.canSee(staff)).thenReturn(true);
        assertTrue(ShotzokPlayerMoneyModule.visibleOnline(sender, staff));
        assertFalse(ShotzokPlayerMoneyModule.visibleOnline(sender, null));
        when(staff.isOnline()).thenReturn(false);
        assertFalse(ShotzokPlayerMoneyModule.visibleOnline(sender, staff));
    }

    @Test void cooldownExpiresToZeroSoItsEntryCanBeDropped() {
        long started = 1_000_000_000L;
        assertEquals(3_000L, ShotzokPlayerMoneyModule.cooldownRemaining(started, started, 3_000L));
        assertEquals(1_000L, ShotzokPlayerMoneyModule.cooldownRemaining(started, started + 2_000_000_000L, 3_000L));
        assertEquals(0L, ShotzokPlayerMoneyModule.cooldownRemaining(started, started + 3_000_000_000L, 3_000L));
        assertEquals(0L, ShotzokPlayerMoneyModule.cooldownRemaining(started, started, 0L));
    }
}
