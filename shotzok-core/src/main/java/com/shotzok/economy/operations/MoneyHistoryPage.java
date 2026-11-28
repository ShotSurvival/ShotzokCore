package com.shotzok.economy.operations;

import java.util.List;

public record MoneyHistoryPage(int page, int pageSize, boolean hasNext, List<MoneyHistoryEntry> entries) {
    public MoneyHistoryPage {
        entries = List.copyOf(entries);
        if (page < 1 || pageSize < 1 || pageSize > 50 || entries.size() > pageSize) {
            throw new IllegalArgumentException("Invalid Money history page.");
        }
    }
}
