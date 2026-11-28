package com.shotzok.discord;

import com.shotzok.updatebook.UpdateReview;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * Posts saved update reviews to {@code channels.reviews}, oldest first.
 *
 * <p>Reviews come only from the local store, so a review is on disk before it
 * can be posted. Each one is marked delivered only after Discord confirmed
 * the message. The first failure stops this pass; the remaining reviews stay
 * undelivered and the next sync tries again. A review whose marker could not
 * be written is posted again only in theory: the bot's own delivery record
 * for {@code review:<id>} makes the retry a no-op that just repeats the mark.
 */
final class DiscordReviewDelivery {
    /** Reviews posted per sync, so a large backlog cannot flood the channel at once. */
    static final int MAX_PER_SYNC = 10;

    private DiscordReviewDelivery() {
    }

    /**
     * @param pending  undelivered reviews, oldest first
     * @param publish  posts one review and completes with the Discord message id
     * @param mark     records the delivery locally (review id, message id)
     * @return the number of reviews delivered and marked in this pass
     */
    static CompletableFuture<Integer> deliver(
            List<UpdateReview> pending,
            Function<UpdateReview, CompletableFuture<String>> publish,
            BiFunction<String, String, CompletableFuture<Boolean>> mark
    ) {
        CompletableFuture<Integer> sequence = CompletableFuture.completedFuture(0);
        for (UpdateReview review : pending.stream().limit(MAX_PER_SYNC).toList()) {
            sequence = sequence.thenCompose(done -> publish.apply(review)
                    .thenCompose(messageId -> mark.apply(review.id(), messageId))
                    .thenApply(marked -> Boolean.TRUE.equals(marked) ? done + 1 : done));
        }
        return sequence;
    }
}
