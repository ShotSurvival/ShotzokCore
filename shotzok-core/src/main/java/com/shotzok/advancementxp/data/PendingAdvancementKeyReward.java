package com.shotzok.advancementxp.data;

/** A durable ambiguity hold; it is never replayed automatically. */
public record PendingAdvancementKeyReward(String advancement, long keys) {
    public PendingAdvancementKeyReward {
        advancement = advancement == null ? "" : advancement.trim();
        if (advancement.isBlank() || advancement.length() > 256 || keys <= 0L) {
            throw new IllegalArgumentException("Invalid pending Advancement Key reward.");
        }
    }
}
