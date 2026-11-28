package com.shotzok.killrewards;

import com.shotzok.core.ConfigBackups;
import com.shotzok.core.message.ConfiguredMessage;
import com.shotzok.core.message.ConfiguredMessageAdapter;
import com.shotzok.core.message.MessageDelivery;
import com.shotzok.core.OwnerConfigLoader;
import com.shotzok.core.OwnerConfigProfile;
import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.sound.ConfiguredSoundAdapter;
import com.shotzok.keyshop.LegacyKeyCurrencySetting;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;

public final class ShotzokKillRewardsPlugin implements Listener {
    private final ShotzokCorePlugin plugin;
    private final File dataFile;
    private final OwnerConfigLoader configLoader;
    private final KillRewardLimiter limiter = new KillRewardLimiter();
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "shotzok-killrewards-io");
        thread.setDaemon(true);
        return thread;
    });
    private final LegacyKeyCurrencySetting legacyCurrency;
    private YamlConfiguration config;
    /** Set when data/kill-rewards.yml exists but failed to parse. */
    private volatile boolean historyUnreadable;

    /*
     * The limiter is read by the main thread and serialized by the IO thread, so
     * every access to it goes through this lock. Serializing off the main thread
     * matters because the snapshot is a full rewrite of the retention window:
     * doing it inline made each kill cost as much as the server's whole recent
     * PvP history.
     */
    private final Object historyLock = new Object();
    private final List<DurabilityWaiter> durabilityWaiters = new ArrayList<>();
    private long recordedVersion;
    private long durableVersion;
    private boolean writeInFlight;

    /** One caller waiting for its own record to reach disk. */
    private record DurabilityWaiter(
            long requiredVersion,
            CompletableFuture<Boolean> completion
    ) {
    }

    public ShotzokKillRewardsPlugin(ShotzokCorePlugin plugin) {
        this.plugin = plugin;
        this.dataFile = new File(new File(plugin.getDataFolder(), "data"), "kill-rewards.yml");
        this.configLoader = new OwnerConfigLoader(
                plugin,
                OwnerConfigProfile.KILL_REWARDS);
        this.legacyCurrency = new LegacyKeyCurrencySetting(
                "kill-rewards.yml rewards.currency",
                message -> getLogger().warning(message));
    }

    /** Whether the stored history failed to load and kills are not paid. */
    boolean historyUnreadable() {
        return historyUnreadable;
    }

    public void onEnable() {
        initializeConfig();
        loadHistory();
        // Keyshop is enabled first, so a stale rewards.currency is reported
        // at startup rather than on the first kill.
        currency();
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    public void onDisable() {
        CompletableFuture<Boolean> flush = persistHistory();
        ioExecutor.shutdown();
        boolean drained = false;
        try {
            drained = ioExecutor.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
        if (drained && Boolean.TRUE.equals(flush.getNow(Boolean.FALSE))) {
            return;
        }
        if (historyUnreadable) {
            // The unreadable original is kept as-is; see loadHistory().
            return;
        }
        // Last resort on the shutdown thread. Blocking here costs nothing a
        // player can feel, and losing the window would hand back free re-kills.
        String contents;
        long captured;
        synchronized (historyLock) {
            if (recordedVersion <= durableVersion) {
                return;
            }
            captured = recordedVersion;
            contents = serializeHistory();
        }
        if (write(contents)) {
            synchronized (historyLock) {
                durableVersion = Math.max(durableVersion, captured);
            }
        } else {
            getLogger().severe("Could not flush kill reward history on shutdown.");
        }
    }

    /**
     * Pays for a kill once the death is final.
     *
     * <p>MONITOR with cancelled events skipped, the same as Bounties: nothing
     * here changes the event, and a death another plugin cancelled must not
     * pay out or consume an anti-farming slot.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerDeath(PlayerDeathEvent event) {
        if (!config.getBoolean("enabled", true)) {
            return;
        }
        Player victim = event.getEntity();
        Player killer = victim.getKiller();
        if (killer == null || killer.getUniqueId().equals(victim.getUniqueId())) {
            return;
        }
        if (DeathRewardPolicy.excluded(plugin, victim)) {
            return;
        }
        if (historyUnreadable) {
            // Without the stored history the limiter cannot tell a first kill
            // from a farmed one, and the file must not be overwritten, so no
            // kill is paid - bypass included - until it is repaired.
            message(killer, "history-unavailable",
                    Map.of("victim", victim.getName(), "amount", format(rewardAmount(killer))));
            return;
        }

        long now = System.currentTimeMillis();
        boolean bypass = killer.hasPermission(config.getString("anti-farming.bypass-permission", "shotzokcore.kill-rewards.bypass"));
        if (!bypass) {
            KillRewardLimiter.Eligibility eligibility;
            synchronized (historyLock) {
                eligibility = limiter.eligibility(
                        killer.getUniqueId(),
                        victim.getUniqueId(),
                        now,
                        cooldownMillis(),
                        windowMillis(),
                        maxRewardsPerVictim());
            }
            if (eligibility != KillRewardLimiter.Eligibility.ELIGIBLE) {
                blocked(killer, victim, eligibility);
                return;
            }
        }

        double amount = rewardAmount(killer);
        String victimName = victim.getName();
        if (amount <= 0D) {
            message(killer, "economy-unavailable", Map.of("victim", victimName, "amount", format(amount)));
            return;
        }
        if (bypass) {
            awardOrRevert(killer.getUniqueId(), victim.getUniqueId(), victimName, amount, now, true);
            return;
        }

        /*
         * The in-memory record lands first and synchronously, so a second kill
         * arriving while this one is still being written is already refused by
         * the limiter. Only the payout waits for durability, and it waits off
         * the main thread.
         */
        recordKill(killer.getUniqueId(), victim.getUniqueId(), now);
        UUID killerId = killer.getUniqueId();
        UUID victimId = victim.getUniqueId();
        persistHistory().whenComplete((persisted, failure) -> onMainThread(() -> {
            if (failure != null || !Boolean.TRUE.equals(persisted)) {
                revertRecord(killerId, victimId, now);
                Player online = plugin.getServer().getPlayer(killerId);
                if (online != null) {
                    message(online, "history-unavailable",
                            Map.of("victim", victimName, "amount", format(amount)));
                }
                return;
            }
            awardOrRevert(killerId, victimId, victimName, amount, now, false);
        }));
    }

    /**
     * Pays a reward whose anti-farming record is already durable.
     *
     * <p>A killer who disconnects inside the write window keeps the record and
     * loses the payout. That ordering is deliberate: releasing the record would
     * hand back a free re-kill, and the window is a few milliseconds wide.
     */
    private void awardOrRevert(
            UUID killerId,
            UUID victimId,
            String victimName,
            double amount,
            long recordedAt,
            boolean bypass
    ) {
        Player killer = plugin.getServer().getPlayer(killerId);
        if (killer == null) {
            if (!bypass) {
                getLogger().info("Kill reward for " + killerId
                        + " was dropped because they left before the payout; "
                        + "the anti-farming record stays.");
            }
            return;
        }
        if (!plugin.depositKeys(killer, currency(), amount)) {
            if (!bypass) {
                revertRecord(killerId, victimId, recordedAt);
            }
            message(killer, "economy-unavailable",
                    Map.of("victim", victimName, "amount", format(amount)));
            return;
        }
        message(killer, "reward", Map.of("victim", victimName, "amount", format(amount)));
        play(killer, "sounds.reward");
    }

    /**
     * Withdraws a record whose reward never landed.
     *
     * <p>{@link KillRewardLimiter#removeLast} refuses when a newer kill of the
     * same victim arrived first. Keeping the record in that case is the
     * fail-safe direction: the player is charged an attempt they were not paid
     * for, rather than being handed an extra one.
     */
    private void revertRecord(UUID killerId, UUID victimId, long recordedAt) {
        boolean removed;
        synchronized (historyLock) {
            removed = limiter.removeLast(killerId, victimId, recordedAt);
            if (removed) {
                recordedVersion++;
            }
        }
        if (!removed) {
            return;
        }
        persistHistory().whenComplete((persisted, failure) -> {
            if (failure != null || !Boolean.TRUE.equals(persisted)) {
                getLogger().severe(
                        "Could not persist the withdrawn kill reward record for "
                                + killerId + ".");
            }
        });
    }

    private void onMainThread(Runnable action) {
        try {
            plugin.getServer().getScheduler().runTask(plugin, action);
        } catch (IllegalStateException disabling) {
            // The server is stopping. The record is already durable, which is
            // the half that must not be lost; the payout is not.
        }
    }

    private void blocked(Player killer, Player victim, KillRewardLimiter.Eligibility eligibility) {
        String key = eligibility == KillRewardLimiter.Eligibility.WINDOW_LIMIT ? "blocked-limit" : "blocked-cooldown";
        message(killer, key, Map.of("victim", victim.getName()));
    }

    private double rewardAmount(Player player) {
        boolean ranked = config.getStringList("rewards.rank-permissions").stream()
                .filter(permission -> permission != null && !permission.isBlank())
                .anyMatch(player::hasPermission);
        String path = ranked ? "rewards.rank-amount" : "rewards.default-amount";
        return Math.max(0D, config.getDouble(path, ranked ? 20D : 10D));
    }

    /**
     * The one Keys currency ({@link ShotzokCorePlugin#keyCurrency()}). The old
     * {@code rewards.currency} option stays readable and is ignored, with a
     * one-time warning when it names something else.
     */
    private String currency() {
        return legacyCurrency.resolve(
                config.getString("rewards.currency"),
                plugin.keyCurrency());
    }

    private long cooldownMillis() {
        return Math.max(0L, config.getLong("anti-farming.same-victim-cooldown-minutes", 60L)) * 60_000L;
    }

    private long windowMillis() {
        return Math.max(1L, config.getLong("anti-farming.window-hours", 24L)) * 3_600_000L;
    }

    private int maxRewardsPerVictim() {
        return Math.max(1, config.getInt("anti-farming.max-rewards-per-victim", 1));
    }

    /**
     * Restores the anti-farming history.
     *
     * <p>Parsed strictly: {@code loadConfiguration} returns an empty document
     * on a parse error, and the first kill's rewrite would then replace the
     * real history with nothing. An unreadable file is instead copied aside,
     * never written again by this process, and every kill fails closed until
     * it is repaired and the server restarted.
     */
    void loadHistory() {
        if (!dataFile.isFile()) {
            return;
        }
        YamlConfiguration data = new YamlConfiguration();
        try {
            data.load(dataFile);
        } catch (IOException | InvalidConfigurationException | RuntimeException exception) {
            historyUnreadable = true;
            String backup;
            try {
                backup = "A copy was saved as " + ConfigBackups.backupRequired(
                        dataFile.toPath(),
                        dataFile.toPath().toAbsolutePath().getParent().resolve("backups")) + ".";
            } catch (IOException | RuntimeException backupFailure) {
                backup = "A backup copy could not be written (" + backupFailure.getMessage()
                        + "); the original file is left untouched.";
            }
            getLogger().severe("Kill reward history " + dataFile.getName()
                    + " could not be parsed (" + exception.getMessage() + "). "
                    + "Kill rewards are paused and the file will not be overwritten. "
                    + backup + " Repair the file and restart the server.");
            return;
        }
        ConfigurationSection killers = data.getConfigurationSection("history");
        if (killers == null) {
            return;
        }
        long now = System.currentTimeMillis();
        for (String killerKey : killers.getKeys(false)) {
            UUID killer = uuid(killerKey);
            ConfigurationSection victims = killers.getConfigurationSection(killerKey);
            if (killer == null || victims == null) {
                continue;
            }
            for (String victimKey : victims.getKeys(false)) {
                UUID victim = uuid(victimKey);
                if (victim == null) {
                    continue;
                }
                List<Long> timestamps = new ArrayList<>();
                for (Object value : victims.getList(victimKey, List.of())) {
                    if (value instanceof Number number) {
                        timestamps.add(number.longValue());
                    }
                }
                synchronized (historyLock) {
                    limiter.restore(killer, victim, timestamps, now, windowMillis());
                }
            }
        }
    }

    private UUID uuid(String value) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    /** Adds one anti-farming record and marks the history as needing a write. */
    void recordKill(UUID killerId, UUID victimId, long at) {
        synchronized (historyLock) {
            limiter.record(killerId, victimId, at);
            recordedVersion++;
        }
    }

    /**
     * Completes once a write containing every record made so far has succeeded.
     *
     * <p>Concurrent callers coalesce onto whichever write is next: a burst of
     * kills produces one rewrite of the history rather than one per kill, and
     * no caller is told its record is durable before a write that actually
     * contained it returned.
     */
    CompletableFuture<Boolean> persistHistory() {
        CompletableFuture<Boolean> completion = new CompletableFuture<>();
        if (historyUnreadable) {
            completion.complete(false);
            return completion;
        }
        synchronized (historyLock) {
            if (recordedVersion <= durableVersion) {
                completion.complete(true);
                return completion;
            }
            durabilityWaiters.add(
                    new DurabilityWaiter(recordedVersion, completion));
            scheduleWrite();
        }
        return completion;
    }

    /** Must hold {@link #historyLock}. */
    private void scheduleWrite() {
        if (writeInFlight) {
            // The running write reschedules itself while waiters remain.
            return;
        }
        writeInFlight = true;
        try {
            ioExecutor.execute(this::runWrite);
        } catch (RejectedExecutionException shuttingDown) {
            writeInFlight = false;
            failWaiters();
        }
    }

    /** Must hold {@link #historyLock}. */
    private void failWaiters() {
        List<DurabilityWaiter> pending = List.copyOf(durabilityWaiters);
        durabilityWaiters.clear();
        for (DurabilityWaiter waiter : pending) {
            waiter.completion().complete(false);
        }
    }

    private void runWrite() {
        String contents;
        long captured;
        synchronized (historyLock) {
            captured = recordedVersion;
            contents = serializeHistory();
        }
        boolean persisted = write(contents);
        List<DurabilityWaiter> resolved = new ArrayList<>();
        synchronized (historyLock) {
            writeInFlight = false;
            if (persisted) {
                durableVersion = Math.max(durableVersion, captured);
            }
            Iterator<DurabilityWaiter> iterator = durabilityWaiters.iterator();
            while (iterator.hasNext()) {
                DurabilityWaiter waiter = iterator.next();
                // A record made while this write was running is not covered by
                // it and waits for the follow-up scheduled below.
                if (!persisted || waiter.requiredVersion() <= captured) {
                    resolved.add(waiter);
                    iterator.remove();
                }
            }
            if (!durabilityWaiters.isEmpty()) {
                scheduleWrite();
            }
        }
        for (DurabilityWaiter waiter : resolved) {
            waiter.completion().complete(persisted);
        }
    }

    /** Must hold {@link #historyLock}; {@code snapshot} mutates the limiter. */
    private String serializeHistory() {
        YamlConfiguration data = new YamlConfiguration();
        for (Map.Entry<KillRewardLimiter.Pair, List<Long>> entry : limiter.snapshot(System.currentTimeMillis(), windowMillis()).entrySet()) {
            KillRewardLimiter.Pair pair = entry.getKey();
            data.set("history." + pair.killer() + "." + pair.victim(), entry.getValue());
        }
        return data.saveToString();
    }

    private boolean write(String contents) {
        if (historyUnreadable) {
            // Never replace a history file this process could not read.
            return false;
        }
        try {
            File parent = dataFile.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                getLogger().warning("Could not create kill reward data folder.");
                return false;
            }
            File temp = new File(parent, dataFile.getName() + ".tmp");
            Files.writeString(temp.toPath(), contents, StandardCharsets.UTF_8);
            try {
                Files.move(temp.toPath(), dataFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temp.toPath(), dataFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException exception) {
            getLogger().warning("Could not save kill reward history: " + exception.getMessage());
            return false;
        }
    }

    private void message(Player player, String key, Map<String, String> replacements) {
        MessageDelivery legacyDelivery =
                config.getBoolean("messages.use-actionbar", true)
                        ? MessageDelivery.ACTION_BAR
                        : MessageDelivery.CHAT;
        try {
            ConfiguredMessage message = ConfiguredMessageAdapter.read(
                    config,
                    "messages." + key,
                    legacyDelivery);
            if (!message.sendsPacket()) {
                return;
            }
            Component component = message.render(replacements);
            if (message.delivery() == MessageDelivery.ACTION_BAR) {
                player.sendActionBar(component);
            } else {
                player.sendMessage(component);
            }
        } catch (IOException invalidValidatedConfig) {
            throw new IllegalStateException(
                    "Published Kill Rewards message was not validated.",
                    invalidValidatedConfig);
        }
    }

    private void play(Player player, String path) {
        try {
            ConfiguredSoundAdapter.read(config, path).play(player);
        } catch (IOException invalidValidatedConfig) {
            throw new IllegalStateException(
                    "Published Kill Rewards sound was not validated.",
                    invalidValidatedConfig);
        }
    }

    private String format(double amount) {
        return amount == Math.rint(amount) ? String.valueOf((long) amount) : String.valueOf(amount);
    }

    private void initializeConfig() {
        try {
            this.config = configLoader.loadInitialValidated(
                    ShotzokKillRewardsPlugin::validateConfig);
            if (configLoader.lastLoadMutated()) {
                getLogger().info(
                        "Updated kill-rewards.yml with missing default options.");
            }
        } catch (IOException exception) {
            getLogger().severe(
                    "Could not initialize kill-rewards.yml: "
                            + exception.getMessage());
            throw new IllegalStateException(
                    "Could not initialize kill-rewards.yml.",
                    exception);
        }
    }

    static YamlConfiguration validateConfig(YamlConfiguration yaml)
            throws IOException {
        requiredBoolean(yaml, "enabled");
        // Kept readable for owner files that still carry it, but no longer
        // required: payouts always use the one Keys currency.
        if (yaml.contains("rewards.currency")) {
            requiredText(yaml, "rewards.currency");
        }
        requiredFiniteNonNegative(yaml, "rewards.default-amount");
        requiredFiniteNonNegative(yaml, "rewards.rank-amount");
        Object permissions = yaml.get("rewards.rank-permissions");
        if (!(permissions instanceof List<?> values)
                || values.stream().anyMatch(value ->
                !(value instanceof String text) || text.isBlank())) {
            throw new IOException(
                    "Kill Rewards rank permissions must be a text list.");
        }
        requiredNonNegativeLong(
                yaml,
                "anti-farming.same-victim-cooldown-minutes",
                true);
        requiredNonNegativeLong(yaml, "anti-farming.window-hours", false);
        requiredNonNegativeLong(
                yaml,
                "anti-farming.max-rewards-per-victim",
                false);
        requiredText(yaml, "anti-farming.bypass-permission");

        ConfigurationSection messages =
                yaml.getConfigurationSection("messages");
        if (messages == null || !yaml.isBoolean("messages.use-actionbar")) {
            throw new IOException(
                    "Kill Rewards messages/use-actionbar is malformed.");
        }
        MessageDelivery legacyDelivery = yaml.getBoolean(
                "messages.use-actionbar")
                ? MessageDelivery.ACTION_BAR
                : MessageDelivery.CHAT;
        for (String key : messages.getKeys(false)) {
            if (!key.equals("use-actionbar")) {
                ConfiguredMessageAdapter.read(
                        yaml,
                        "messages." + key,
                        legacyDelivery);
            }
        }
        ConfigurationSection sounds = yaml.getConfigurationSection("sounds");
        if (sounds == null) {
            throw new IOException("Kill Rewards sounds must be a mapping.");
        }
        for (String key : sounds.getKeys(false)) {
            ConfiguredSoundAdapter.read(yaml, "sounds." + key);
        }
        return yaml;
    }

    private static void requiredBoolean(YamlConfiguration yaml, String path)
            throws IOException {
        if (!yaml.isBoolean(path)) {
            throw new IOException("Kill Rewards value must be boolean: " + path);
        }
    }

    private static void requiredText(YamlConfiguration yaml, String path)
            throws IOException {
        if (!yaml.isString(path)
                || yaml.getString(path, "").isBlank()) {
            throw new IOException("Kill Rewards value must be text: " + path);
        }
    }

    private static void requiredFiniteNonNegative(
            YamlConfiguration yaml,
            String path
    ) throws IOException {
        Object raw = yaml.get(path);
        if (!(raw instanceof Number number)
                || !Double.isFinite(number.doubleValue())
                || number.doubleValue() < 0.0D) {
            throw new IOException(
                    "Kill Rewards amount must be finite and non-negative: "
                            + path);
        }
    }

    private static void requiredNonNegativeLong(
            YamlConfiguration yaml,
            String path,
            boolean zeroAllowed
    ) throws IOException {
        Object raw = yaml.get(path);
        if (!(raw instanceof Byte || raw instanceof Short
                || raw instanceof Integer || raw instanceof Long)) {
            throw new IOException(
                    "Kill Rewards limit must be an integer: " + path);
        }
        long value = ((Number) raw).longValue();
        if (value < (zeroAllowed ? 0L : 1L)) {
            throw new IOException(
                    "Kill Rewards limit is outside its safe range: " + path);
        }
    }

    private Logger getLogger() {
        return plugin.getLogger();
    }
}
