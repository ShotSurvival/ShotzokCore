package com.shotzok.updatebook;

import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Every review decision and text rule, with no Paper dependency: who may
 * start a review, how typed text is cleaned and validated, how a chat line
 * carries an optional rating, and how ratings and excerpts are shown.
 */
public final class UpdateReviewPolicy {
    private static final Pattern COLOUR_CODES =
            Pattern.compile("(?i)[&§](?:#[0-9a-f]{6}|[0-9a-fk-orx])");
    /** Control characters other than a newline, and bidirectional overrides. */
    private static final Pattern INVISIBLE =
            Pattern.compile("[\\p{Cntrl}&&[^\\n]]|[\\u200e\\u200f\\u202a-\\u202e\\u2066-\\u2069]");
    private static final Pattern TRAILING_SPACE = Pattern.compile("[ \\t]+\\n");
    private static final Pattern BLANK_RUNS = Pattern.compile("\\n{3,}");
    private static final Pattern CHAT_RATING = Pattern.compile("^([1-5])\\s*:\\s*(.*)$", Pattern.DOTALL);
    /**
     * Links a reader could follow: any scheme URL, "www." hosts, Discord invites (which
     * Discord expands without a scheme) and bare domains on a few unambiguous top-level domains.
     */
    private static final Pattern LINK = Pattern.compile(
            "(?i)[a-z][a-z0-9+.-]*://\\S"
                    + "|\\bwww\\s*\\.\\s*[a-z0-9-]"
                    + "|\\b(?:discord(?:app)?\\s*\\.\\s*(?:gg|com\\s*/\\s*invite|io|me|link))\\b"
                    // Only TLDs that are not also words typed after a missing space ("cool.to").
                    + "|\\b[a-z0-9-]{2,}\\.(?:com|net|org|gg|io|xyz|ru)\\b(?:/\\S*)?");

    private UpdateReviewPolicy() {
    }

    public enum Admission {
        ALLOWED,
        DISABLED,
        NO_PERMISSION,
        ALREADY_REVIEWED,
        /** A previous review of this player is still being saved. */
        BUSY,
        COOLDOWN
    }

    public enum Validation {
        OK,
        TOO_SHORT,
        TOO_LONG
    }

    /** Content rules applied after the length check. */
    public enum Moderation {
        OK,
        /** A URL, a Discord invite or a bare domain while {@code reviews.block-links} is on. */
        LINK,
        /** One of {@code reviews.blocked-words}, as a whole word, case-insensitive. */
        BLOCKED_WORD
    }

    /** What the module knows about the player who wants to review. */
    public record Facts(
            boolean hasPermission,
            int reviewsThisEdition,
            boolean saving,
            long cooldownRemainingSeconds
    ) {
    }

    /** A chat line split into its optional leading rating and the review text. */
    public record ChatInput(int rating, String text) {
    }

    public static Admission admission(UpdateBookSettings settings, Facts facts) {
        Objects.requireNonNull(settings, "settings");
        Objects.requireNonNull(facts, "facts");
        UpdateReviewSettings reviews = settings.reviews();
        if (!reviews.enabled() || reviews.requireBookEnabled() && !settings.enabled()) {
            return Admission.DISABLED;
        }
        if (!facts.hasPermission()) {
            return Admission.NO_PERMISSION;
        }
        if (facts.saving()) {
            return Admission.BUSY;
        }
        if (facts.reviewsThisEdition() >= reviews.maxPerEdition()) {
            return Admission.ALREADY_REVIEWED;
        }
        if (facts.cooldownRemainingSeconds() > 0L) {
            return Admission.COOLDOWN;
        }
        return Admission.ALLOWED;
    }

