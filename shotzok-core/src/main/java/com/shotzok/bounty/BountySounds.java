package com.shotzok.bounty;

import com.shotzok.core.sound.ConfiguredSound;
import java.util.Objects;

/**
 * Bounty sound cues. Each is individually switchable, and opening the browser is silent by
 * default so the public GUI stays unobtrusive.
 */
public record BountySounds(
        ConfiguredSound open,
        ConfiguredSound navigate,
        ConfiguredSound pageNext,
        ConfiguredSound pagePrevious,
        ConfiguredSound select,
        ConfiguredSound filter,
        ConfiguredSound refresh,
        ConfiguredSound search,
        ConfiguredSound confirm,
        ConfiguredSound cancel,
        ConfiguredSound success,
        ConfiguredSound failure,
        ConfiguredSound payout
) {
    public BountySounds {
        Objects.requireNonNull(open, "open");
        Objects.requireNonNull(navigate, "navigate");
        Objects.requireNonNull(pageNext, "pageNext");
        Objects.requireNonNull(pagePrevious, "pagePrevious");
        Objects.requireNonNull(select, "select");
        Objects.requireNonNull(filter, "filter");
        Objects.requireNonNull(refresh, "refresh");
        Objects.requireNonNull(search, "search");
        Objects.requireNonNull(confirm, "confirm");
        Objects.requireNonNull(cancel, "cancel");
        Objects.requireNonNull(success, "success");
        Objects.requireNonNull(failure, "failure");
        Objects.requireNonNull(payout, "payout");
    }
}
