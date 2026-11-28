package com.shotzok.core;

import java.util.List;
import java.util.Objects;

record RtpConfigurationSnapshot(
        boolean enabled,
        RtpCommandSnapshot command,
        RtpSafetySnapshot safety,
        List<RtpPortalDefinition> portals,
        int maximumAttempts,
        int timeoutSeconds,
        int maximumConcurrentRequests,
        int triggerDebounceSeconds,
        int cooldownBusyTimeoutMillis,
        int cooldownQueueCapacity,
        int cooldownCleanupMinutes,
        boolean generateChunks,
        RtpRankBenefits rankBenefits
) {
    RtpConfigurationSnapshot(
        boolean enabled,
        RtpCommandSnapshot command,
        RtpSafetySnapshot safety,
        List<RtpPortalDefinition> portals,
        int maximumAttempts,
        int timeoutSeconds,
        int maximumConcurrentRequests,
        int triggerDebounceSeconds,
        int cooldownBusyTimeoutMillis,
        int cooldownQueueCapacity,
        int cooldownCleanupMinutes,
        boolean generateChunks
    ) {
        this(enabled, command, safety, portals, maximumAttempts, timeoutSeconds, maximumConcurrentRequests, triggerDebounceSeconds, cooldownBusyTimeoutMillis, cooldownQueueCapacity, cooldownCleanupMinutes, generateChunks, RtpRankBenefits.DEFAULTS);
    }

    RtpConfigurationSnapshot {
        Objects.requireNonNull(rankBenefits, "rankBenefits");
        Objects.requireNonNull(safety, "safety");
        portals = List.copyOf(Objects.requireNonNull(portals, "portals"));
        if (maximumAttempts < 1 || maximumAttempts > 512
                || timeoutSeconds < 1 || timeoutSeconds > 300
                || maximumConcurrentRequests < 1 || maximumConcurrentRequests > 1_024
                || triggerDebounceSeconds < 1 || triggerDebounceSeconds > 60
                || cooldownBusyTimeoutMillis < 100 || cooldownBusyTimeoutMillis > 60_000
                || cooldownQueueCapacity < 8 || cooldownQueueCapacity > 10_000
                || cooldownCleanupMinutes < 1 || cooldownCleanupMinutes > 1_440) {
            throw new IllegalArgumentException("Invalid RTP engine configuration.");
        }
    }
}
