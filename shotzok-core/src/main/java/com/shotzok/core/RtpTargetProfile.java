package com.shotzok.core;

import java.util.Objects;

record RtpTargetProfile(
        String id,
        String targetWorld,
        int centerX,
        int centerZ,
        int targetSize,
        int minimumDistanceFromCenter,
        int minimumY,
        int maximumY,
        int warmupSeconds,
        int cooldownSeconds,
        boolean cancelOnDamage
) {
    static final int MAXIMUM_TARGET_SIZE = 60_000_000;
    static final int MAXIMUM_WARMUP_SECONDS = 3_600;
    static final int MAXIMUM_COOLDOWN_SECONDS = 31 * 24 * 60 * 60;

    RtpTargetProfile {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(targetWorld, "targetWorld");
        if (id.isBlank() || id.length() > 64
                || targetWorld.isBlank() || targetWorld.length() > 128
                || targetSize < 1 || targetSize > MAXIMUM_TARGET_SIZE
                || minimumDistanceFromCenter < 0
                || minimumDistanceFromCenter > targetSize / 2
                || minimumY > maximumY
                || warmupSeconds < 0 || warmupSeconds > MAXIMUM_WARMUP_SECONDS
                || cooldownSeconds < 0 || cooldownSeconds > MAXIMUM_COOLDOWN_SECONDS) {
            throw new IllegalArgumentException("Invalid RTP target profile.");
        }
        long minimumX = minimumCoordinate(centerX, targetSize);
        long minimumZ = minimumCoordinate(centerZ, targetSize);
        long maximumXExclusive = minimumX + targetSize;
        long maximumZExclusive = minimumZ + targetSize;
        if (minimumX < Integer.MIN_VALUE || minimumZ < Integer.MIN_VALUE
                || maximumXExclusive > (long) Integer.MAX_VALUE + 1L
                || maximumZExclusive > (long) Integer.MAX_VALUE + 1L) {
            throw new IllegalArgumentException("RTP target area exceeds integer coordinates.");
        }
    }

    RtpTargetProfile withCooldownSeconds(int seconds) {
        return new RtpTargetProfile(id, targetWorld, centerX, centerZ, targetSize,
                minimumDistanceFromCenter, minimumY, maximumY, warmupSeconds, seconds, cancelOnDamage);
    }

    long minimumX() {
        return minimumCoordinate(centerX, targetSize);
    }

    long minimumZ() {
        return minimumCoordinate(centerZ, targetSize);
    }

    private static long minimumCoordinate(int center, int size) {
        return (long) center - size / 2L;
    }
}
