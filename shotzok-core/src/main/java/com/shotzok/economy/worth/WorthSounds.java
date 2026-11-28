package com.shotzok.economy.worth;

import com.shotzok.core.sound.ConfiguredSound;
import java.util.Objects;

/** Independently configurable sound cues for the read-only Worth browser. */
record WorthSounds(
        ConfiguredSound open,
        ConfiguredSound navigate,
        ConfiguredSound pageNext,
        ConfiguredSound pagePrevious,
        ConfiguredSound filter,
        ConfiguredSound sort,
        ConfiguredSound refresh,
        ConfiguredSound back,
        ConfiguredSound search,
        ConfiguredSound success,
        ConfiguredSound failure
) {
    WorthSounds {
        Objects.requireNonNull(open, "open");
        Objects.requireNonNull(navigate, "navigate");
        Objects.requireNonNull(pageNext, "pageNext");
        Objects.requireNonNull(pagePrevious, "pagePrevious");
        Objects.requireNonNull(filter, "filter");
        Objects.requireNonNull(sort, "sort");
        Objects.requireNonNull(refresh, "refresh");
        Objects.requireNonNull(back, "back");
        Objects.requireNonNull(search, "search");
        Objects.requireNonNull(success, "success");
        Objects.requireNonNull(failure, "failure");
    }
}
