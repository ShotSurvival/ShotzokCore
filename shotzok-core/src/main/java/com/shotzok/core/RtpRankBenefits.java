package com.shotzok.core;

/** Shared by command and portal requests; ranked players retain the configured profile cooldown. */
record RtpRankBenefits(String permission, int ordinaryCooldownSeconds) {
    static final RtpRankBenefits DEFAULTS = new RtpRankBenefits(
            "shotzokcore.keyshop.minute-key", 60);

    RtpRankBenefits {
        if (permission == null || permission.isBlank() || ordinaryCooldownSeconds < 0
                || ordinaryCooldownSeconds > RtpTargetProfile.MAXIMUM_COOLDOWN_SECONDS) {
            throw new IllegalArgumentException("Invalid RTP rank benefits");
        }
    }

    int resolve(int configured, boolean ranked) {
        // A rank perk never makes the cooldown longer than the non-rank one.
        return ranked ? Math.min(configured, ordinaryCooldownSeconds) : ordinaryCooldownSeconds;
    }
}
