package com.shotzok.economy.worth;

import java.util.Objects;

public record WorthBrowseContext(
        String query,
        WorthCategory category,
        WorthSort sort,
        int page
) {
    public WorthBrowseContext {
        query = Objects.requireNonNull(query, "query");
        Objects.requireNonNull(category, "category");
        Objects.requireNonNull(sort, "sort");
        if (page < 0) {
            throw new IllegalArgumentException("Worth page cannot be negative.");
        }
    }

    WorthBrowseContext withQuery(String value) {
        return new WorthBrowseContext(value == null ? "" : value, category, sort, 0);
    }

    WorthBrowseContext withCategory(WorthCategory value) {
        return new WorthBrowseContext(query, value, sort, 0);
    }

    WorthBrowseContext withSort(WorthSort value) {
        return new WorthBrowseContext(query, category, value, 0);
    }

    WorthBrowseContext withPage(int value) {
        return new WorthBrowseContext(query, category, sort, Math.max(0, value));
    }
}
