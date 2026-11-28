package com.shotzok.bounty;

import java.util.Objects;

/**
 * The complete browsing state of one viewer.
 *
 * <p>It is immutable so a cancelled search or a cancelled Add flow can restore the exact
 * query, sort and page the viewer left behind.</p>
 */
public record BountyBrowseContext(String query, BountySort sort, int page) {
    public BountyBrowseContext {
        Objects.requireNonNull(query, "query");
        Objects.requireNonNull(sort, "sort");
        if (page < 0) {
            throw new IllegalArgumentException("Bounty page cannot be negative.");
        }
    }

    public static BountyBrowseContext initial(BountySort sort) {
        return new BountyBrowseContext("", sort, 0);
    }

    public BountyBrowseContext withPage(int value) {
        return new BountyBrowseContext(query, sort, Math.max(0, value));
    }

    public BountyBrowseContext withSort(BountySort value) {
        return new BountyBrowseContext(query, value, 0);
    }

    public BountyBrowseContext withQuery(String value) {
        return new BountyBrowseContext(value, sort, 0);
    }
}
