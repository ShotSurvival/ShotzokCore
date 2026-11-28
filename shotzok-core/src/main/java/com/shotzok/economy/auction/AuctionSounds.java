package com.shotzok.economy.auction;

import com.shotzok.core.sound.ConfiguredSound;
import java.util.Objects;

/**
 * Independently configurable sound cues for Auction House interactions.
 *
 * <p>{@code navigate} used to be every one of them: turning a page forward,
 * turning it back, opening a listing, previewing a shulker, switching a filter
 * and leaving the screen entirely all played the same click. Paging forward
 * and paging back sounded identical, so the menu gave no clue which way you
 * had just gone.
 *
 * <p>The five cues below split that up. Each one falls back to
 * {@code navigate} when the owner has not configured it, so a config written
 * before they existed keeps behaving exactly as it did.
 */
public record AuctionSounds(
        ConfiguredSound open,
        ConfiguredSound navigate,
        /** Turning a page forward. */
        ConfiguredSound pageNext,
        /** Turning a page back. */
        ConfiguredSound pagePrevious,
        /** Leaving a screen: back to Browse, or out to the main menu. */
        ConfiguredSound back,
        /** Opening a listing or its shulker preview. */
        ConfiguredSound select,
        /** Switching which listings are shown. */
        ConfiguredSound filter,
        ConfiguredSound refresh,
        ConfiguredSound search,
        ConfiguredSound confirm,
        ConfiguredSound cancel,
        ConfiguredSound purchase,
        ConfiguredSound claim,
        ConfiguredSound success,
        ConfiguredSound failure
) {
    public AuctionSounds {
        Objects.requireNonNull(open, "open");
        Objects.requireNonNull(navigate, "navigate");
        Objects.requireNonNull(pageNext, "pageNext");
        Objects.requireNonNull(pagePrevious, "pagePrevious");
        Objects.requireNonNull(back, "back");
        Objects.requireNonNull(select, "select");
        Objects.requireNonNull(filter, "filter");
        Objects.requireNonNull(refresh, "refresh");
        Objects.requireNonNull(search, "search");
        Objects.requireNonNull(confirm, "confirm");
        Objects.requireNonNull(cancel, "cancel");
        Objects.requireNonNull(purchase, "purchase");
        Objects.requireNonNull(claim, "claim");
        Objects.requireNonNull(success, "success");
        Objects.requireNonNull(failure, "failure");
    }
}
