package com.shotzok.economy.bank;

import java.util.*;
import org.bukkit.inventory.ItemStack;

/** Selects only the held stack; unselected physical claims keep their identities. */
record CashDeposit(List<CashToken> inputs, List<CashToken> remainder) {
    static CashDeposit select(ItemStack held, int requested) {
        if (requested < 0) throw new Rejected("deposit-amount");
        if (!CashItems.marked(held)) throw new Rejected("no-cash");
        var claims = CashItems.claims(held);
        if (claims.isEmpty() || !CashItems.validAmount(held, claims.get())) throw new Rejected("invalid-cash");
        List<CashToken> tokens = claims.get();
        if (tokens.stream().map(CashToken::serial).distinct().count() != tokens.size()) throw new Rejected("invalid-cash");
        int available = tokens.stream().mapToInt(CashToken::bills).sum();
        if (requested > available) throw new Rejected("deposit-too-many");
        if (!CashItems.physical(held)) {
            if (requested != 0 && requested != available) throw new Rejected("legacy-deposit");
            return new CashDeposit(tokens, List.of());
        }
        int count = requested == 0 ? tokens.size() : requested;
        return new CashDeposit(List.copyOf(tokens.subList(0, count)), List.copyOf(tokens.subList(count, tokens.size())));
    }

    static final class Rejected extends IllegalArgumentException {
        Rejected(String message) { super(message); }
    }
}
