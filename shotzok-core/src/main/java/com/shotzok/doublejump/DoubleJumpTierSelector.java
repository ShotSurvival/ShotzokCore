package com.shotzok.doublejump;

import java.util.List;
import java.util.function.Predicate;

final class DoubleJumpTierSelector {
    private DoubleJumpTierSelector() {
    }

    static DoubleJumpTier select(List<DoubleJumpTier> tiers, Predicate<String> hasPermission) {
        for (DoubleJumpTier tier : tiers) {
            if (tier.permission().isBlank() || hasPermission.test(tier.permission())) {
                return tier;
            }
        }
        return null;
    }
}
