package com.shotzok.updatebook;

import com.shotzok.core.AtomicConfigWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Durable review storage: one file per review in {@code data/update-reviews/},
 * written atomically through {@link AtomicConfigWriter} (fsync, then rename).
 *
 * <p>The directory is read once at startup and cached; later reads (limits,
 * {@code /whatsnew reviews}, the Discord sync) only consult the cache. A new
 * review is written on the supplied background executor and enters the cache
 * only once it is on disk, so the Discord bot can never post a review that a
 * crash would lose. Marking a review delivered rewrites that one small file.
 * A file that cannot be read is logged and left untouched.
 */
public final class UpdateReviewStore {
    private static final DateTimeFormatter DATE =
            DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC);
    private static final String HEADER =
            "ShotzokCore update review. Runtime data written by /whatsnew review.\n"
                    + "discord.delivered becomes true once the Discord bot confirmed the post.";

    private final Path directory;
    private final Logger logger;
    private final Executor writer;
    private final Map<String, UpdateReview> reviews = new ConcurrentHashMap<>();
    private final Object fileLock = new Object();

    public UpdateReviewStore(Path directory, Logger logger, Executor writer) {
        this.directory = Objects.requireNonNull(directory, "directory");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.writer = Objects.requireNonNull(writer, "writer");
    }

    public void load() {
        reviews.clear();
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (Stream<Path> files = Files.list(directory)) {
            for (Path file : files.filter(path -> path.getFileName().toString().endsWith(".yml"))
                    .toList()) {
                try {
                    UpdateReview review = read(file);
                    reviews.put(review.id(), review);
                } catch (Exception unreadable) {
                    logger.log(Level.WARNING, "Could not read update review " + file.getFileName()
                            + "; it is skipped and left untouched.", unreadable);
                }
            }
        } catch (IOException failure) {
            logger.log(Level.WARNING, "Could not list " + directory.getFileName()
                    + "; update reviews start empty for this session.", failure);
        }
    }

    /** A fresh id such as {@code UR-20260927-3FA2C1}. */
    public static String newId(Instant now, UUID random) {
        return "UR-" + DATE.format(now) + "-"
                + random.toString().replace("-", "").substring(0, 6).toUpperCase(Locale.ROOT);
    }

    /**
     * Writes the review on the background executor. The future completes
     * with the review once it is durable, or exceptionally when it could not
     * be written; in that case nothing was cached.
     */
    public CompletableFuture<UpdateReview> append(UpdateReview review) {
        Objects.requireNonNull(review, "review");
        CompletableFuture<UpdateReview> result = new CompletableFuture<>();
        try {
            writer.execute(() -> {
                try {
                    synchronized (fileLock) {
                        Path file = file(review.id());
                        if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
                            throw new IOException("review " + review.id() + " already exists");
                        }
                        write(review);
                    }
                    reviews.put(review.id(), review);
                    result.complete(review);
                } catch (IOException | RuntimeException failure) {
                    logger.log(Level.WARNING, "Could not save update review " + review.id()
                            + " from " + review.playerName() + ".", failure);
                    result.completeExceptionally(failure);
                }
            });
        } catch (RuntimeException rejected) {
            result.completeExceptionally(rejected);
        }
        return result;
    }

    /**
     * Records that Discord confirmed the post. Returns false when the file
     * could not be updated; the review then stays undelivered and the bot's
     * own delivery record prevents a second post on the retry.
     */
    public boolean markDelivered(String id, String messageId) {
        synchronized (fileLock) {
            UpdateReview current = reviews.get(id);
            if (current == null) {
                return false;
            }
            if (current.delivered()) {
                return true;
            }
            UpdateReview updated = current.deliveredAs(Objects.requireNonNullElse(messageId, ""));
            try {
                write(updated);
            } catch (IOException | RuntimeException failure) {
                logger.log(Level.WARNING, "Could not mark update review " + id
                        + " as posted to Discord; it will be checked again.", failure);
                return false;
            }
            reviews.put(id, updated);
            return true;
        }
    }

    /** Oldest undelivered reviews first, at most {@code limit}. */
    public List<UpdateReview> undelivered(int limit) {
        return reviews.values().stream()
                .filter(review -> !review.delivered())
                .sorted(Comparator.comparing(UpdateReview::createdAt)
                        .thenComparing(UpdateReview::id))
                .limit(Math.max(0, limit))
                .toList();
    }

    public List<UpdateReview> newestFirst() {
        return reviews.values().stream()
                .sorted(Comparator.comparing(UpdateReview::createdAt)
                        .thenComparing(UpdateReview::id).reversed())
                .toList();
    }

    public int count(UUID playerId, String edition) {
        return (int) reviews.values().stream()
                .filter(review -> review.playerId().equals(playerId)
                        && review.edition().equals(edition))
                .count();
    }

    private Path file(String id) {
        if (!id.matches("[A-Za-z0-9_-]{1,64}")) {
            throw new IllegalArgumentException("invalid review id");
        }
        return directory.resolve(id + ".yml");
    }

    private void write(UpdateReview review) throws IOException {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.options().setHeader(List.of(HEADER.split("\n")));
        yaml.set("id", review.id());
        yaml.set("edition", review.edition());
        yaml.set("player.uuid", review.playerId().toString());
        yaml.set("player.name", review.playerName());
        yaml.set("rating", review.rating());
        yaml.set("text", review.text());
        yaml.set("created-at", review.createdAt().toString());
        yaml.set("discord.delivered", review.delivered());
        yaml.set("discord.message-id", review.discordMessageId());
        Files.createDirectories(directory);
        AtomicConfigWriter.writeUtf8(file(review.id()), yaml.saveToString());
    }

    private static UpdateReview read(Path file) throws Exception {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("not a regular file");
        }
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString(Files.readString(file, StandardCharsets.UTF_8));
        String id = yaml.getString("id", "");
        if (!(id + ".yml").equals(file.getFileName().toString())) {
            throw new IOException("id does not match the file name");
        }
        return new UpdateReview(
                id,
                UUID.fromString(Objects.requireNonNull(yaml.getString("player.uuid"), "player.uuid")),
                yaml.getString("player.name", ""),
                Objects.requireNonNull(yaml.getString("edition"), "edition"),
                yaml.getInt("rating", UpdateReview.NO_RATING),
                yaml.getString("text", ""),
                Instant.parse(Objects.requireNonNull(yaml.getString("created-at"), "created-at")),
                yaml.getBoolean("discord.delivered", false),
                yaml.getString("discord.message-id", ""));
    }
}
