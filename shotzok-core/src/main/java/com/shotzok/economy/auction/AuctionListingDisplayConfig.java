package com.shotzok.economy.auction;

import java.util.List;
import java.util.Objects;

public record AuctionListingDisplayConfig(
        String priceLine,
        String sellerLine,
        String timeLeftLine,
        String worthLine,
        String unknownSeller,
        AuctionWorthUnavailablePolicy unavailableWorthPolicy,
        String unavailableWorthText,
        long countdownRefreshTicks,
        String timeSeparator,
        String daySuffix,
        String hourSuffix,
        String minuteSuffix,
        String secondSuffix
) {
    public AuctionListingDisplayConfig {
        List<String> displayText = List.of(
                priceLine, sellerLine, timeLeftLine, worthLine, unknownSeller,
                unavailableWorthText, timeSeparator, daySuffix, hourSuffix,
                minuteSuffix, secondSuffix);
        for (String value : displayText) {
            Objects.requireNonNull(value, "listing display value");
            if (value.length() > 512) {
                throw new IllegalArgumentException("Auction listing display text is too long.");
            }
        }
        Objects.requireNonNull(unavailableWorthPolicy, "unavailableWorthPolicy");
        if ((!priceLine.isBlank() && !priceLine.contains("%price%"))
                || (!sellerLine.isBlank() && !sellerLine.contains("%seller%"))
                || (!timeLeftLine.isBlank() && !timeLeftLine.contains("%time_left%"))
                || (!worthLine.isBlank() && !worthLine.contains("%worth%"))
                || displayText.stream().anyMatch(value -> value.contains("~"))
                || unknownSeller.isBlank()
                || unavailableWorthText.isBlank()
                || timeSeparator.isEmpty()
                || daySuffix.isEmpty()
                || hourSuffix.isEmpty()
                || minuteSuffix.isEmpty()
                || secondSuffix.isEmpty()
                || countdownRefreshTicks < 20L
                || countdownRefreshTicks > 1200L) {
            throw new IllegalArgumentException("Invalid Auction listing display configuration.");
        }
    }
}
