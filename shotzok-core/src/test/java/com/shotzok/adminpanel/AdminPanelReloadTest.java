package com.shotzok.adminpanel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class AdminPanelReloadTest {
    private static final String EMPTY = "<empty>";

    @Test
    void validFileSwapsInAuthenticationAndConfigTogether() {
        Steps steps = new Steps(true, new AdminPanelReload.Authentication<>("store-2", false, true), "config-2");
        AdminPanelReload.State<String, String> previous =
                new AdminPanelReload.State<>("store-1", "config-1", false, true);

        AdminPanelReload.Result<String, String> result = AdminPanelReload.apply(previous, steps);

        assertTrue(result.accepted());
        assertTrue(result.state().valid());
        assertEquals("store-2", result.state().store());
        assertEquals("config-2", result.state().config());
        assertEquals(List.of("validate", "auth", "config:mutable"), steps.calls);
    }

    /**
     * The audited bug: startup correctly locked on an invalid file, then a
     * reload bootstrapped authentication (which used to mark the panel valid)
     * and failed the public config, leaving the panel open on an empty config.
     */
    @Test
    void invalidFileAfterLockedStartupStaysLockedAndNeverBootstrapsAuthentication() {
        Steps startupSteps = new Steps(false, new AdminPanelReload.Authentication<>("store", false, true), "config");
        AdminPanelReload.Result<String, String> startup = AdminPanelReload.apply(null, startupSteps);
        assertFalse(startup.accepted());
        assertFalse(startup.state().valid());
        assertEquals(EMPTY, startup.state().config());

        Steps reloadSteps = new Steps(false, new AdminPanelReload.Authentication<>("store", false, true), "config");
        AdminPanelReload.Result<String, String> reload = AdminPanelReload.apply(startup.state(), reloadSteps);

        assertFalse(reload.accepted());
        assertFalse(reload.state().valid());
        assertEquals(List.of("validate"), reloadSteps.calls);
    }

    @Test
    void publicConfigFailureAfterAuthenticationKeepsPanelLocked() {
        Steps steps = new Steps(true, new AdminPanelReload.Authentication<>("store", false, true), null);
        AdminPanelReload.State<String, String> locked =
                new AdminPanelReload.State<>(null, EMPTY, false, false);

        AdminPanelReload.Result<String, String> result = AdminPanelReload.apply(locked, steps);

        assertFalse(result.accepted());
        assertFalse(result.state().valid());
    }

    @Test
    void rejectedReloadKeepsThePreviousValidState() {
        AdminPanelReload.State<String, String> previous =
                new AdminPanelReload.State<>("store-1", "config-1", false, true);
        for (Steps steps : List.of(
                new Steps(false, new AdminPanelReload.Authentication<>("store-2", false, true), "config-2"),
                new Steps(true, null, "config-2"),
                new Steps(true, new AdminPanelReload.Authentication<>("store-2", false, false), "config-2"),
                new Steps(true, new AdminPanelReload.Authentication<>("store-2", false, true), null))) {
            AdminPanelReload.Result<String, String> result = AdminPanelReload.apply(previous, steps);
            assertFalse(result.accepted());
            assertSame(previous, result.state());
        }
    }

    @Test
    void bootstrapRejectingTheLegacyFileLocksAFreshPanel() {
        Steps steps = new Steps(true, new AdminPanelReload.Authentication<>("store", false, false), "config");

        AdminPanelReload.Result<String, String> result = AdminPanelReload.apply(null, steps);

        assertFalse(result.accepted());
        assertFalse(result.state().valid());
        assertNull(result.state().store());
        assertEquals(List.of("validate", "auth"), steps.calls);
    }

    @Test
    void pendingLegacyCleanupLoadsThePublicConfigWithoutMutation() {
        Steps steps = new Steps(true, new AdminPanelReload.Authentication<>("store", true, true), "config");

        AdminPanelReload.Result<String, String> result = AdminPanelReload.apply(null, steps);

        assertTrue(result.accepted());
        assertTrue(result.state().cleanupPending());
        assertEquals(List.of("validate", "auth", "config:read-only"), steps.calls);
    }

    private static final class Steps implements AdminPanelReload.Steps<String, String> {
        private final boolean valid;
        private final AdminPanelReload.Authentication<String> authentication;
        private final String config;
        private final List<String> calls = new ArrayList<>();

        private Steps(boolean valid, AdminPanelReload.Authentication<String> authentication, String config) {
            this.valid = valid;
            this.authentication = authentication;
            this.config = config;
        }

        @Override
        public boolean validatePublicConfig() {
            calls.add("validate");
            return valid;
        }

        @Override
        public AdminPanelReload.Authentication<String> loadAuthentication() {
            calls.add("auth");
            return authentication;
        }

        @Override
        public String loadPublicConfig(boolean mutationAllowed) {
            calls.add(mutationAllowed ? "config:mutable" : "config:read-only");
            return config;
        }

        @Override
        public String emptyConfig() {
            return EMPTY;
        }
    }
}
