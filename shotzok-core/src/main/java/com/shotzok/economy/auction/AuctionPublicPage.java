package com.shotzok.economy.auction;

import java.util.List;
import java.util.Map;

/** Read-only, text-only public projection. Escrow bytes and buyer data never leave the auction module. */
public record AuctionPublicPage(int page, int pages, List<Map<String, String>> entries) {
    public AuctionPublicPage { entries = entries.stream().map(Map::copyOf).toList(); }
}
