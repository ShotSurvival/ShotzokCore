package com.shotzok.economy.worth;

public enum WorthSort {
    BY_NAME,
    HIGHEST_PRICE,
    LOWEST_PRICE;

    WorthSort next() {
        return switch (this) {
            case BY_NAME -> HIGHEST_PRICE;
            case HIGHEST_PRICE -> LOWEST_PRICE;
            case LOWEST_PRICE -> BY_NAME;
        };
    }
}
