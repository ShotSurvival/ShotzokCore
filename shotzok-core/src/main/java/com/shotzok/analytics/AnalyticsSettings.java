package com.shotzok.analytics;

import com.shotzok.core.message.ConfiguredMessage;
import com.shotzok.core.message.ConfiguredMessageAdapter;
import com.shotzok.core.message.MessageDelivery;
import java.io.IOException;
import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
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
 * The validated, immutable content of {@code analytics.yml}.
 *
 * <p>{@link #decode} rejects the whole candidate on the first problem, so a
 * typo never replaces working settings on {@code /analytics reload}. The owner
 * config loader merges missing keys from the bundled file before decoding, so
 * every key except the owner-managed feature list is required here.
 */
public record AnalyticsSettings(
        boolean enabled,
        ZoneId zone,
        int commandCooldownSeconds,
        boolean excludeVanishedFromOnline,
        int sessionsRetentionDays,
        int aggregatesRetentionDays,
        Schedule daily,
        Schedule weekly,
        Duration catchUp,
        SessionRules sessions,
        int topFeatures,
        int topSellers,
        Format format,
        Map<String, String> periods,
        DiscordTexts discord,
        ChatTexts chat,
        PlayerTexts playerLookup,
        Map<String, ConfiguredMessage> messages,
        boolean featureUsageEnabled,
        FeatureUsageMap features,
        AnalyticsDashboardSettings dashboard
) {
    public static final List<String> PERIOD_KEYS =
            List.of("today", "yesterday", "7d", "30d", "daily", "weekly");
    public static final List<String> MESSAGE_KEYS = List.of(
            "no-permission", "usage", "disabled", "unavailable", "loading", "failed",
            "cooldown", "reloaded", "reload-failed", "player-not-found");
    public static final List<String> REPORT_KINDS = List.of("daily", "weekly", "command");
    public static final int MAX_FIELDS = 25;
    /** Optional title keys, not in the shipped analytics.yml; the code defaults apply. */
    static final String FALLBACK_TITLE = "fallback";
    static final String PLAYER_FALLBACK_TITLE = "player-fallback";
    static final String DEFAULT_FALLBACK_TITLE = "Analytics";
    static final String DEFAULT_PLAYER_FALLBACK_TITLE = "Player analytics";
    public static final int MAX_CHAT_LINES = 30;
    /** A report is sent at least this long after its time even with catch-up-hours 0. */
    public static final Duration MINIMUM_SEND_WINDOW = Duration.ofMinutes(5);

    private static final Pattern TIME = Pattern.compile("\\d{2}:\\d{2}");
    private static final Pattern COLOUR = Pattern.compile("#[0-9A-Fa-f]{6}");
    private static final ConfiguredMessage SILENT = new ConfiguredMessage("", MessageDelivery.DISABLED);

    /** One automatic report. {@code day} is null for the daily report. */
    public record Schedule(boolean enabled, DayOfWeek day, LocalTime time) {
        public Schedule {
            Objects.requireNonNull(time, "time");
        }
    }

    public record Format(
            String currencySymbol,
            DateTimeFormatter date,
            DateTimeFormatter dateTime,
            DateTimeFormatter time,
            String duration,
            String shortDuration,
            String edgeMinutes,
            String edgeHours,
            String bucketFirst,
            String bucketMiddle,
            String bucketLast,
            String unavailable,
            String deltaUp,
            String deltaDown,
            String deltaFlat,
            String deltaNew,
            String deltaNone,
            List<String> sparkline,
            String sparklineNoData
    ) {
        public Format {
            sparkline = List.copyOf(sparkline);
        }
    }

    public record Field(String key, String name, String value, boolean inline) {
    }

    public record DiscordTexts(
            String commandDescription,
            String periodOption,
            String playerOption,
            Map<String, Integer> colours,
            Map<String, String> titles,
            String description,
            String footer,
            String topSellerLine,
            String featureLine,
            String reviewDistributionEntry,
            String sessionBucketEntry,
            String emptyList,
            List<Field> fields
    ) {
        public DiscordTexts {
            colours = Map.copyOf(colours);
            titles = Map.copyOf(titles);
            fields = List.copyOf(fields);
        }

        public int colour(String kind) {
            return colours.getOrDefault(kind, colours.getOrDefault("command", 0x80FF00));
        }

        public String title(String kind) {
            return titles.getOrDefault(kind, titles.getOrDefault("command", "%period%"));
        }

        /** Shown when a report title renders empty ({@code discord.titles.fallback}). */
        public String fallbackTitle() {
            return titles.getOrDefault(FALLBACK_TITLE, DEFAULT_FALLBACK_TITLE);
        }

        /** Shown when a player lookup title renders empty ({@code discord.titles.player-fallback}). */
        public String playerFallbackTitle() {
            return titles.getOrDefault(PLAYER_FALLBACK_TITLE, DEFAULT_PLAYER_FALLBACK_TITLE);
        }
    }

    public record ChatTexts(String featureEntry, List<String> lines) {
        public ChatTexts {
            lines = List.copyOf(lines);
        }
    }

    /** Session length rules: bounce threshold and the bucket edges, shortest first. */
    public record SessionRules(Duration bounce, List<Duration> edges) {
        public SessionRules {
            Objects.requireNonNull(bounce, "bounce");
            edges = List.copyOf(edges);
        }
    }

    public record PlayerTexts(String onlineNow, String never, String discordTitle,
                              String discordDescription, String discordFooter, List<String> chatLines) {
        public PlayerTexts {
            chatLines = List.copyOf(chatLines);
        }
    }

    public AnalyticsSettings {
        Objects.requireNonNull(zone, "zone");
        periods = Map.copyOf(periods);
        messages = Map.copyOf(messages);
        Objects.requireNonNull(features, "features");
    }

    public ConfiguredMessage message(String key) {
        return messages.getOrDefault(key, SILENT);
    }

    public String period(String key) {
        return periods.getOrDefault(key, key);
    }

    /** Strict decoder used by the owner-config lifecycle. It never mutates the candidate. */
    public static AnalyticsSettings decode(YamlConfiguration candidate) throws IOException {
        Objects.requireNonNull(candidate, "candidate");
        boolean enabled = bool(candidate, "enabled");
        ZoneId zone = zone(candidate);
        int cooldown = integer(candidate, "command-cooldown-seconds", 0, 300);
        boolean excludeVanished = bool(candidate, "collection.exclude-vanished-from-online");
        int sessionsDays = integer(candidate, "retention.sessions-days", 60, 3650);
        int aggregatesDays = integer(candidate, "retention.aggregates-days", 60, 3650);
        if (aggregatesDays < sessionsDays) {
            // First/last-seen rows are aggregates: pruning them before the sessions would
            // leave kept sessions without a player row (no name, no new-player flag).
            throw new IOException("analytics.yml retention.aggregates-days (" + aggregatesDays
                    + ") must be at least retention.sessions-days (" + sessionsDays + ").");
        }

        Schedule daily = new Schedule(bool(candidate, "reports.daily.enabled"), null,
                time(candidate, "reports.daily.time"));
        Schedule weekly = new Schedule(bool(candidate, "reports.weekly.enabled"),
                day(candidate, "reports.weekly.day"), time(candidate, "reports.weekly.time"));
        Duration catchUp = Duration.ofHours(integer(candidate, "reports.catch-up-hours", 0, 48));
        int topFeatures = integer(candidate, "reports.top-features", 1, 15);
        int topSellers = integer(candidate, "reports.top-sellers", 1, 10);
        SessionRules sessions = sessions(candidate);

        List<String> sparkline = codePoints(text(candidate, "format.sparkline"));
        if (sparkline.size() < 2 || sparkline.size() > 16) {
            throw new IOException("analytics.yml format.sparkline needs 2-16 characters.");
        }
        String noData = text(candidate, "format.sparkline-no-data");
        if (codePoints(noData).size() != 1) {
            throw new IOException("analytics.yml format.sparkline-no-data must be one character.");
        }
        Format format = new Format(
                bounded(candidate, "format.currency-symbol", 8),
                pattern(candidate, "format.date"),
                pattern(candidate, "format.date-time"),
                pattern(candidate, "format.time"),
                bounded(candidate, "format.duration", 64),
                bounded(candidate, "format.short-duration", 64),
                bounded(candidate, "format.edge-minutes", 32),
                bounded(candidate, "format.edge-hours", 32),
                bounded(candidate, "format.bucket-first", 64),
                bounded(candidate, "format.bucket-middle", 64),
                bounded(candidate, "format.bucket-last", 64),
                bounded(candidate, "format.unavailable", 32),
                bounded(candidate, "format.delta-up", 32),
                bounded(candidate, "format.delta-down", 32),
                bounded(candidate, "format.delta-flat", 32),
                bounded(candidate, "format.delta-new", 32),
                bounded(candidate, "format.delta-none", 32),
                sparkline,
                noData);

        Map<String, String> periods = new LinkedHashMap<>();
        for (String key : PERIOD_KEYS) {
            periods.put(key, bounded(candidate, "periods." + key, 100));
        }

        DiscordTexts discord = discord(candidate);

        PlayerTexts player = new PlayerTexts(
                bounded(candidate, "player-lookup.online-now", 64),
                bounded(candidate, "player-lookup.never", 64),
                bounded(candidate, "player-lookup.discord-title", 256),
                bounded(candidate, "player-lookup.discord-description", 2048),
                bounded(candidate, "player-lookup.discord-footer", 1024),
                textList(candidate, "player-lookup.chat-lines"));
        if (player.chatLines().size() > MAX_CHAT_LINES) {
            throw new IOException("analytics.yml player-lookup.chat-lines has more than " + MAX_CHAT_LINES
                    + " lines.");
        }

        String featureEntry = bounded(candidate, "chat.feature-entry", 128);
        List<String> lines = textList(candidate, "chat.lines");
        if (lines.size() > MAX_CHAT_LINES) {
            throw new IOException("analytics.yml chat.lines has more than " + MAX_CHAT_LINES
                    + " lines.");
        }

        Map<String, ConfiguredMessage> messages = new LinkedHashMap<>();
        for (String key : MESSAGE_KEYS) {
            String path = "messages." + key;
            if (!candidate.contains(path)) {
                throw new IOException("analytics.yml " + path + " is missing.");
            }
            messages.put(key, ConfiguredMessageAdapter.read(candidate, path, MessageDelivery.CHAT));
        }

        boolean featureUsage = bool(candidate, "feature-usage.enabled");
        FeatureUsageMap features = FeatureUsageMap.decode(candidate, "feature-usage.features");

        return new AnalyticsSettings(enabled, zone, cooldown, excludeVanished, sessionsDays,
                aggregatesDays, daily, weekly, catchUp, sessions, topFeatures, topSellers, format, periods,
                discord, new ChatTexts(featureEntry, lines), player, messages, featureUsage, features,
                AnalyticsDashboardSettings.decode(candidate));
    }

    private static DiscordTexts discord(ConfigurationSection candidate) throws IOException {
        String description = bounded(candidate, "discord.command.description", 100);
        String option = bounded(candidate, "discord.command.period-option", 100);
        String playerOption = bounded(candidate, "discord.command.player-option", 100);
        if (description.isBlank() || option.isBlank() || playerOption.isBlank()) {
            throw new IOException("analytics.yml discord.command texts must not be empty.");
        }
        Map<String, Integer> colours = new LinkedHashMap<>();
        Map<String, String> titles = new LinkedHashMap<>();
        for (String kind : REPORT_KINDS) {
            String colour = text(candidate, "discord.colours." + kind);
            if (!COLOUR.matcher(colour).matches()) {
                throw new IOException("analytics.yml discord.colours." + kind
                        + " must be a colour like \"#5865F2\".");
            }
            colours.put(kind, Integer.parseInt(colour.substring(1), 16));
            String title = bounded(candidate, "discord.titles." + kind, 256);
            if (title.isBlank()) {
                throw new IOException("analytics.yml discord.titles." + kind + " must not be empty.");
            }
            titles.put(kind, title);
        }
        titles.put(FALLBACK_TITLE, optionalTitle(candidate, "discord.titles." + FALLBACK_TITLE,
                DEFAULT_FALLBACK_TITLE));
        titles.put(PLAYER_FALLBACK_TITLE, optionalTitle(candidate, "discord.titles." + PLAYER_FALLBACK_TITLE,
                DEFAULT_PLAYER_FALLBACK_TITLE));
        List<Field> fields = new ArrayList<>();
        ConfigurationSection section = candidate.getConfigurationSection("discord.fields");
        if (section == null) {
            throw new IOException("analytics.yml discord.fields must be a mapping of embed fields.");
        }
        for (String key : section.getKeys(false)) {
            String path = "discord.fields." + key;
            if (!candidate.isConfigurationSection(path)) {
                throw new IOException("analytics.yml " + path + " must have name, value and inline.");
            }
            fields.add(new Field(key, bounded(candidate, path + ".name", 256),
                    bounded(candidate, path + ".value", 1024), bool(candidate, path + ".inline")));
        }
        if (fields.size() > MAX_FIELDS) {
            throw new IOException("analytics.yml discord.fields has more than " + MAX_FIELDS
                    + " fields.");
        }
        return new DiscordTexts(description, option, playerOption, colours, titles,
                bounded(candidate, "discord.description", 2048),
                bounded(candidate, "discord.footer", 2048),
                bounded(candidate, "discord.top-seller-line", 256),
                bounded(candidate, "discord.feature-line", 256),
                bounded(candidate, "discord.review-distribution-entry", 64),
                bounded(candidate, "discord.session-bucket-entry", 64),
                bounded(candidate, "discord.empty-list", 256),
                fields);
    }

    /** A non-blank title of at most 256 characters, or the code default when the key is absent. */
    private static String optionalTitle(ConfigurationSection candidate, String path, String fallback)
            throws IOException {
        if (!candidate.contains(path)) {
            return fallback;
        }
        String title = bounded(candidate, path, 256);
        if (title.isBlank()) {
            throw new IOException("analytics.yml " + path + " must not be empty.");
        }
        return title;
    }

    private static SessionRules sessions(ConfigurationSection candidate) throws IOException {
        Duration bounce = Duration.ofSeconds(integer(candidate, "sessions.bounce-seconds", 1, 3600));
        String path = "sessions.bucket-edges-minutes";
        if (!candidate.isList(path)) {
            throw new IOException("analytics.yml " + path + " must be a list of minutes.");
        }
        List<Duration> edges = new ArrayList<>();
        long previous = 0L;
        for (Object raw : candidate.getList(path, List.of())) {
            if (!(raw instanceof Integer minutes) || minutes <= previous || minutes > 10_080) {
                throw new IOException("analytics.yml " + path + " must be increasing whole minutes "
                        + "from 1 to 10080.");
            }
            previous = minutes;
            edges.add(Duration.ofMinutes(minutes));
        }
        if (edges.isEmpty() || edges.size() > 10) {
            throw new IOException("analytics.yml " + path + " needs 1-10 edges.");
        }
        return new SessionRules(bounce, edges);
    }

    private static ZoneId zone(ConfigurationSection candidate) throws IOException {
        String raw = text(candidate, "timezone").strip();
        try {
            return ZoneId.of(raw);
        } catch (DateTimeException exception) {
            throw new IOException("analytics.yml timezone is not a known zone: '" + raw + "'.",
                    exception);
        }
    }

    private static LocalTime time(ConfigurationSection candidate, String path) throws IOException {
        String raw = text(candidate, path).strip();
        try {
            if (!TIME.matcher(raw).matches()) {
                throw new DateTimeParseException("expected HH:mm", raw, 0);
            }
            return LocalTime.parse(raw);
        } catch (DateTimeParseException exception) {
            throw new IOException("analytics.yml " + path + " must be a quoted time like \"09:00\".",
                    exception);
        }
    }

    private static DayOfWeek day(ConfigurationSection candidate, String path) throws IOException {
        String raw = text(candidate, path).strip();
        try {
            return DayOfWeek.valueOf(raw.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new IOException("analytics.yml " + path + " must be MONDAY to SUNDAY.", exception);
        }
    }

    private static DateTimeFormatter pattern(ConfigurationSection candidate, String path)
            throws IOException {
        String raw = bounded(candidate, path, 64);
        try {
            DateTimeFormatter formatter = DateTimeFormatter.ofPattern(raw, Locale.ENGLISH);
            formatter.format(ZonedDateTime.of(2026, 9, 27, 9, 30, 0, 0, ZoneId.of("UTC")));
            return formatter;
        } catch (IllegalArgumentException | DateTimeException exception) {
            throw new IOException("analytics.yml " + path + " is not a valid date pattern: '"
                    + raw + "'.", exception);
        }
    }

    private static boolean bool(ConfigurationSection candidate, String path) throws IOException {
        if (!candidate.isBoolean(path)) {
            throw new IOException("analytics.yml " + path + " must be true or false.");
        }
        return candidate.getBoolean(path);
    }

    private static int integer(ConfigurationSection candidate, String path, int min, int max)
            throws IOException {
        if (!candidate.isInt(path) || candidate.getInt(path) < min || candidate.getInt(path) > max) {
            throw new IOException("analytics.yml " + path + " must be a whole number from "
                    + min + " to " + max + ".");
        }
        return candidate.getInt(path);
    }

    private static String text(ConfigurationSection candidate, String path) throws IOException {
        Object value = candidate.get(path);
        if (!(value instanceof String text)) {
            throw new IOException("analytics.yml " + path + " must be quoted text.");
        }
        return text;
    }

    private static String bounded(ConfigurationSection candidate, String path, int max)
            throws IOException {
        String value = text(candidate, path);
        if (value.length() > max) {
            throw new IOException("analytics.yml " + path + " is longer than " + max
                    + " characters.");
        }
        return value;
    }

    private static List<String> textList(ConfigurationSection candidate, String path)
            throws IOException {
        if (!candidate.isList(path)) {
            throw new IOException("analytics.yml " + path + " must be a list of text lines.");
        }
        List<String> lines = new ArrayList<>();
        for (Object line : candidate.getList(path, List.of())) {
            if (!(line instanceof String text) || text.length() > 512) {
                throw new IOException("analytics.yml " + path
                        + " contains a line that is not quoted text of at most 512 characters.");
            }
            lines.add(text);
        }
        return lines;
    }

    private static List<String> codePoints(String value) {
        return value.codePoints().mapToObj(Character::toString).toList();
    }
}
