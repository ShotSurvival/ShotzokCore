package com.shotzok.analytics;

import com.shotzok.updatebook.UpdateReview;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** Update-book review statistics per edition, computed from the saved reviews. */
public final class ReviewSummary {
    private ReviewSummary() {
    }

    /**
     * Summarises one edition: the current update-book edition when known,
     * otherwise the edition of the newest review. Returns null when there is
     * neither.
     */
    public static AnalyticsReport.Reviews summarize(
            List<UpdateReview> reviews,
            String currentEdition,
            Instant from,
            Instant to
    ) {
        String edition = currentEdition;
        if (edition == null || edition.isBlank()) {
            edition = reviews.stream()
                    .max(Comparator.comparing(UpdateReview::createdAt))
                    .map(UpdateReview::edition)
                    .orElse(null);
        }
        if (edition == null) {
            return null;
        }
        return forEdition(reviews, edition, from, to);
    }

    public static AnalyticsReport.Reviews forEdition(
            List<UpdateReview> reviews,
            String edition,
            Instant from,
            Instant to
    ) {
        List<Integer> distribution = new ArrayList<>(Collections.nCopies(UpdateReview.MAX_RATING, 0));
        int count = 0;
        int rated = 0;
        long sum = 0L;
        int inPeriod = 0;
        for (UpdateReview review : reviews) {
            if (!review.edition().equals(edition)) {
                continue;
            }
            count++;
            if (!review.createdAt().isBefore(from) && review.createdAt().isBefore(to)) {
                inPeriod++;
            }
            if (review.rated()) {
                rated++;
                sum += review.rating();
                distribution.set(review.rating() - 1, distribution.get(review.rating() - 1) + 1);
            }
        }
        double average = rated == 0 ? Double.NaN : (double) sum / rated;
        return new AnalyticsReport.Reviews(edition, count, rated, average, distribution, inPeriod);
    }
}
