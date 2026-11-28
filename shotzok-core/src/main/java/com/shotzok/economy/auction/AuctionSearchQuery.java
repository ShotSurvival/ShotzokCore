package com.shotzok.economy.auction;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

public record AuctionSearchQuery(
        String source,
        List<Constraint> constraints,
        UUID sellerId
) {
    public AuctionSearchQuery {
        source = Objects.requireNonNull(source, "source");
        constraints = List.copyOf(Objects.requireNonNull(constraints, "constraints"));
    }

    public AuctionSearchQuery(String source, List<Constraint> constraints) {
        this(source, constraints, null);
    }

    public boolean matches(AuctionIndexedListing listing) {
        Objects.requireNonNull(listing, "listing");
        if (sellerId != null && !sellerId.equals(listing.sellerId())) {
            return false;
        }
        if (constraints.stream().allMatch(constraint -> constraint.matches(listing))) {
            return true;
        }
        return listing.containedItems().stream().anyMatch(contained ->
                constraints.stream().allMatch(constraint ->
                        constraint.matches(listing) || constraint.matches(contained)));
    }

    public sealed interface Constraint
            permits MaterialConstraint, CategoryConstraint, EnchantmentConstraint,
            QuantityConstraint, TextConstraint {
        boolean matches(AuctionSearchTarget target);
    }

    public record MaterialConstraint(String materialKey) implements Constraint {
        public MaterialConstraint {
            Objects.requireNonNull(materialKey, "materialKey");
        }

        @Override
        public boolean matches(AuctionSearchTarget target) {
            return target.materialKey().equals(materialKey);
        }
    }

    public record CategoryConstraint(String category) implements Constraint {
        public CategoryConstraint {
            Objects.requireNonNull(category, "category");
        }

        @Override
        public boolean matches(AuctionSearchTarget target) {
            return target.categories().contains(category);
        }
    }

    public record EnchantmentConstraint(String enchantmentKey, int level)
            implements Constraint {
        public static final int ANY_LEVEL = 0;

        public EnchantmentConstraint {
            Objects.requireNonNull(enchantmentKey, "enchantmentKey");
            if (level < ANY_LEVEL || level > 255) {
                throw new IllegalArgumentException("Enchantment search level is out of range.");
            }
        }

        @Override
        public boolean matches(AuctionSearchTarget target) {
            int actual = target.enchantments().getOrDefault(enchantmentKey, 0);
            return level == ANY_LEVEL ? actual > 0 : actual == level;
        }
    }

    public record QuantityConstraint(int quantity) implements Constraint {
        public QuantityConstraint {
            if (quantity < 1 || quantity > 999) {
                throw new IllegalArgumentException("Auction quantity search is out of range.");
            }
        }

        @Override
        public boolean matches(AuctionSearchTarget target) {
            return target.quantity() == quantity;
        }
    }

    public record TextConstraint(String token) implements Constraint {
        public TextConstraint {
            Objects.requireNonNull(token, "token");
        }

        @Override
        public boolean matches(AuctionSearchTarget target) {
            return target.searchTokens().contains(token);
        }
    }
}
