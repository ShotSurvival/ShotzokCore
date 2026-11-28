package com.shotzok.bounty;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * The bounded, immutable RAM read model for active bounties.
 *
 * <p>SQLite stays authoritative. This index exists purely so rendering, searching, sorting
 * and pagination never touch JDBC or YAML on the main thread. It is rebuilt from storage at
 * startup and replaced only after an authoritative committed operation, so it can lag behind
 * but can never lead — every financial mutation revalidates against storage first.</p>
 *
 * <p>{@link #complete()} is the safety-critical property: it is true only when the index is
 * known to list <em>every</em> active bounty. Anything less means a lookup miss proves
 * nothing, so callers must ask storage rather than concluding that no bounty exists.</p>
 */
public final class BountyIndex {
    private final Map<UUID, BountyIndexEntry> entries;
    private final int maximumEntries;
    private final boolean complete;

    private BountyIndex(
            Map<UUID, BountyIndexEntry> entries,
            int maximumEntries,
            boolean complete
    ) {
        this.entries = entries;
        this.maximumEntries = maximumEntries;
        this.complete = complete;
    }

    /**
     * An empty, deliberately incomplete index.
     *
     * <p>Used before the first successful rebuild and after a failed one, so a lookup miss
     * never suppresses a settlement while the true state is unknown.</p>
     */
    public static BountyIndex empty(int maximumEntries) {
        requireBound(maximumEntries);
        return new BountyIndex(Map.of(), maximumEntries, false);
    }

    /**
     * Rebuilds the index from an authoritative storage read, keeping the largest bounties.
     *
     * @param source  active aggregates read from storage. Read one row beyond
     *     {@code maximumEntries} so overflow is detectable rather than invisible.
     * @param maximumEntries the configured RAM bound
     */
    public static BountyIndex rebuild(List<BountyIndexEntry> source, int maximumEntries) {
        requireBound(maximumEntries);
        Objects.requireNonNull(source, "source");
        List<BountyIndexEntry> ordered = new ArrayList<>(source);
        ordered.sort(Comparator
                .comparing(BountyIndexEntry::total).reversed()
                .thenComparing(BountyIndexEntry::normalizedName));
        boolean complete = ordered.size() <= maximumEntries;
        Map<UUID, BountyIndexEntry> mapped = new LinkedHashMap<>();
        for (BountyIndexEntry entry : ordered) {
            if (mapped.size() >= maximumEntries) {
                break;
            }
            mapped.put(entry.targetId(), entry);
        }
        return new BountyIndex(Map.copyOf(mapped), maximumEntries, complete);
    }

    /**
     * Returns a new index carrying {@code entry}.
     *
     * <p>An update to a target already indexed always applies. A new target is admitted only
     * while the bound has room; once full the index stops being complete, so storage is
     * consulted again rather than a miss being trusted.</p>
     */
    public BountyIndex with(BountyIndexEntry entry) {
        Objects.requireNonNull(entry, "entry");
        if (!entries.containsKey(entry.targetId()) && entries.size() >= maximumEntries) {
            return new BountyIndex(entries, maximumEntries, false);
        }
        Map<UUID, BountyIndexEntry> updated = new LinkedHashMap<>(entries);
        updated.put(entry.targetId(), entry);
        return new BountyIndex(Map.copyOf(updated), maximumEntries, complete);
    }

    /** Returns a new index without {@code targetId}, used after a settled payout. */
    public BountyIndex without(UUID targetId) {
        Objects.requireNonNull(targetId, "targetId");
        if (!entries.containsKey(targetId)) {
            return this;
        }
        Map<UUID, BountyIndexEntry> updated = new LinkedHashMap<>(entries);
        updated.remove(targetId);
        return new BountyIndex(Map.copyOf(updated), maximumEntries, complete);
    }

    /** Returns a new index with every name refreshed from the supplied resolver. */
    public BountyIndex withNames(java.util.function.Function<UUID, String> resolver) {
        Objects.requireNonNull(resolver, "resolver");
        Map<UUID, BountyIndexEntry> updated = new LinkedHashMap<>();
        for (BountyIndexEntry entry : entries.values()) {
            String name = resolver.apply(entry.targetId());
            updated.put(entry.targetId(), name == null || name.equals(entry.name())
                    ? entry
                    : new BountyIndexEntry(
                            entry.targetId(), name, entry.total(), entry.updatedAtMillis()));
        }
        return new BountyIndex(Map.copyOf(updated), maximumEntries, complete);
    }

    public BountyIndexEntry find(UUID targetId) {
        return entries.get(targetId);
    }

    public int size() {
        return entries.size();
    }

    /**
     * True only when this index lists every active bounty.
     *
     * <p>When false, a lookup miss is not evidence that a target has no bounty.</p>
     */
    public boolean complete() {
        return complete;
    }

    public int maximumEntries() {
        return maximumEntries;
    }

    /** Case-insensitive name search plus ordering, performed entirely in RAM. */
    public List<BountyIndexEntry> view(String query, BountySort sort) {
        Objects.requireNonNull(sort, "sort");
        String normalized = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
        List<BountyIndexEntry> matched = new ArrayList<>();
        for (BountyIndexEntry entry : entries.values()) {
            if (normalized.isEmpty() || entry.normalizedName().contains(normalized)) {
                matched.add(entry);
            }
        }
        matched.sort(comparator(sort));
        return List.copyOf(matched);
    }

    private static Comparator<BountyIndexEntry> comparator(BountySort sort) {
        Comparator<BountyIndexEntry> byName =
                Comparator.comparing(BountyIndexEntry::normalizedName);
        return switch (sort) {
            case HIGHEST_BOUNTY -> Comparator
                    .comparing(BountyIndexEntry::total).reversed()
                    .thenComparing(byName);
            case LOWEST_BOUNTY -> Comparator
                    .comparing(BountyIndexEntry::total)
                    .thenComparing(byName);
            case RECENTLY_ADDED -> Comparator
                    .comparingLong(BountyIndexEntry::updatedAtMillis).reversed()
                    .thenComparing(byName);
            case BY_NAME -> byName;
        };
    }

    private static void requireBound(int maximumEntries) {
        if (maximumEntries < 1 || maximumEntries > BountyLimits.HARD_INDEX_CEILING) {
            throw new IllegalArgumentException("The bounty index bound is invalid.");
        }
    }
}
