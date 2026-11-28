package com.shotzok.core;

import java.util.Objects;
import java.util.function.Predicate;
import org.bukkit.Location;

/**
 * One immutable RTP request.
 *
 * <p>{@code generateChunks} is {@code engine.generate-chunks}: when false the
 * search never generates terrain, and a candidate (or destination neighbour)
 * whose chunk was never generated counts as a failed attempt.
 */
record RtpRequestSpec(
        RtpRequestOrigin origin,
        RtpTargetProfile target,
        RtpSafetySnapshot safety,
        int maximumAttempts,
        int timeoutSeconds,
        Predicate<Location> remainsEligible,
        RtpRequestFeedback feedback,
        boolean generateChunks
) {
    RtpRequestSpec {
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(safety, "safety");
        Objects.requireNonNull(remainsEligible, "remainsEligible");
        Objects.requireNonNull(feedback, "feedback");
        if (maximumAttempts < 1 || maximumAttempts > 512
                || timeoutSeconds < 1 || timeoutSeconds > 300) {
            throw new IllegalArgumentException("Invalid RTP request limits.");
        }
    }

    /** A request that generates missing chunks, the historical behaviour. */
    RtpRequestSpec(
            RtpRequestOrigin origin,
            RtpTargetProfile target,
            RtpSafetySnapshot safety,
            int maximumAttempts,
            int timeoutSeconds,
            Predicate<Location> remainsEligible,
            RtpRequestFeedback feedback
    ) {
        this(origin, target, safety, maximumAttempts, timeoutSeconds,
                remainsEligible, feedback, true);
    }
}
