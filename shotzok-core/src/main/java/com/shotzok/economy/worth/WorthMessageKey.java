package com.shotzok.economy.worth;

enum WorthMessageKey {
    PLAYER_ONLY("player-only"),
    NO_PERMISSION("no-permission"),
    UNAVAILABLE("unavailable"),
    NO_MATCH("no-match"),
    PRICE("price"),
    INVALID_SEARCH("invalid-search");

    private final String path;

    WorthMessageKey(String path) {
        this.path = path;
    }

    String path() {
        return path;
    }
}
