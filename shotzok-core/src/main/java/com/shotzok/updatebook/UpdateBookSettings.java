package com.shotzok.updatebook;

import com.shotzok.core.message.ConfiguredMessage;
import com.shotzok.core.message.ConfiguredMessageAdapter;
import com.shotzok.core.message.MessageDelivery;
import com.shotzok.core.sound.ConfiguredSound;
import com.shotzok.core.sound.ConfiguredSoundAdapter;
import com.shotzok.core.text.ConfigText;
import java.io.IOException;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * The validated, immutable content of {@code update-book.yml}.
 *
 * <p>{@link #decode} is the only way to build one from owner YAML. It rejects
 * the whole candidate on the first problem, so a typo in the notes never
 * replaces a working book on {@code /whatsnew reload}.
 */
public record UpdateBookSettings(
        boolean enabled,
        String edition,
        ShowMode showMode,
        boolean showToFirstJoin,
        long delayTicks,
        ZoneId zone,
        Instant activeFrom,
        Instant activeUntil,
        BedrockFallback bedrockFallback,
        String bedrockHeader,
        String bedrockPageSeparator,
        String bedrockFooter,
        List<String> bedrockLines,
        Map<String, ConfiguredMessage> messages,
        ConfiguredSound openSound,
        String title,
        String author,
        List<List<String>> pages,
        UpdateReviewSettings reviews
) {
    public static final int MAX_PAGES = 100;
    /** Visible characters per page; a book page shows far less, this only stops runaway text. */
    public static final int MAX_PAGE_VISIBLE_CHARACTERS = 1_024;
    /** Raw configured characters per page, including MiniMessage tags and click targets. */
    public static final int MAX_PAGE_RAW_CHARACTERS = 8_192;
    /** The vanilla written-book title limit. */
    public static final int MAX_TITLE_CHARACTERS = 32;
    public static final int MAX_AUTHOR_CHARACTERS = 64;
    public static final int MAX_BEDROCK_LINES = 100;
    public static final long MAX_DELAY_TICKS = 1_200L;
    public static final List<String> MESSAGE_KEYS = List.of(
            "no-permission",
            "player-only",
            "disabled",
            "no-book",
            "reopened",
            "usage",
            "reloaded",
            "reload-failed",
            "review-prompt",
            "review-submitted",
            "review-too-short",
            "review-too-long",
            "review-already",
            "review-cooldown",
            "review-disabled",
            "review-busy",
            "review-cancelled",
            "review-timed-out",
            "review-save-failed",
            "reviews-header",
            "reviews-entry",
            "reviews-empty");

    /**
     * Messages that are not in the shipped update-book.yml. An owner value under
     * {@code messages.<key>} wins; otherwise these code defaults are used.
     */
    public static final Map<String, String> CODE_DEFAULT_MESSAGES = Map.of(
            "review-muted", "&cYou cannot write a review while you are muted.",
            "review-blocked-link", "&cReviews cannot contain links or Discord invites.",
            "review-blocked-word", "&cYour review contains a word that is not allowed here.");

    private static final Pattern EDITION =Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");
    private static final Pattern DATE_ONLY = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    private static final ConfiguredMessage SILENT =
            new ConfiguredMessage("", MessageDelivery.DISABLED);

    public enum ShowMode {
        ONCE_PER_EDITION,
        EVERY_JOIN
    }

    public enum BedrockFallback {
        CHAT,
        BOOK
    }

    public UpdateBookSettings {
        Objects.requireNonNull(edition, "edition");
        Objects.requireNonNull(showMode, "showMode");
        Objects.requireNonNull(zone, "zone");
        Objects.requireNonNull(bedrockFallback, "bedrockFallback");
        bedrockHeader = Objects.requireNonNullElse(bedrockHeader, "");
        bedrockPageSeparator = Objects.requireNonNullElse(bedrockPageSeparator, "");
        bedrockFooter = Objects.requireNonNullElse(bedrockFooter, "");
        bedrockLines = List.copyOf(bedrockLines);
        messages = Map.copyOf(messages);
        title = Objects.requireNonNullElse(title, "");
        author = Objects.requireNonNullElse(author, "");
        pages = pages.stream().map(List::copyOf).toList();
        reviews = Objects.requireNonNullElse(reviews, UpdateReviewSettings.DEFAULTS);
    }

    /** A book without explicit review settings uses {@link UpdateReviewSettings#DEFAULTS}. */
    public UpdateBookSettings(
            boolean enabled,
            String edition,
            ShowMode showMode,
            boolean showToFirstJoin,
            long delayTicks,
            ZoneId zone,
            Instant activeFrom,
            Instant activeUntil,
            BedrockFallback bedrockFallback,
            String bedrockHeader,
            String bedrockPageSeparator,
            String bedrockFooter,
            List<String> bedrockLines,
            Map<String, ConfiguredMessage> messages,
            ConfiguredSound openSound,
            String title,
            String author,
            List<List<String>> pages
    ) {
        this(enabled, edition, showMode, showToFirstJoin, delayTicks, zone, activeFrom,
                activeUntil, bedrockFallback, bedrockHeader, bedrockPageSeparator, bedrockFooter,
                bedrockLines, messages, openSound, title, author, pages,
                UpdateReviewSettings.DEFAULTS);
    }

    public ConfiguredMessage message(String key) {
        return messages.getOrDefault(key, SILENT);
    }

    public boolean hasPages() {
        return !pages.isEmpty();
    }

    /** Strict decoder used by the owner-config lifecycle. It never mutates the candidate. */
    public static UpdateBookSettings decode(YamlConfiguration candidate) throws IOException {
        Objects.requireNonNull(candidate, "candidate");
        boolean enabled = requiredBoolean(candidate, "enabled");
        String edition = requiredText(candidate, "edition").trim();
        if (!EDITION.matcher(edition).matches()) {
            throw new IOException("update-book.yml edition must be 1-64 letters, digits, "
                    + "dots, dashes or underscores, starting with a letter or digit: '"
                    + edition + "'.");
        }
        ShowMode showMode = requiredEnum(candidate, "show-mode", ShowMode.class);
        boolean showToFirstJoin = candidate.contains("show-to-first-join")
                && requiredBoolean(candidate, "show-to-first-join");
        long delayTicks = boundedInteger(candidate, "delay-ticks", 0L, MAX_DELAY_TICKS, 40L);

        ZoneId zone = zone(candidate);
        Instant activeFrom = windowEdge(candidate, "schedule.active-from", zone, false);
        Instant activeUntil = windowEdge(candidate, "schedule.active-until", zone, true);
        if (activeFrom != null && activeUntil != null && !activeFrom.isBefore(activeUntil)) {
            throw new IOException("update-book.yml schedule.active-from must be before "
                    + "schedule.active-until.");
        }

        BedrockFallback fallback = candidate.contains("bedrock.fallback")
                ? requiredEnum(candidate, "bedrock.fallback", BedrockFallback.class)
                : BedrockFallback.CHAT;
        String header = optionalText(candidate, "bedrock.header");
        String separator = optionalText(candidate, "bedrock.page-separator");
        String footer = optionalText(candidate, "bedrock.footer");
        List<String> bedrockLines = textList(candidate, "bedrock.lines");
        if (bedrockLines.size() > MAX_BEDROCK_LINES) {
            throw new IOException("update-book.yml bedrock.lines has " + bedrockLines.size()
                    + " lines; the maximum is " + MAX_BEDROCK_LINES + ".");
        }

        Map<String, ConfiguredMessage> messages = new LinkedHashMap<>();
        for (String key : MESSAGE_KEYS) {
            String path = "messages." + key;
            if (candidate.contains(path)) {
                messages.put(key, ConfiguredMessageAdapter.read(
                        candidate, path, MessageDelivery.CHAT));
            }
        }
        for (Map.Entry<String, String> codeDefault : CODE_DEFAULT_MESSAGES.entrySet()) {
            String path = "messages." + codeDefault.getKey();
            messages.put(codeDefault.getKey(), candidate.contains(path)
                    ? ConfiguredMessageAdapter.read(candidate, path, MessageDelivery.CHAT)
                    : new ConfiguredMessage(codeDefault.getValue(), MessageDelivery.CHAT));
        }
        ConfiguredSound openSound = candidate.contains("sounds.open")
                ? ConfiguredSoundAdapter.read(candidate, "sounds.open")
                : null;

        if (!candidate.isConfigurationSection("book")) {
            throw new IOException("update-book.yml book must be a mapping with title, "
                    + "author and pages.");
        }
        String title = optionalText(candidate, "book.title");
        if (visibleLength(title) > MAX_TITLE_CHARACTERS) {
            throw new IOException("update-book.yml book.title is longer than "
                    + MAX_TITLE_CHARACTERS + " visible characters.");
        }
        String author = optionalText(candidate, "book.author");
        if (visibleLength(author) > MAX_AUTHOR_CHARACTERS) {
            throw new IOException("update-book.yml book.author is longer than "
                    + MAX_AUTHOR_CHARACTERS + " visible characters.");
        }
        List<List<String>> pages = pages(candidate);
        if (enabled && pages.isEmpty()) {
            throw new IOException("update-book.yml is enabled but book.pages is empty; "
                    + "add at least one page or set enabled: false.");
        }
        return new UpdateBookSettings(
                enabled,
                edition,
                showMode,
                showToFirstJoin,
                delayTicks,
                zone,
                activeFrom,
                activeUntil,
                fallback,
                header,
                separator,
                footer,
                bedrockLines,
                messages,
                openSound,
                title,
                author,
                pages,
                UpdateReviewSettings.decode(candidate));
    }

    private static List<List<String>> pages(ConfigurationSection candidate) throws IOException {
        if (!candidate.contains("book.pages")) {
            return List.of();
        }
        if (!candidate.isList("book.pages")) {
            throw new IOException("update-book.yml book.pages must be a list of pages.");
        }
        List<?> raw = candidate.getList("book.pages", List.of());
        if (raw.size() > MAX_PAGES) {
            throw new IOException("update-book.yml book.pages has " + raw.size()
                    + " pages; a book holds at most " + MAX_PAGES + ".");
        }
        List<List<String>> pages = new ArrayList<>(raw.size());
        for (int index = 0; index < raw.size(); index++) {
            int number = index + 1;
            Object entry = raw.get(index);
            List<String> lines = new ArrayList<>();
            if (entry instanceof String text) {
                lines.add(text);
            } else if (entry instanceof List<?> list) {
                for (Object line : list) {
                    if (!(line instanceof String text)) {
                        throw new IOException("update-book.yml book page " + number
                                + " contains a line that is not quoted text.");
                    }
                    lines.add(text);
                }
            } else {
                throw new IOException("update-book.yml book page " + number
                        + " must be text or a list of text lines.");
            }
            int rawLength = 0;
            int visible = 0;
            for (String line : lines) {
                rawLength += line.length() + 1;
                visible += visibleLength(line) + 1;
            }
            if (rawLength - 1 > MAX_PAGE_RAW_CHARACTERS) {
                throw new IOException("update-book.yml book page " + number + " is longer than "
                        + MAX_PAGE_RAW_CHARACTERS + " characters of configured text.");
            }
            if (visible - 1 > MAX_PAGE_VISIBLE_CHARACTERS) {
                throw new IOException("update-book.yml book page " + number + " has more than "
                        + MAX_PAGE_VISIBLE_CHARACTERS + " visible characters.");
            }
            pages.add(lines);
        }
        return pages;
    }

    private static ZoneId zone(ConfigurationSection candidate) throws IOException {
        if (!candidate.contains("schedule.timezone")) {
            return ZoneId.of("Europe/Brussels");
        }
        String raw = requiredText(candidate, "schedule.timezone").trim();
        try {
            return ZoneId.of(raw);
        } catch (DateTimeException exception) {
            throw new IOException("update-book.yml schedule.timezone is not a known zone: '"
                    + raw + "'.", exception);
        }
    }

    /**
     * Parses one edge of the join window. A date-only {@code active-until}
     * includes that whole day, so the stored instant is the start of the next
     * day and the window end is exclusive.
     */
    static Instant windowEdge(
            ConfigurationSection candidate,
            String path,
            ZoneId zone,
            boolean end
    ) throws IOException {
        if (!candidate.contains(path)) {
            return null;
        }
        Object value = candidate.get(path);
        if (!(value instanceof String text)) {
            throw new IOException("update-book.yml " + path + " must be quoted text such as "
                    + "\"2026-09-27\" or \"2026-09-27T18:00\".");
        }
        String raw = text.trim();
        if (raw.isEmpty()) {
            return null;
        }
        try {
            if (DATE_ONLY.matcher(raw).matches()) {
                LocalDate date = LocalDate.parse(raw);
                return (end ? date.plusDays(1) : date).atStartOfDay(zone).toInstant();
            }
            try {
                return LocalDateTime.parse(raw).atZone(zone).toInstant();
            } catch (DateTimeParseException localFailure) {
                return OffsetDateTime.parse(raw).toInstant();
            }
        } catch (DateTimeException exception) {
            throw new IOException("update-book.yml " + path + " is not a date like "
                    + "\"2026-09-27\" or a date-time like \"2026-09-27T18:00\": '"
                    + raw + "'.", exception);
        }
    }

    static int visibleLength(String configured) {
        return ConfigText.plain(configured == null ? "" : configured).length();
    }

    static boolean requiredBoolean(ConfigurationSection candidate, String path)
            throws IOException {
        if (!candidate.isBoolean(path)) {
            throw new IOException("update-book.yml " + path + " must be true or false.");
        }
        return candidate.getBoolean(path);
    }

    private static String requiredText(ConfigurationSection candidate, String path)
            throws IOException {
        Object value = candidate.get(path);
        if (!(value instanceof String text) || text.isBlank()) {
            throw new IOException("update-book.yml " + path + " must be non-empty quoted text.");
        }
        return text;
    }

    static String optionalText(ConfigurationSection candidate, String path)
            throws IOException {
        if (!candidate.contains(path)) {
            return "";
        }
        Object value = candidate.get(path);
        if (!(value instanceof String text)) {
            throw new IOException("update-book.yml " + path + " must be quoted text.");
        }
        return text;
    }

    private static List<String> textList(ConfigurationSection candidate, String path)
            throws IOException {
        if (!candidate.contains(path)) {
            return List.of();
        }
        if (!candidate.isList(path)) {
            throw new IOException("update-book.yml " + path + " must be a list of text lines.");
        }
        List<String> lines = new ArrayList<>();
        for (Object line : candidate.getList(path, List.of())) {
            if (!(line instanceof String text)) {
                throw new IOException("update-book.yml " + path
                        + " contains a line that is not quoted text.");
            }
            lines.add(text);
        }
        return lines;
    }

    private static <E extends Enum<E>> E requiredEnum(
            ConfigurationSection candidate,
            String path,
            Class<E> type
    ) throws IOException {
        Object value = candidate.get(path);
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Enum.valueOf(type, text.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
                // Reported below with the accepted values.
            }
        }
        List<String> accepted = new ArrayList<>();
        for (E constant : type.getEnumConstants()) {
            accepted.add(constant.name());
        }
        throw new IOException("update-book.yml " + path + " must be one of "
                + String.join(", ", accepted) + ".");
    }

    static long boundedInteger(
            ConfigurationSection candidate,
            String path,
            long minimum,
            long maximum,
            long fallback
    ) throws IOException {
        if (!candidate.contains(path)) {
            return fallback;
        }
        Object value = candidate.get(path);
        if (!(value instanceof Integer || value instanceof Long)) {
            throw new IOException("update-book.yml " + path + " must be a whole number.");
        }
        long number = ((Number) value).longValue();
        if (number < minimum || number > maximum) {
            throw new IOException("update-book.yml " + path + " must be between "
                    + minimum + " and " + maximum + ".");
        }
        return number;
    }
}
