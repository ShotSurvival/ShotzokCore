package com.shotzok.adminpanel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class AdminPanelAuditFixesTest {
    @Test
    void onlyTheFullWipeNeedsTheTargetOnline() {
        assertTrue(ShotzokAdminPanelPlugin.requiresOnlineTarget("full"));
        assertTrue(ShotzokAdminPanelPlugin.requiresOnlineTarget(" FULL "));
        for (String scope : new String[] {"homes", "settings", "levels", "all"}) {
            assertFalse(ShotzokAdminPanelPlugin.requiresOnlineTarget(scope), scope);
        }
    }

    @Test
    void legacyWipeCurrencyWarnsOnlyWhenItDisagreesWithTheKeyCurrency() {
        assertFalse(ShotzokAdminPanelPlugin.wipeCurrencyDiffers("keys", "keys"));
        assertFalse(ShotzokAdminPanelPlugin.wipeCurrencyDiffers("Keys", "keys"));
        assertFalse(ShotzokAdminPanelPlugin.wipeCurrencyDiffers("", "keys"));
        assertFalse(ShotzokAdminPanelPlugin.wipeCurrencyDiffers(null, "keys"));
        assertTrue(ShotzokAdminPanelPlugin.wipeCurrencyDiffers("keys", "shards"));
        assertTrue(ShotzokAdminPanelPlugin.wipeCurrencyDiffers("keys", ""));
    }

    @Test
    void chatPromptTimeoutUsesTheModPanelBounds() {
        assertEquals(60, ShotzokAdminPanelPlugin.DEFAULT_INPUT_TIMEOUT_SECONDS);
        assertEquals(10, ShotzokAdminPanelPlugin.clampInputTimeout(0));
        assertEquals(45, ShotzokAdminPanelPlugin.clampInputTimeout(45));
        assertEquals(300, ShotzokAdminPanelPlugin.clampInputTimeout(100_000));
    }

    @Test
    void codeDefaultKeyDisplayAlwaysCarriesTheKey() {
        assertTrue(ShotzokAdminPanelPlugin.DEFAULT_KEY_GENERATED.stream()
                .anyMatch(line -> line.contains("%key%")));
        assertTrue(ShotzokAdminPanelPlugin.DEFAULT_KEY_RETRY_PROMPT.contains("cancel"));
        assertTrue(ShotzokAdminPanelPlugin.DEFAULT_DATA_RESET_PARTIAL.contains("%error%"));
    }

    @Test
    void playerHeadsResolveThroughTheirRenderedBinding() {
        AdminPanelHolder holder = AdminPanelHolder.players(0, "");
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        holder.bindPlayer(10, first);
        holder.bindPlayer(11, second);

        assertEquals(first, holder.playerAt(10));
        assertEquals(second, holder.playerAt(11));
        assertNull(holder.playerAt(12));
    }
}
