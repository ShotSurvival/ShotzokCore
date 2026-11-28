package com.shotzok.updatebook;

import java.time.Instant;
import java.util.Objects;

/**
 * Every join-time decision of the update book, with no Paper dependency.
 *
 * <p>The module evaluates this once when the player joins and again when the
 * delayed task fires, because a reload, a world change or an event join can
 * happen in between.
 */
public final class UpdateBookPolicy {
    private UpdateBookPolicy() {
    }

    public enum Decision {
        /** Open the book (or its Bedrock chat fallback) and then record the edition as read. */
        SHOW,
        SKIP_DISABLED,
        SKIP_NO_PAGES,
        SKIP_OUTSIDE_WINDOW,
        /**
         * A brand-new player while {@code show-to-first-join} is false. In
         * ONCE_PER_EDITION mode the edition is recorded as read immediately:
         * update notes are not news to someone who has never played.
         */
        SKIP_FIRST_JOIN,
        SKIP_ALREADY_SEEN,
        /**
         * The player is in, or still owned by, a managed event. Nothing is
         * recorded, so the next ordinary join shows the book.
         */
        SKIP_IN_EVENT
    }

    public enum Presentation {
        BOOK,
        CHAT
    }

    /** What the module knows about the joining player. {@code seenEdition} may be null. */
    public record JoinFacts(boolean firstJoin, String seenEdition, boolean inEvent) {
    }

    public static Decision onJoin(UpdateBookSettings settings, Instant now, JoinFacts facts) {
        Objects.requireNonNull(settings, "settings");
        Objects.requireNonNull(now, "now");
        Objects.requireNonNull(facts, "facts");
        if (!settings.enabled()) {
            return Decision.SKIP_DISABLED;
        }
        if (!settings.hasPages()) {
            return Decision.SKIP_NO_PAGES;
        }
        if (!withinWindow(settings, now)) {
            return Decision.SKIP_OUTSIDE_WINDOW;
        }
        if (facts.firstJoin() && !settings.showToFirstJoin()) {
            return Decision.SKIP_FIRST_JOIN;
        }
        if (settings.showMode() == UpdateBookSettings.ShowMode.ONCE_PER_EDITION
                && settings.edition().equals(facts.seenEdition())) {
            return Decision.SKIP_ALREADY_SEEN;
        }
        if (facts.inEvent()) {
            return Decision.SKIP_IN_EVENT;
        }
        return Decision.SHOW;
    }

    /** Whether a skipped join still records the current edition as read. */
    public static boolean recordsSeenWithoutShowing(
            UpdateBookSettings settings,
            Decision decision
    ) {
        return decision == Decision.SKIP_FIRST_JOIN
                && settings.showMode() == UpdateBookSettings.ShowMode.ONCE_PER_EDITION;
    }

    /** {@code active-from} is inclusive and {@code active-until} exclusive; null is open-ended. */
    public static boolean withinWindow(UpdateBookSettings settings, Instant now) {
        Instant from = settings.activeFrom();
        Instant until = settings.activeUntil();
        return (from == null || !now.isBefore(from))
                && (until == null || now.isBefore(until));
    }

    /**
     * Bedrock clients get chat unless the owner explicitly chose the book.
     * {@code bedrock} must come from the shared client-support rule
     * ({@code ShotzokCorePlugin#isBedrockClient}), never a local probe.
     */
    public static Presentation presentation(UpdateBookSettings settings, boolean bedrock) {
        return bedrock && settings.bedrockFallback() == UpdateBookSettings.BedrockFallback.CHAT
                ? Presentation.CHAT
                : Presentation.BOOK;
    }
}
