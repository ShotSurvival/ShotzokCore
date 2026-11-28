package com.shotzok.economy.auction;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

public final class AuctionSearchParser {
    private static final Pattern SAFE_TOKEN = Pattern.compile("[a-z0-9_:-]{1,48}");
    private final int maximumLength;
    private final int maximumTokens;
    private final Map<String, String> aliases;

    public AuctionSearchParser(int maximumLength, int maximumTokens, Map<String, String> aliases) {
        if (maximumLength < 1 || maximumLength > 256
                || maximumTokens < 1 || maximumTokens > 32) {
            throw new IllegalArgumentException("Auction query bounds are invalid.");
        }
        this.maximumLength = maximumLength;
        this.maximumTokens = maximumTokens;
        this.aliases = Map.copyOf(Objects.requireNonNull(aliases, "aliases"));
    }

    public AuctionSearchQuery parse(String raw) {
        Objects.requireNonNull(raw, "raw");
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        if (normalized.length() > maximumLength) {
            throw new IllegalArgumentException("Auction query is too long.");
        }
        if (normalized.isEmpty()) {
            return new AuctionSearchQuery("", List.of());
        }
        String grammar = normalized.replace(',', ' ').trim();
        if (grammar.isEmpty()) {
            throw new IllegalArgumentException("Auction query contains no searchable tokens.");
        }
        String[] tokens = grammar.split("\\s+");
        if (tokens.length > maximumTokens) {
            throw new IllegalArgumentException("Auction query has too many tokens.");
        }
        List<AuctionSearchQuery.Constraint> constraints = new ArrayList<>();
        for (int index = 0; index < tokens.length; index++) {
            String token = tokens[index];
            if (!SAFE_TOKEN.matcher(token).matches()) {
                throw new IllegalArgumentException("Auction query contains an invalid token.");
            }
            String meaning = aliases.get(token);
            if (meaning == null) {
                if (token.matches("[0-9]{1,3}")) {
                    constraints.add(new AuctionSearchQuery.QuantityConstraint(
                            Integer.parseInt(token)));
                    continue;
                }
                constraints.add(new AuctionSearchQuery.TextConstraint(singular(token)));
                continue;
            }
            if (meaning.startsWith("material:")) {
                constraints.add(new AuctionSearchQuery.MaterialConstraint(
                        meaning.substring("material:".length())));
            } else if (meaning.startsWith("category:")) {
                constraints.add(new AuctionSearchQuery.CategoryConstraint(
                        meaning.substring("category:".length())));
            } else if (meaning.startsWith("enchantment:")) {
                int level = AuctionSearchQuery.EnchantmentConstraint.ANY_LEVEL;
                if (index + 1 < tokens.length && tokens[index + 1].matches("[0-9]{1,3}")) {
                    level = Integer.parseInt(tokens[++index]);
                    if (level < 1) {
                        throw new IllegalArgumentException(
                                "Explicit enchantment levels must be positive.");
                    }
                }
                constraints.add(new AuctionSearchQuery.EnchantmentConstraint(
                        meaning.substring("enchantment:".length()),
                        level));
            } else if (meaning.startsWith("quantity:")) {
                constraints.add(new AuctionSearchQuery.QuantityConstraint(
                        Integer.parseInt(meaning.substring("quantity:".length()))));
            } else {
                throw new IllegalArgumentException("Auction alias has an invalid target.");
            }
        }
        return new AuctionSearchQuery(normalized, constraints);
    }

    static String singular(String token) {
        return token.endsWith("s") && token.length() > 3
                ? token.substring(0, token.length() - 1) : token;
    }
}
