package com.shotzok.adminpanel;

import java.util.Objects;

/**
 * The Admin Panel's authentication store and public {@code admin-panel.yml}
 * are one security unit: they are validated together and only ever swapped in
 * together.
 *
 * <p>They used to be loaded in two independent steps. {@code /adminpanel
 * reload} bootstrapped authentication first, which marked the panel usable,
 * and only then loaded the public file; when that second step failed nothing
 * put the flag back, so a file that had correctly locked the panel at startup
 * (for example {@code security.remember-minutes: 0}) unlocked it on reload
 * with an empty configuration - and a staff member without a credential got
 * one generated whose one-time key was never displayed.
 *
 * <p>The order is now: strict read-only validation of the whole public file,
 * then the private authentication bootstrap, then the public config load.
 * Any failing step rejects the reload. A rejected reload keeps the previous
 * state when that state was valid; otherwise the panel stays locked.
 */
final class AdminPanelReload {
    private AdminPanelReload() {
    }

    /** One complete Admin Panel security state. {@code valid} gates all access. */
    record State<S, C>(S store, C config, boolean cleanupPending, boolean valid) {
        State {
            Objects.requireNonNull(config, "config");
            if (valid) {
                Objects.requireNonNull(store, "store");
            }
        }
    }

    /**
     * Result of the private authentication bootstrap. {@code configValid} is
     * false when the bootstrap itself rejected the public file.
     */
    record Authentication<S>(S store, boolean cleanupPending, boolean configValid) {
    }

    interface Steps<S, C> {
        /** Strict, read-only validation of the whole public file. */
        boolean validatePublicConfig();

        /** Private store bootstrap/migration; {@code null} when it was rejected. */
        Authentication<S> loadAuthentication();

        /** The validated public config, or {@code null} when it was rejected. */
        C loadPublicConfig(boolean mutationAllowed);

        /** Placeholder config for a panel that has never had a valid state. */
        C emptyConfig();
    }

    record Result<S, C>(State<S, C> state, boolean accepted) {
    }

    static <S, C> Result<S, C> apply(State<S, C> previous, Steps<S, C> steps) {
        Objects.requireNonNull(steps, "steps");
        if (!steps.validatePublicConfig()) {
            return reject(previous, steps);
        }
        Authentication<S> authentication = steps.loadAuthentication();
        if (authentication == null
                || !authentication.configValid()
                || authentication.store() == null) {
            return reject(previous, steps);
        }
        C config = steps.loadPublicConfig(!authentication.cleanupPending());
        if (config == null) {
            return reject(previous, steps);
        }
        return new Result<>(
                new State<>(
                        authentication.store(),
                        config,
                        authentication.cleanupPending(),
                        true),
                true);
    }

    private static <S, C> Result<S, C> reject(State<S, C> previous, Steps<S, C> steps) {
        if (previous != null && previous.valid()) {
            return new Result<>(previous, false);
        }
        State<S, C> locked = previous == null
                ? new State<>(null, steps.emptyConfig(), false, false)
                : new State<>(previous.store(), previous.config(), previous.cleanupPending(), false);
        return new Result<>(locked, false);
    }
}