    /**
     * Removes colour codes, control characters and bidirectional overrides,
     * normalises line breaks, drops trailing spaces and collapses long runs of
     * blank lines. The result is still untrusted text: every place that shows
     * it inserts it literally (in-game) or escapes it (Discord).
     */
    public static String clean(String raw) {
        if (raw == null) {
            return "";
        }
        String text = raw.replace("\r\n", "\n").replace('\r', '\n');
        text = INVISIBLE.matcher(text).replaceAll("");
        text = COLOUR_CODES.matcher(text).replaceAll("");
        text = TRAILING_SPACE.matcher(text).replaceAll("\n");
        text = BLANK_RUNS.matcher(text).replaceAll("\n\n");
        return text.strip();
    }

    /** Length is counted in code points of the cleaned text. */
    public static Validation validate(String cleaned, UpdateReviewSettings settings) {
        int length = length(cleaned);
        if (length < settings.minLength()) {
            return Validation.TOO_SHORT;
        }
        if (length > settings.maxLength()) {
            return Validation.TOO_LONG;
        }
        return Validation.OK;
    }

    public static Moderation moderate(String cleaned, UpdateReviewSettings.Moderation rules) {
        Objects.requireNonNull(rules, "rules");
        String text = cleaned == null ? "" : cleaned;
        if (rules.blockLinks() && LINK.matcher(text).find()) {
            return Moderation.LINK;
        }
        if (!rules.blockedWords().isEmpty()) {
            String lower = text.toLowerCase(Locale.ROOT);
            for (String word : rules.blockedWords()) {
                if (containsWord(lower, word)) {
                    return Moderation.BLOCKED_WORD;
                }
            }
        }
        return Moderation.OK;
    }

    /** {@code word} bounded by non-letters/digits, so "ass" does not match "class". */
    static boolean containsWord(String lowerText, String lowerWord) {
        int from = 0;
        while (true) {
            int at = lowerText.indexOf(lowerWord, from);
            if (at < 0) {
                return false;
            }
            int end = at + lowerWord.length();
            boolean startOk = at == 0 || !Character.isLetterOrDigit(lowerText.codePointBefore(at));
            boolean endOk = end >= lowerText.length() || !Character.isLetterOrDigit(lowerText.codePointAt(end));
            if (startOk && endOk) {
                return true;
            }
            from = at + 1;
        }
    }

    public static int length(String cleaned) {
        return cleaned.codePointCount(0, cleaned.length());
    }

    /**
     * The chat fallback has no rating input. When ratings are asked, a line
     * that starts with a digit 1-5 and a colon ({@code "4: great update"})
     * carries that rating; every other line is an unrated review.
     */
    public static ChatInput parseChat(String line, boolean askRating) {
        String text = line == null ? "" : line.strip();
        if (askRating) {
            Matcher matcher = CHAT_RATING.matcher(text);
            if (matcher.matches()) {
                return new ChatInput(Integer.parseInt(matcher.group(1)), matcher.group(2));
            }
        }
        return new ChatInput(UpdateReview.NO_RATING, text);
    }

    /** Clamps a dialog slider value to 1-5. */
    public static int rating(Float value) {
        if (value == null || value.isNaN()) {
            return UpdateReview.NO_RATING;
        }
        return Math.max(1, Math.min(UpdateReview.MAX_RATING, Math.round(value)));
    }

    /** "★★★★☆" for 4, or {@code none} when the review is unrated. */
    public static String stars(int rating, String none) {
        if (rating <= UpdateReview.NO_RATING) {
            return none;
        }
        int filled = Math.min(UpdateReview.MAX_RATING, rating);
        return "★".repeat(filled) + "☆".repeat(UpdateReview.MAX_RATING - filled);
    }

    /** The first {@code max} characters on one line, with an ellipsis when cut. */
    public static String excerpt(String text, int max) {
        String single = text.replace('\n', ' ');
        if (single.codePointCount(0, single.length()) <= max) {
            return single;
        }
        return single.substring(0, single.offsetByCodePoints(0, max - 1)).stripTrailing() + "…";
    }
}
