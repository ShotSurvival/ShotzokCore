package com.shotzok.core;

import java.util.Objects;
import java.util.random.RandomGenerator;

final class RtpCoordinateSampler {
    private RtpCoordinateSampler() {
    }

    static Coordinate sample(RtpTargetProfile target, RandomGenerator random) {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(random, "random");
        while (true) {
            long x = target.minimumX() + random.nextLong(target.targetSize());
            long z = target.minimumZ() + random.nextLong(target.targetSize());
            long deltaX = x - target.centerX();
            long deltaZ = z - target.centerZ();
            long minimum = target.minimumDistanceFromCenter();
            if (deltaX * deltaX + deltaZ * deltaZ >= minimum * minimum) {
                return new Coordinate(Math.toIntExact(x), Math.toIntExact(z));
            }
        }
    }

    record Coordinate(int x, int z) {
    }
}
