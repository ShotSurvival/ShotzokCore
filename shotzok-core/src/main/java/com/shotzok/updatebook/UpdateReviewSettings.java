package com.shotzok.updatebook;

import com.shotzok.core.sound.ConfiguredSound;
import com.shotzok.core.sound.ConfiguredSoundAdapter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.bukkit.configuration.ConfigurationSection;

/**
 * The validated {@code reviews} section of {@code update-book.yml}: whether
 * players may review an edition, the limits, the dialog labels and the texts
 * of the Discord embed.
 *
 * <p>Every key has a code default, so an owner file written before reviews
 * existed decodes unchanged (the loader also merges the shipped section in).
 */
public record UpdateReviewSettings(
        boolean enabled,
        boolean requireBookEnabled,
        boolean askRating,
        int minLength,
        int maxLength,
        int maxPerEdition,
        int cooldownSeconds,
        int chatTimeoutSeconds,
        int listPageSize,
        Dialog dialog,
        DiscordTexts discord,
        ConfiguredSound submittedSound,
        Moderation moderation,
        ListMarks listMarks
) {
    public static final int MAX_TEXT_LENGTH = 1_000;
    /** Paper caps a chat message at 256 characters, whatever {@code max-length} allows. */
    public static final int MAX_CHAT_LENGTH = 256;
    public static final int MAX_BLOCKED_WORDS = 500;
    public static final UpdateReviewSettings DEFAULTS = new UpdateReviewSettings(
            true, true, true, 10, 500, 1, 60, 120, 8,
            Dialog.DEFAULTS, DiscordTexts.DEFAULTS, null, Moderation.DEFAULTS, ListMarks.DEFAULTS);

    public UpdateReviewSettings {
        Objects.requireNonNull(dialog, "dialog");
        Objects.requireNonNull(discord, "discord");
        Objects.requireNonNull(moderation, "moderation");
        Objects.requireNonNull(listMarks, "listMarks");
    }

    /** The longest review the chat prompt can actually receive. */
    public int chatMaxLength() {
        return Math.min(maxLength, MAX_CHAT_LENGTH);
    }

    /**
     * What a review may contain before it is saved (and later posted to Discord). None of
     * these keys are in the shipped update-book.yml; the code defaults apply:
     * {@code reviews.block-links} (true) refuses URLs and Discord invites,
     * {@code reviews.block-muted} (true) refuses players LiteBans reports as muted, and
     * {@code reviews.blocked-words} (empty) refuses reviews containing one of the words.
     */
    public record Moderation(boolean blockLinks, boolean blockMuted, List<String> blockedWords) {
        public static final Moderation DEFAULTS = new Moderation(true, true, List.of());

        public Moderation {
            blockedWords = List.copyOf(blockedWords);
        }
    }

    /**
     * Symbols of {@code /whatsnew reviews}: posted to Discord, waiting, and an unrated review.
     * Keys {@code reviews.list.delivered-mark}, {@code pending-mark}, {@code no-rating}.
     */
    public record ListMarks(String delivered, String pending, String noRating) {
        public static final ListMarks DEFAULTS = new ListMarks("✔", "…", "-");

        public ListMarks {
            delivered = Objects.requireNonNullElse(delivered, "");
            pending = Objects.requireNonNullElse(pending, "");
            noRating = Objects.requireNonNullElse(noRating, "");
        }
    }

    /** Labels of the Paper dialog. Owner text: ampersand or MiniMessage. */
    public record Dialog(
            String title,
            String body,
            String reviewLabel,
            String ratingLabel,
            String submit,
            String cancel
    ) {
        public static final Dialog DEFAULTS = new Dialog(
                "&6Review this update",
                "&7What do you think of update %edition%?",
                "Your review",
                "Rating (1-5 stars)",
                "&aSubmit",
                "&cCancel");
    }

    /**
     * Texts of the Discord embed. Placeholders ({@code %edition%},
     * {@code %player%}, {@code %rating%}) are escaped by the Discord renderer;
     * the template itself is the owner's own Discord markdown.
     * {@code avatarUrl} is an https template with {@code %uuid%} and
     * {@code %player%}, or empty for no thumbnail. {@code colours} holds the
     * RGB colour for ratings 1-5 and key 0 for an unrated review.
     */
    public record DiscordTexts(
            String title,
            String playerLabel,
            String ratingLabel,
            String footer,
            String avatarUrl,
            Map<Integer, Integer> colours,
            String ratingFormat,
            String fallbackTitle
    ) {
        /** {@code reviews.discord.rating-format}: %stars% and %rating% (1-5). */
        public static final String DEFAULT_RATING_FORMAT = "%stars% (%rating%/5)";
        /** {@code reviews.discord.fallback-title}: used when the title renders empty. */
        public static final String DEFAULT_FALLBACK_TITLE = "Update review";
        public static final DiscordTexts DEFAULTS = new DiscordTexts(
                "Update review - %edition%",
                "Player",
                "Rating",
                "ShotSurvival update reviews",
                "https://mc-heads.net/avatar/%uuid%/64",
                Map.of(0, 0x5865F2, 1, 0xE74C3C, 2, 0xE67E22, 3, 0xF1C40F,
                        4, 0x9ACD32, 5, 0x2ECC71));

        public DiscordTexts {
            title = Objects.requireNonNullElse(title, "");
            playerLabel = Objects.requireNonNullElse(playerLabel, "");
            ratingLabel = Objects.requireNonNullElse(ratingLabel, "");
            footer = Objects.requireNonNullElse(footer, "");
            avatarUrl = Objects.requireNonNullElse(avatarUrl, "");
            colours = Map.copyOf(colours);
            ratingFormat = Objects.requireNonNullElse(ratingFormat, DEFAULT_RATING_FORMAT);
            fallbackTitle = Objects.requireNonNullElse(fallbackTitle, DEFAULT_FALLBACK_TITLE);
        }

        public DiscordTexts(String title, String playerLabel, String ratingLabel, String footer,
                            String avatarUrl, Map<Integer, Integer> colours) {
            this(title, playerLabel, ratingLabel, footer, avatarUrl, colours,
                    DEFAULT_RATING_FORMAT, DEFAULT_FALLBACK_TITLE);
        }

        public int colour(int rating) {
            return colours.getOrDefault(rating, colours.getOrDefault(0, 0x5865F2));
        }
    }

    static UpdateReviewSettings decode(ConfigurationSection candidate) throws IOException {
        if (candidate.contains("reviews") && !candidate.isConfigurationSection("reviews")) {
            throw new IOException("update-book.yml reviews must be a mapping.");
        }
        UpdateReviewSettings d = DEFAULTS;
        boolean enabled = bool(candidate, "reviews.enabled", d.enabled());
        boolean requireBook = bool(candidate, "reviews.require-book-enabled", d.requireBookEnabled());
        boolean askRating = bool(candidate, "reviews.ask-rating", d.askRating());
        int minLength = (int) UpdateBookSettings.boundedInteger(
                candidate, "reviews.min-length", 1, MAX_TEXT_LENGTH, d.minLength());
        int maxLength = (int) UpdateBookSettings.boundedInteger(
                candidate, "reviews.max-length", 10, MAX_TEXT_LENGTH, d.maxLength());
        if (minLength > maxLength) {
            throw new IOException("update-book.yml reviews.min-length must not be larger "
                    + "than reviews.max-length.");
        }
        int maxPerEdition = (int) UpdateBookSettings.boundedInteger(
                candidate, "reviews.max-per-edition", 1, 100, d.maxPerEdition());
        int cooldown = (int) UpdateBookSettings.boundedInteger(
                candidate, "reviews.cooldown-seconds", 0, 86_400, d.cooldownSeconds());
        int timeout = (int) UpdateBookSettings.boundedInteger(
                candidate, "reviews.chat-timeout-seconds", 10, 600, d.chatTimeoutSeconds());
        int pageSize = (int) UpdateBookSettings.boundedInteger(
                candidate, "reviews.list-page-size", 1, 20, d.listPageSize());

        Dialog dd = Dialog.DEFAULTS;
        Dialog dialog = new Dialog(
                text(candidate, "reviews.dialog.title", dd.title()),
                text(candidate, "reviews.dialog.body", dd.body()),
                text(candidate, "reviews.dialog.review-label", dd.reviewLabel()),
                text(candidate, "reviews.dialog.rating-label", dd.ratingLabel()),
                text(candidate, "reviews.dialog.submit", dd.submit()),
                text(candidate, "reviews.dialog.cancel", dd.cancel()));

        DiscordTexts dt = DiscordTexts.DEFAULTS;
        String avatar = text(candidate, "reviews.discord.avatar-url", dt.avatarUrl()).trim();
        if (!avatar.isEmpty() && !avatar.startsWith("https://")) {
            throw new IOException("update-book.yml reviews.discord.avatar-url must start with "
                    + "https:// or be \"\" for no picture.");
        }
        String title = text(candidate, "reviews.discord.title", dt.title());
        if (title.isBlank()) {
            throw new IOException("update-book.yml reviews.discord.title must not be empty.");
        }
        Map<Integer, Integer> colours = new HashMap<>(dt.colours());
        colour(candidate, "reviews.discord.colours.no-rating", 0, colours);
        for (int rating = 1; rating <= UpdateReview.MAX_RATING; rating++) {
            colour(candidate, "reviews.discord.colours.rating-" + rating, rating, colours);
        }
        DiscordTexts discord = new DiscordTexts(
                title,
                text(candidate, "reviews.discord.player-label", dt.playerLabel()),
                text(candidate, "reviews.discord.rating-label", dt.ratingLabel()),
                text(candidate, "reviews.discord.footer", dt.footer()),
                avatar,
                colours,
                text(candidate, "reviews.discord.rating-format", dt.ratingFormat()),
                nonBlank(candidate, "reviews.discord.fallback-title", dt.fallbackTitle()));

        Moderation md = Moderation.DEFAULTS;
        Moderation moderation = new Moderation(
                bool(candidate, "reviews.block-links", md.blockLinks()),
                bool(candidate, "reviews.block-muted", md.blockMuted()),
                words(candidate, "reviews.blocked-words"));
        ListMarks lm = ListMarks.DEFAULTS;
        ListMarks marks = new ListMarks(
                text(candidate, "reviews.list.delivered-mark", lm.delivered()),
                text(candidate, "reviews.list.pending-mark", lm.pending()),
                text(candidate, "reviews.list.no-rating", lm.noRating()));

        ConfiguredSound sound = candidate.contains("sounds.review-submitted")
                ? ConfiguredSoundAdapter.read(candidate, "sounds.review-submitted")
                : null;
        return new UpdateReviewSettings(enabled, requireBook, askRating, minLength, maxLength,
                maxPerEdition, cooldown, timeout, pageSize, dialog, discord, sound, moderation, marks);
    }

    private static String nonBlank(ConfigurationSection candidate, String path, String fallback)
            throws IOException {
        String value = text(candidate, path, fallback);
        if (value.isBlank()) {
            throw new IOException("update-book.yml " + path + " must not be empty.");
        }
        return value;
    }

    /** Lower-case, trimmed, non-empty words; absent means none. */
    private static List<String> words(ConfigurationSection candidate, String path) throws IOException {
        if (!candidate.contains(path)) {
            return List.of();
        }
        if (!candidate.isList(path)) {
            throw new IOException("update-book.yml " + path + " must be a list of quoted words.");
        }
        List<String> words = new ArrayList<>();
        for (Object raw : candidate.getList(path, List.of())) {
            if (!(raw instanceof String word) || word.isBlank() || word.length() > 64) {
                throw new IOException("update-book.yml " + path
                        + " must contain quoted words of 1-64 characters.");
            }
            words.add(word.strip().toLowerCase(Locale.ROOT));
        }
        if (words.size() > MAX_BLOCKED_WORDS) {
            throw new IOException("update-book.yml " + path + " has more than "
                    + MAX_BLOCKED_WORDS + " words.");
        }
        return List.copyOf(words);
    }

    private static boolean bool(ConfigurationSection candidate, String path, boolean fallback)
            throws IOException {
        return candidate.contains(path)
                ? UpdateBookSettings.requiredBoolean(candidate, path)
                : fallback;
    }

    private static String text(ConfigurationSection candidate, String path, String fallback)
            throws IOException {
        return candidate.contains(path)
                ? UpdateBookSettings.optionalText(candidate, path)
                : fallback;
    }

    private static void colour(
            ConfigurationSection candidate,
            String path,
            int rating,
            Map<Integer, Integer> colours
    ) throws IOException {
        if (!candidate.contains(path)) {
            return;
        }
        Object value = candidate.get(path);
        if (!(value instanceof String text) || !text.matches("#[0-9A-Fa-f]{6}")) {
            throw new IOException("update-book.yml " + path
                    + " must be a quoted colour like \"#2ECC71\".");
        }
        colours.put(rating, Integer.parseInt(text.substring(1), 16));
    }
}
