package com.shotzok.discord;

import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;

/** Private links and delivery acknowledgements. All JDBC work runs on one bounded worker. */
public final class DiscordStore implements AutoCloseable {
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(256), task -> {
                Thread thread = new Thread(task, "Shotzok-Discord-storage"); thread.setDaemon(true); return thread;
            });
    static final int LINK_CODE_LENGTH = 5;
    private final SecureRandom random;
    private final Clock clock;
    private Connection db;
    private FileChannel lockChannel;
    private FileLock lock;
    private volatile boolean closed;

    public DiscordStore() { this(Clock.systemUTC()); }
    DiscordStore(Clock clock) { this(clock, new SecureRandom()); }
    DiscordStore(Clock clock, SecureRandom random) { this.clock = clock; this.random = random; }

    public CompletableFuture<Void> open(Path directory) {
        return submit(() -> {
            Files.createDirectories(directory);
            lockChannel = FileChannel.open(directory.resolve("discord.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            lock = lockChannel.tryLock();
            if (lock == null) throw new SQLException("Discord storage is already open");
            db = DriverManager.getConnection("jdbc:sqlite:" + directory.resolve("discord.db").toAbsolutePath());
            try (var statement = db.createStatement()) {
                statement.execute("PRAGMA journal_mode=WAL");
                statement.execute("PRAGMA synchronous=FULL");
                statement.execute("PRAGMA busy_timeout=3000");
                statement.execute("CREATE TABLE IF NOT EXISTS links (minecraft TEXT PRIMARY KEY, discord TEXT NOT NULL UNIQUE, linked_at INTEGER NOT NULL)");
                statement.execute("CREATE TABLE IF NOT EXISTS pending (minecraft TEXT PRIMARY KEY, code_hash TEXT NOT NULL UNIQUE, expires INTEGER NOT NULL, discord TEXT UNIQUE, confirm_hash TEXT)");
                statement.execute("CREATE TABLE IF NOT EXISTS cooldowns (identity TEXT PRIMARY KEY, until_ms INTEGER NOT NULL)");
                statement.execute("CREATE TABLE IF NOT EXISTS link_attempts (id INTEGER PRIMARY KEY, discord TEXT NOT NULL, at_ms INTEGER NOT NULL)");
                statement.execute("CREATE TABLE IF NOT EXISTS deliveries (key TEXT PRIMARY KEY, channel TEXT NOT NULL, message TEXT NOT NULL, revision TEXT NOT NULL)");
                statement.execute("CREATE TABLE IF NOT EXISTS audit (id INTEGER PRIMARY KEY, at_ms INTEGER NOT NULL, minecraft TEXT, discord TEXT, action TEXT NOT NULL, detail TEXT NOT NULL)");
                statement.execute("CREATE TABLE IF NOT EXISTS managed_roles (guild TEXT NOT NULL, discord TEXT NOT NULL, role TEXT NOT NULL, PRIMARY KEY(guild,discord,role))");
                statement.execute("CREATE TABLE IF NOT EXISTS watchlists (id INTEGER PRIMARY KEY AUTOINCREMENT, discord TEXT NOT NULL, query TEXT NOT NULL, cursor INTEGER NOT NULL, UNIQUE(discord,query))");
                statement.execute("CREATE INDEX IF NOT EXISTS watchlists_discord ON watchlists(discord)");
                statement.execute("CREATE TABLE IF NOT EXISTS notification_preferences (discord TEXT NOT NULL, category TEXT NOT NULL, enabled INTEGER NOT NULL, PRIMARY KEY(discord,category))");
                statement.execute("CREATE TABLE IF NOT EXISTS report_status_seen (case_id TEXT PRIMARY KEY, status TEXT NOT NULL)");
                try (var row = statement.executeQuery("PRAGMA synchronous")) {
                    if (!row.next() || row.getInt(1) != 2) throw new SQLException("Discord storage durability unavailable");
                }
                statement.execute("DELETE FROM pending"); // Unused codes intentionally expire across a restart.
            }
            return null;
        });
    }

    public CompletableFuture<String> begin(UUID minecraft, int expirySeconds) {
        return submit(() -> transaction(() -> {
            clean();
            if (linkedMinecraft(minecraft) != null || cooling(minecraft.toString())) throw new IllegalStateException("already-linked");
            String code = unusedCode();
            try (var query = db.prepareStatement("INSERT INTO pending(minecraft,code_hash,expires) VALUES(?,?,?) ON CONFLICT(minecraft) DO UPDATE SET code_hash=excluded.code_hash, expires=excluded.expires, discord=NULL, confirm_hash=NULL")) {
                query.setString(1, minecraft.toString()); query.setString(2, hash(code));
                query.setLong(3, clock.millis() + expirySeconds * 1000L); query.executeUpdate();
            }
            return code;
        }));
    }

    public CompletableFuture<Link> redeem(String code, String discord) {
        return submit(() -> {
            snowflake(discord);
            recordLinkAttempt(discord); // Persist before the transaction, including failed guesses.
            return transaction(() -> {
                clean();
                if (linkedDiscord(discord) != null || cooling(discord)) throw new IllegalStateException("already-linked");
                if (code == null || !code.strip().matches("[A-Za-z]{" + LINK_CODE_LENGTH + "}")) throw new IllegalStateException("invalid-code");
                UUID minecraft;
                try (var query = db.prepareStatement("SELECT minecraft FROM pending WHERE code_hash=?")) {
                    query.setString(1, hash(code.strip().toUpperCase(Locale.ROOT)));
                    try (var row = query.executeQuery()) {
                        if (!row.next()) throw new IllegalStateException("invalid-code");
                        minecraft = UUID.fromString(row.getString(1));
                    }
                }
                if (linkedMinecraft(minecraft) != null || cooling(minecraft.toString())) throw new IllegalStateException("already-linked");
                try (var query = db.prepareStatement("INSERT INTO links VALUES(?,?,?)")) {
                    query.setString(1, minecraft.toString()); query.setString(2, discord); query.setLong(3, clock.millis()); query.executeUpdate();
                }
                try (var query = db.prepareStatement("DELETE FROM pending WHERE minecraft=?")) {
                    query.setString(1, minecraft.toString()); query.executeUpdate();
                }
                auditNow(minecraft, discord, "LINK", "Code redeemed in Discord");
                return new Link(minecraft, discord);
            });
        });
    }

    private void recordLinkAttempt(String discord) throws SQLException {
        long since = clock.millis() - 60_000;
        try (var cleanup = db.prepareStatement("DELETE FROM link_attempts WHERE at_ms<=?")) {
            cleanup.setLong(1, since); cleanup.executeUpdate();
        }
        try (var query = db.prepareStatement("SELECT COUNT(*), COALESCE(SUM(CASE WHEN discord=? THEN 1 ELSE 0 END),0) FROM link_attempts")) {
            query.setString(1, discord);
            try (var row = query.executeQuery()) {
                if (row.next() && (row.getInt(1) >= 30 || row.getInt(2) > 0)) throw new IllegalStateException("rate-limited");
            }
        }
        try (var query = db.prepareStatement("INSERT INTO link_attempts(discord,at_ms) VALUES(?,?)")) {
            query.setString(1, discord); query.setLong(2, clock.millis()); query.executeUpdate();
        }
    }

    public CompletableFuture<Boolean> unlink(UUID minecraft, int cooldownSeconds) {
        return submit(() -> transaction(() -> {
            String discord = linkedMinecraft(minecraft);
            if (discord == null) return false;
            try (var query = db.prepareStatement("DELETE FROM links WHERE minecraft=?")) {
                query.setString(1, minecraft.toString()); query.executeUpdate();
            }
            for (String identity : List.of(minecraft.toString(), discord)) {
                try (var query = db.prepareStatement("INSERT OR REPLACE INTO cooldowns VALUES(?,?)")) {
                    query.setString(1, identity); query.setLong(2, clock.millis() + cooldownSeconds * 1000L); query.executeUpdate();
                }
            }
            auditNow(minecraft, discord, "UNLINK", "Confirmed in Minecraft");
            return true;
        }));
    }

    public CompletableFuture<UUID> minecraft(String discord) { return submit(() -> linkedDiscord(discord)); }
    /** Includes former linked accounts until their previously managed roles have been removed. */
    CompletableFuture<List<String>> roleMembers(String guild, String after, int limit) {
        if (limit < 1 || limit > 100) throw new IllegalArgumentException("Invalid role sync page size");
        return submit(() -> {
            try (var query = db.prepareStatement("SELECT discord FROM (SELECT discord FROM links UNION SELECT discord FROM managed_roles WHERE guild=?) WHERE discord>? ORDER BY discord LIMIT ?")) {
                query.setString(1, guild); query.setString(2, after); query.setInt(3, limit);
                List<String> result = new ArrayList<>();
                try (var rows = query.executeQuery()) { while (rows.next()) result.add(rows.getString(1)); }
                return List.copyOf(result);
            }
        });
    }
    CompletableFuture<Set<String>> managedRoles(String guild, String discord) {
        return submit(() -> {
            try (var query = db.prepareStatement("SELECT role FROM managed_roles WHERE guild=? AND discord=?")) {
                query.setString(1, guild); query.setString(2, discord);
                Set<String> result = new HashSet<>();
                try (var rows = query.executeQuery()) { while (rows.next()) result.add(rows.getString(1)); }
                return Set.copyOf(result);
            }
        });
    }
    /** Persist intent before touching Discord, conditional on the account still being linked. */
    CompletableFuture<Boolean> trackRole(String guild, String discord, String role, UUID minecraft) {
        return submit(() -> {
            try (var query = db.prepareStatement("INSERT OR IGNORE INTO managed_roles SELECT ?,?,? FROM links WHERE discord=? AND minecraft=?")) {
                query.setString(1, guild); query.setString(2, discord); query.setString(3, role);
                query.setString(4, discord); query.setString(5, minecraft.toString()); query.executeUpdate();
            }
            return minecraft.equals(linkedDiscord(discord));
        });
    }
    CompletableFuture<Void> forgetRole(String guild, String discord, String role) {
        return submit(() -> {
            try (var query = db.prepareStatement("DELETE FROM managed_roles WHERE guild=? AND discord=? AND role=?")) {
                query.setString(1, guild); query.setString(2, discord); query.setString(3, role); query.executeUpdate();
            }
            return null;
        });
    }
    public CompletableFuture<String> discord(UUID minecraft) { return submit(() -> linkedMinecraft(minecraft)); }
    CompletableFuture<List<Watch>> watches(String discord) {
        return submit(() -> {
            List<Watch> result = new ArrayList<>();
            try (var query = db.prepareStatement("SELECT id,discord,query,cursor FROM watchlists WHERE discord=? ORDER BY id")) {
                query.setString(1, discord);
                try (var rows = query.executeQuery()) { while (rows.next()) result.add(new Watch(rows.getLong(1), rows.getString(2), rows.getString(3), rows.getLong(4))); }
            }
            return List.copyOf(result);
        });
    }
    CompletableFuture<List<Watch>> watchBatch(long afterId, int limit) {
        return submit(() -> {
            List<Watch> result = new ArrayList<>();
            try (var query = db.prepareStatement("SELECT id,discord,query,cursor FROM watchlists WHERE id>? ORDER BY id LIMIT ?")) {
                query.setLong(1, afterId); query.setInt(2, Math.clamp(limit, 1, 10));
                try (var rows = query.executeQuery()) { while (rows.next()) result.add(new Watch(rows.getLong(1), rows.getString(2), rows.getString(3), rows.getLong(4))); }
            }
            return List.copyOf(result);
        });
    }
    CompletableFuture<Watch> addWatch(String discord, String search, long cursor) {
        return submit(() -> transaction(() -> {
            snowflake(discord);
            String normalized = search == null ? "" : search.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
            if (normalized.isBlank() || normalized.length() > 120 || cursor < 0) throw new IllegalArgumentException("invalid-search");
            try (var duplicate = db.prepareStatement("SELECT 1 FROM watchlists WHERE discord=? AND query=?")) {
                duplicate.setString(1, discord); duplicate.setString(2, normalized);
                try (var rows = duplicate.executeQuery()) { if (rows.next()) throw new IllegalStateException("watch-duplicate"); }
            }
            try (var count = db.prepareStatement("SELECT COUNT(*) FROM watchlists WHERE discord=?")) {
                count.setString(1, discord);
                try (var rows = count.executeQuery()) { if (rows.next() && rows.getInt(1) >= 3) throw new IllegalStateException("watch-limit"); }
            }
            try (var count = db.prepareStatement("SELECT COUNT(*) FROM watchlists")) {
                try (var rows = count.executeQuery()) { if (rows.next() && rows.getInt(1) >= 256) throw new IllegalStateException("watch-limit"); }
            }
            try (var insert = db.prepareStatement("INSERT INTO watchlists(discord,query,cursor) VALUES(?,?,?)")) {
                insert.setString(1, discord); insert.setString(2, normalized); insert.setLong(3, cursor);
                insert.executeUpdate();
            }
            try (var id = db.createStatement(); var keys = id.executeQuery("SELECT last_insert_rowid()")) {
                if (keys.next()) return new Watch(keys.getLong(1), discord, normalized, cursor);
            }
            throw new SQLException("Watch ID unavailable");
        }));
    }
    CompletableFuture<Boolean> removeWatch(String discord, long id) {
        return submit(() -> {
            try (var query = db.prepareStatement("DELETE FROM watchlists WHERE discord=? AND id=?")) {
                query.setString(1, discord); query.setLong(2, id); return query.executeUpdate() == 1;
            }
        });
    }
    CompletableFuture<Void> advanceWatch(long id, long oldCursor, long newCursor) {
        return submit(() -> {
            try (var query = db.prepareStatement("UPDATE watchlists SET cursor=? WHERE id=? AND cursor=? AND cursor<?")) {
                query.setLong(1, newCursor); query.setLong(2, id); query.setLong(3, oldCursor); query.setLong(4, newCursor); query.executeUpdate();
            }
            return null;
        });
    }
    CompletableFuture<Boolean> notifications(String discord, String category, boolean defaultValue) {
        return submit(() -> {
            try (var query = db.prepareStatement("SELECT enabled FROM notification_preferences WHERE discord=? AND category=?")) {
                query.setString(1, discord); query.setString(2, category);
                try (var rows = query.executeQuery()) { return rows.next() ? rows.getInt(1) != 0 : defaultValue; }
            }
        });
    }
    CompletableFuture<Void> setNotifications(String discord, String category, boolean enabled) {
        return submit(() -> {
            snowflake(discord);
            if (!Set.of("watch", "events", "reports").contains(category)) throw new IllegalArgumentException("invalid-action");
            try (var query = db.prepareStatement("INSERT OR REPLACE INTO notification_preferences(discord,category,enabled) VALUES(?,?,?)")) {
                query.setString(1, discord); query.setString(2, category); query.setInt(3, enabled ? 1 : 0); query.executeUpdate();
            }
            return null;
        });
    }
    CompletableFuture<List<String>> notificationSubscribers(String category) {
        return submit(() -> {
            List<String> result = new ArrayList<>();
            try (var query = db.prepareStatement("SELECT discord FROM notification_preferences WHERE category=? AND enabled=1 ORDER BY discord LIMIT 256")) {
                query.setString(1, category);
                try (var rows = query.executeQuery()) { while (rows.next()) result.add(rows.getString(1)); }
            }
            return List.copyOf(result);
        });
    }
    /** Returns true only for a transition after the first observed status. */
    CompletableFuture<Boolean> observeReportStatus(String id, String status) {
        return submit(() -> transaction(() -> {
            String previous = null;
            try (var query = db.prepareStatement("SELECT status FROM report_status_seen WHERE case_id=?")) {
                query.setString(1, id);
                try (var rows = query.executeQuery()) { if (rows.next()) previous = rows.getString(1); }
            }
            if (Objects.equals(previous, status)) return false;
            try (var query = db.prepareStatement("INSERT OR REPLACE INTO report_status_seen(case_id,status) VALUES(?,?)")) {
                query.setString(1, id); query.setString(2, status); query.executeUpdate();
            }
            return previous != null;
        }));
    }
    private UUID linkedDiscord(String discord) throws SQLException {
        try (var query = db.prepareStatement("SELECT minecraft FROM links WHERE discord=?")) {
            query.setString(1, discord);
            try (var row = query.executeQuery()) { return row.next() ? UUID.fromString(row.getString(1)) : null; }
        }
    }
    private String linkedMinecraft(UUID minecraft) throws SQLException {
        try (var query = db.prepareStatement("SELECT discord FROM links WHERE minecraft=?")) {
            query.setString(1, minecraft.toString());
            try (var row = query.executeQuery()) { return row.next() ? row.getString(1) : null; }
        }
    }
    public CompletableFuture<Delivery> delivery(String key) {
        return submit(() -> {
            try (var query = db.prepareStatement("SELECT channel,message,revision FROM deliveries WHERE key=?")) {
                query.setString(1, key);
                try (var row = query.executeQuery()) { return row.next() ? new Delivery(row.getString(1), row.getString(2), row.getString(3)) : null; }
            }
        });
    }
    public CompletableFuture<Void> delivered(String key, String channel, String message, String revision) {
        return submit(() -> {
            try (var query = db.prepareStatement("INSERT OR REPLACE INTO deliveries VALUES(?,?,?,?)")) {
                query.setString(1, key); query.setString(2, channel); query.setString(3, message); query.setString(4, revision); query.executeUpdate();
            }
            return null;
        });
    }
    public CompletableFuture<Void> audit(UUID minecraft, String discord, String action, String detail) {
        return submit(() -> { auditNow(minecraft, discord, action, detail); return null; });
    }
    private void auditNow(UUID minecraft, String discord, String action, String detail) throws SQLException {
        try (var query = db.prepareStatement("INSERT INTO audit(at_ms,minecraft,discord,action,detail) VALUES(?,?,?,?,?)")) {
            query.setLong(1, clock.millis()); query.setString(2, minecraft == null ? null : minecraft.toString());
            query.setString(3, discord); query.setString(4, action); query.setString(5, detail); query.executeUpdate();
        }
    }
    private void clean() throws SQLException {
        try (var query = db.prepareStatement("DELETE FROM pending WHERE expires<=?")) {
            query.setLong(1, clock.millis()); query.executeUpdate();
        }
    }
    private boolean cooling(String identity) throws SQLException {
        try (var query = db.prepareStatement("SELECT until_ms FROM cooldowns WHERE identity=?")) {
            query.setString(1, identity);
            try (var row = query.executeQuery()) { return row.next() && row.getLong(1) > clock.millis(); }
        }
    }
    private <T> T transaction(Work<T> work) throws Exception {
        db.setAutoCommit(false);
        try { T result = work.run(); db.commit(); return result; }
        catch (Exception failure) { db.rollback(); throw failure; }
        finally { db.setAutoCommit(true); }
    }
    private <T> CompletableFuture<T> submit(Work<T> work) {
        CompletableFuture<T> result = new CompletableFuture<>();
        if (closed) return CompletableFuture.failedFuture(new IllegalStateException("unavailable"));
        try { worker.execute(() -> { try { result.complete(work.run()); } catch (Exception failure) { result.completeExceptionally(failure); } }); }
        catch (RejectedExecutionException failure) { result.completeExceptionally(new IllegalStateException("unavailable")); }
        return result;
    }
    private String unusedCode() throws SQLException {
        for (int attempt = 0; attempt < 32; attempt++) {
            StringBuilder code = new StringBuilder(LINK_CODE_LENGTH);
            for (int i = 0; i < LINK_CODE_LENGTH; i++) code.append((char) ('A' + random.nextInt(26)));
            try (var query = db.prepareStatement("SELECT 1 FROM pending WHERE code_hash=?")) {
                query.setString(1, hash(code.toString()));
                try (var row = query.executeQuery()) { if (!row.next()) return code.toString(); }
            }
        }
        throw new IllegalStateException("unavailable");
    }
    static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
    static void snowflake(String value) {
        if (value == null || !value.matches("[1-9][0-9]{16,19}")) throw new IllegalArgumentException("Invalid Discord ID");
        Long.parseUnsignedLong(value);
    }
    @Override public void close() {
        if (closed) return;
        CompletableFuture<Void> closing = submit(() -> {
            try { if (db != null) db.close(); }
            finally { if (lock != null) lock.release(); if (lockChannel != null) lockChannel.close(); }
            return null;
        });
        closed = true; worker.shutdown();
        try { closing.get(5, TimeUnit.SECONDS); }
        catch (Exception failure) { worker.shutdownNow(); throw new IllegalStateException("Discord storage did not close cleanly", failure); }
    }
    @FunctionalInterface private interface Work<T> { T run() throws Exception; }
    public record Link(UUID minecraft, String discord) {}
    public record Delivery(String channel, String message, String revision) {}
    record Watch(long id, String discord, String query, long cursor) {}
}
