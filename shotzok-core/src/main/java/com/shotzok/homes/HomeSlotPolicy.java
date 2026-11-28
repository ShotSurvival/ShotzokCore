package com.shotzok.homes;

final class HomeSlotPolicy {
    private HomeSlotPolicy() {
    }

    static boolean isEntitled(int slot, int currentLimit) {
        return slot >= 1 && slot <= currentLimit;
    }

    static boolean isUnlocked(int slot, int currentLimit, boolean hasStoredHome) {
        return slot >= 1 && (isEntitled(slot, currentLimit) || hasStoredHome);
    }
}
