package com.shotzok.challenges.sell;

import com.shotzok.economy.money.MoneyAmount;
import java.math.BigInteger;
import java.util.Objects;

public record SellChallengeProgressView(
        SellChallengeDefinition definition,
        long earnedCents,
        long claimedRuns,
        boolean pinned,
        boolean claimPending
) {
    public SellChallengeProgressView {
        Objects.requireNonNull(definition, "definition");
        if (earnedCents < 0L || claimedRuns < 0L
                || claimedRuns > earnedCents / definition.target().cents()) {
            throw new IllegalArgumentException(
                    "Invalid persisted Challenge progress.");
        }
    }

    public boolean ready() {
        return earnedCents / definition.target().cents() > claimedRuns;
    }

    public MoneyAmount displayedProgress() {
        long credited = Math.subtractExact(
                earnedCents,
                Math.multiplyExact(
                        claimedRuns,
                        definition.target().cents()));
        return MoneyAmount.ofCents(Math.min(
                credited,
                definition.target().cents()));
    }

    public MoneyAmount remaining() {
        return definition.target().minus(displayedProgress());
    }

    public int percent() {
        if (ready()) {
            return 100;
        }
        return BigInteger.valueOf(displayedProgress().cents())
                .multiply(BigInteger.valueOf(100L))
                .divide(BigInteger.valueOf(definition.target().cents()))
                .intValueExact();
    }
}
