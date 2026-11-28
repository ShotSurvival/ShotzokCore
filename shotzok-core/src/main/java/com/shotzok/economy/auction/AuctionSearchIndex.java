package com.shotzok.economy.auction;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

public final class AuctionSearchIndex {
    private final int maximumListings;
    private final AtomicReference<Map<UUID, AuctionIndexedListing>> rows =
            new AtomicReference<>(Map.of());

    public AuctionSearchIndex(int maximumListings) {
        if (maximumListings < 45 || maximumListings > 100_000) {
            throw new IllegalArgumentException("Auction index capacity is invalid.");
        }
        this.maximumListings = maximumListings;
    }

    public void replace(Iterable<AuctionIndexedListing> listings) {
        LinkedHashMap<UUID, AuctionIndexedListing> replacement = new LinkedHashMap<>();
        for (AuctionIndexedListing listing : listings) {
            if (replacement.putIfAbsent(listing.listingId(), listing) != null) {
                throw new IllegalArgumentException("Duplicate listing in auction index.");
            }
            if (replacement.size() > maximumListings) {
                throw new IllegalStateException("Auction index capacity exceeded.");
            }
        }
        rows.set(Map.copyOf(replacement));
    }

    public void upsert(AuctionIndexedListing listing) {
        Objects.requireNonNull(listing, "listing");
        rows.updateAndGet(existing -> {
            if (!existing.containsKey(listing.listingId())
                    && existing.size() >= maximumListings) {
                throw new IllegalStateException("Auction index capacity exceeded.");
            }
            LinkedHashMap<UUID, AuctionIndexedListing> changed = new LinkedHashMap<>(existing);
            changed.put(listing.listingId(), listing);
            return Map.copyOf(changed);
        });
    }

    public void remove(UUID listingId) {
        rows.updateAndGet(existing -> {
            if (!existing.containsKey(listingId)) {
                return existing;
            }
            LinkedHashMap<UUID, AuctionIndexedListing> changed = new LinkedHashMap<>(existing);
            changed.remove(listingId);
            return Map.copyOf(changed);
        });
    }

    public List<AuctionIndexedListing> query(
            AuctionSearchQuery query,
            AuctionListingSort sort
    ) {
        Comparator<AuctionIndexedListing> comparator = switch (sort) {
            case LOWEST_PRICE -> Comparator
                    .comparingLong((AuctionIndexedListing row) -> row.price().cents())
                    .thenComparingLong(AuctionIndexedListing::sequence);
            case HIGHEST_PRICE -> Comparator
                    .comparingLong((AuctionIndexedListing row) -> row.price().cents())
                    .thenComparingLong(AuctionIndexedListing::sequence)
                    .reversed();
            case RECENTLY_LISTED -> Comparator
                    .comparing(AuctionIndexedListing::createdAt)
                    .thenComparingLong(AuctionIndexedListing::sequence)
                    .reversed();
        };
        ArrayList<AuctionIndexedListing> matches = new ArrayList<>();
        for (AuctionIndexedListing listing : rows.get().values()) {
            if (query.matches(listing)) {
                matches.add(listing);
            }
        }
        matches.sort(comparator);
        return List.copyOf(matches);
    }

    public int size() {
        return rows.get().size();
    }
}
