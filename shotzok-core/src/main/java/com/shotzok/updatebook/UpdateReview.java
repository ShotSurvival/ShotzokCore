package com.shotzok.updatebook;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One player's review of an update-book edition, exactly as it is stored in
 * {@code data/update-reviews/<id>.yml}.
 *
 * <p>{@code rating} is 1-5, or 0 when no rating was given. {@code text} is
 * already cleaned by {@link UpdateReviewPolicy#clean}; it is still untrusted
 * player text and is escaped wherever it is shown. {@code discordMessageId}
 * is empty until the Discord bot has confirmed the post.
 */
public record UpdateReview(
        String id,
        UUID playerId,
        String playerName,
        String edition,
        int rating,
        String text,
        Instant createdAt,
        boolean delivered,
        String discordMessageId
) {
    public static final int NO_RATING = 0;
    public static final int MAX_RATING = 5;

    public UpdateReview {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(playerId, "playerId");
        playerName = Objects.requireNonNullElse(playerName, "");
        Objects.requireNonNull(edition, "edition");
        if (rating < NO_RATING || rating > MAX_RATING) {
            throw new IllegalArgumentException("rating must be 0-5");
        }
        text = Objects.requireNonNullElse(text, "");
        Objects.requireNonNull(createdAt, "createdAt");
        discordMessageId = Objects.requireNonNullElse(discordMessageId, "");
    }

    public boolean rated() {
        return rating != NO_RATING;
    }

    /** The same review after the bot confirmed it posted {@code messageId}. */
    public UpdateReview deliveredAs(String messageId) {
        return new UpdateReview(id, playerId, playerName, edition, rating, text, createdAt,
                true, messageId);
    }
}
