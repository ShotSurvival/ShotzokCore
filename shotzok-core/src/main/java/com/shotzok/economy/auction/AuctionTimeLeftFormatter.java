package com.shotzok.economy.auction;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

final class AuctionTimeLeftFormatter {
    private AuctionTimeLeftFormatter() {
    }

    static String format(
            Instant expiresAt,
            Instant capturedNow,
            AuctionListingDisplayConfig config
    ) {
        Objects.requireNonNull(expiresAt, "expiresAt");
        Objects.requireNonNull(capturedNow, "capturedNow");
        Objects.requireNonNull(config, "config");
        long remaining;
        try {
            remaining = Math.max(0L, Duration.between(capturedNow, expiresAt).getSeconds());
        } catch (ArithmeticException exception) {
            remaining = expiresAt.isAfter(capturedNow) ? Long.MAX_VALUE : 0L;
        }

        long days = remaining / 86_400L;
        long hours = remaining % 86_400L / 3_600L;
        long minutes = remaining % 3_600L / 60L;
        long seconds = remaining % 60L;
        List<String> parts = new ArrayList<>(4);
        if (days > 0L) {
            parts.add(days + config.daySuffix());
        }
        if (days > 0L || hours > 0L) {
            parts.add(hours + config.hourSuffix());
        }
        if (days > 0L || hours > 0L || minutes > 0L) {
            parts.add(minutes + config.minuteSuffix());
        }
        parts.add(seconds + config.secondSuffix());
        return String.join(config.timeSeparator(), parts);
    }
}
