package com.shotzok.economy.sell;

import com.shotzok.core.sound.ConfiguredSound;
import java.util.Objects;

/** Independently configurable cues for the read-only Sell History browser. */
public record SellHistorySounds(
        ConfiguredSound open,
        ConfiguredSound navigate,
        ConfiguredSound pageNext,
        ConfiguredSound pagePrevious,
        ConfiguredSound refresh,
        ConfiguredSound back
) {
    public SellHistorySounds {
        Objects.requireNonNull(open, "open");
        Objects.requireNonNull(navigate, "navigate");
        Objects.requireNonNull(pageNext, "pageNext");
        Objects.requireNonNull(pagePrevious, "pagePrevious");
        Objects.requireNonNull(refresh, "refresh");
        Objects.requireNonNull(back, "back");
    }
}
