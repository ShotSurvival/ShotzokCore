package com.shotzok.vanish;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class VanishPersistencePolicyTest {
    @Test
    void onlyPersistsVanishForPlayersWithReconnectEnabled() {
        UUID persistent = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID sessionOnly = UUID.fromString("00000000-0000-0000-0000-000000000002");

        assertEquals(
                java.util.List.of(persistent.toString()),
                VanishPersistencePolicy.persistedVanished(
                        Set.of(persistent, sessionOnly),
                        Set.of(sessionOnly)));
    }

    @Test
    void persistedVanishIsRevokedOnlyWhenThePermissionIsGone() {
        org.junit.jupiter.api.Assertions.assertTrue(VanishPersistencePolicy.mustRevoke(true, false));
        org.junit.jupiter.api.Assertions.assertFalse(VanishPersistencePolicy.mustRevoke(true, true));
        org.junit.jupiter.api.Assertions.assertFalse(VanishPersistencePolicy.mustRevoke(false, false));
    }
}
