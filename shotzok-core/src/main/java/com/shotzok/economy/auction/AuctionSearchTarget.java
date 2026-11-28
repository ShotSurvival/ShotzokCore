package com.shotzok.economy.auction;

import java.util.Map;
import java.util.Set;

interface AuctionSearchTarget {
    String materialKey();

    int quantity();

    Set<String> searchTokens();

    Set<String> categories();

    Map<String, Integer> enchantments();
}
