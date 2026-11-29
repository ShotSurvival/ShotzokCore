package com.shotzok.advancementxp;

import com.shotzok.advancementxp.api.AdvancementXpApi;
import com.shotzok.advancementxp.api.AdvancementXpApiImpl;
import com.shotzok.advancementxp.challenge.ChallengeXpAwardCodec;
import com.shotzok.advancementxp.challenge.ChallengeXpAwardExpectation;
import com.shotzok.advancementxp.challenge.ChallengeXpAwardRequest;
import com.shotzok.advancementxp.challenge.ChallengeXpAwardResult;
import com.shotzok.advancementxp.challenge.ChallengeXpAwardStatus;
import com.shotzok.advancementxp.command.LevelCommand;
import com.shotzok.advancementxp.config.AdvancementKeyConfigLoader;
import com.shotzok.advancementxp.config.PluginConfig;
import com.shotzok.advancementxp.data.ChallengeAwardProof;
import com.shotzok.advancementxp.data.ChallengeKeyAwardProof;
import com.shotzok.advancementxp.data.PlayerData;
import com.shotzok.advancementxp.data.PlayerDataService;
import com.shotzok.advancementxp.data.TopCache;
import com.shotzok.advancementxp.feedback.FeedbackService;
import com.shotzok.advancementxp.gui.LeaderboardMenu;
import com.shotzok.advancementxp.gui.LevelMenu;
import com.shotzok.advancementxp.listener.AdvancementListener;
import com.shotzok.advancementxp.listener.PlayerDataListener;
import com.shotzok.advancementxp.placeholder.AdvancementXpExpansion;
import com.shotzok.advancementxp.reward.RewardService;
import com.shotzok.advancementxp.service.LevelService;
import com.shotzok.advancementxp.service.RebirthService;
import com.shotzok.advancementxp.text.Messages;
import com.shotzok.core.AtomicConfigWriter;
import com.shotzok.core.ConfigBackups;
import com.shotzok.core.ConfigMergePolicy;
import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.StrictYamlConfigLoader;
import com.shotzok.keyshop.KeyDepositResult;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.List;
import java.util.UUID;
import java.util.Arrays;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.ServicePriority;

public final class AdvancementXpPlugin {
    private static final String CONFIG_RESOURCE = "advancement-keys.yml";
    private static final String LEGACY_CONFIG_RESOURCE = "advancement-xp.yml";
    private static final String MESSAGES_RESOURCE = "advancement-xp-messages.yml";
    private static final String LEADERBOARDS_RESOURCE = "leaderboards.yml";

    /**
     * Refused Challenge Key deposits allowed per claim before automatic
     * recovery stops retrying it. A refusal committed nothing, so it may be
     * retried, but a deterministic one (currency mismatch, Keyshop missing)
     * would otherwise loop every retry delay with two fsynced saves each time.
     */
    static final int MAX_REJECTED_CHALLENGE_DEPOSITS = 3;

    private final ShotzokCorePlugin plugin;
    /** Refused deposit attempts per Challenge claim operation, since startup. */
    private final java.util.Map<UUID, Integer> rejectedChallengeDeposits =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final File configFile;
    private final File messagesFile;
    private final File leaderboardsFile;
    private final File dataFolder;
    private AdvancementKeyConfigLoader keyConfigLoader;
    private YamlConfiguration config;
    private YamlConfiguration leaderboardsConfig;
    private PluginConfig pluginConfig;
    private Messages messages;
    private PlayerDataService playerDataService;
    private TopCache topCache;
    private org.bukkit.scheduler.BukkitTask topRefreshTask;
    private LevelService levelService;
    private RebirthService rebirthService;
    private RewardService rewardService;
    private FeedbackService feedbackService;
    private LevelMenu levelMenu;
    private LeaderboardMenu leaderboardMenu;
    private AdvancementListener advancementListener;
    private AdvancementXpExpansion placeholderExpansion;
    private AdvancementXpApiImpl advancementXpApi;
    private LevelCommand levelCommand;

    public AdvancementXpPlugin(ShotzokCorePlugin plugin) {
        this.plugin = plugin;
        this.configFile = new File(plugin.getDataFolder(), CONFIG_RESOURCE);
        this.messagesFile = new File(plugin.getDataFolder(), MESSAGES_RESOURCE);
        this.leaderboardsFile = new File(plugin.getDataFolder(), LEADERBOARDS_RESOURCE);
        this.dataFolder = new File(new File(plugin.getDataFolder(), "data"), "advancement-xp");
    }

    public void onEnable() {
        File legacyConfigFile = new File(
                plugin.getDataFolder(),
                LEGACY_CONFIG_RESOURCE);
        this.keyConfigLoader = new AdvancementKeyConfigLoader(
                configFile.toPath(),
                legacyConfigFile.toPath(),
                message -> getLogger().severe(message),
                () -> {
                    try (java.io.InputStream input = plugin.getResource(CONFIG_RESOURCE)) {
                        return input == null ? null : input.readAllBytes();
                    }
                });
        AdvancementKeyConfigLoader.LoadedConfig keyConfig =
                keyConfigLoader.loadInitial();
        this.config = keyConfig.yaml();
        if (keyConfig.converted()) {
            getLogger().info(
                    "Created advancement-keys.yml using XP/10; legacy "
                            + "AdvancementXP configuration was preserved.");
        }
        saveMessagesIfMissing();
        saveLeaderboardsIfMissing();
        migrateLegacyData();
        patchResourceDefaults(LEADERBOARDS_RESOURCE, leaderboardsFile);
        this.leaderboardsConfig = loadLeaderboardsInitial();
        applyLeaderboardsConfig(leaderboardsConfig);
        this.pluginConfig = new PluginConfig(
                getConfig(),
                keyConfig.rewards());
        this.messages = new Messages(loadStrictAuxConfig(
                messagesFile,
                MESSAGES_RESOURCE));
        this.playerDataService = new PlayerDataService(plugin, dataFolder);
        this.levelService = new LevelService(pluginConfig);
        this.rebirthService = new RebirthService(pluginConfig, playerDataService);
        this.topCache = new TopCache(playerDataService, levelService);
        this.rewardService = new RewardService(plugin, pluginConfig, messages, playerDataService);
        this.feedbackService = new FeedbackService(plugin, pluginConfig);
        this.levelMenu = new LevelMenu(plugin, pluginConfig, messages,
                playerDataService, levelService, rewardService, rebirthService);
        this.leaderboardMenu = new LeaderboardMenu(plugin, pluginConfig,
                playerDataService, levelService, topCache);
        levelMenu.setLeaderboardMenu(leaderboardMenu);
        leaderboardMenu.setLevelMenu(levelMenu);
        this.levelCommand = new LevelCommand(this, pluginConfig, messages,
                playerDataService, levelService, rewardService, feedbackService,
                levelMenu, leaderboardMenu, topCache);
        this.advancementListener = new AdvancementListener(
                pluginConfig, playerDataService, plugin);
        Bukkit.getPluginManager().registerEvents(advancementListener, plugin);
        Bukkit.getPluginManager().registerEvents(new PlayerDataListener(playerDataService), plugin);
        Bukkit.getPluginManager().registerEvents(levelMenu, plugin);
        Bukkit.getPluginManager().registerEvents(leaderboardMenu, plugin);
        getLogger().info(pluginConfig.keyRewardsEnabled()
                ? "Advancement levels and rebirths are retired; Advancement Key rewards are active."
                : "Advancement levels and rebirths are retired; Advancement Key rewards are disabled.");
    }

    public void onDisable() {
        if (placeholderExpansion != null) {
            placeholderExpansion.unregister();
        }
        if (advancementXpApi != null) {
            Bukkit.getServicesManager().unregister(AdvancementXpApi.class, advancementXpApi);
        }
        if (topRefreshTask != null) {
            topRefreshTask.cancel();
        }
        if (playerDataService != null) {
            playerDataService.shutdown();
        }
    }

    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        return levelCommand != null && levelCommand.onCommand(sender, command, label, args);
    }

    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        return levelCommand == null ? List.of() : levelCommand.onTabComplete(sender, command, label, args);
    }

    public boolean reloadPluginConfig() {
        YamlConfiguration leaderboardsCandidate;
        try {
            leaderboardsCandidate = loadValidatedLeaderboards();
        } catch (IOException exception) {
            getLogger().warning(
                    "leaderboards.yml reload rejected; the previous validated "
                            + "configuration remains active: "
                            + boundedReason(exception));
            return false;
        }
        if (!keyConfigLoader.reload()) {
            return false;
        }
        AdvancementKeyConfigLoader.LoadedConfig keyConfig =
                keyConfigLoader.active();
        this.config = keyConfig.yaml();
        this.leaderboardsConfig = leaderboardsCandidate;
        applyLeaderboardsConfig(leaderboardsConfig);
        this.pluginConfig = new PluginConfig(
                getConfig(),
                keyConfig.rewards());
        if (advancementListener != null) {
            advancementListener.setConfig(pluginConfig);
        }
        return true;
    }

    public CompletableFuture<Boolean> resetProgression(UUID uuid) {
        if (!Bukkit.isPrimaryThread()) {
            getLogger().severe(
                    "SECURITY: Refused AdvancementXP reset outside the "
                            + "Paper main thread for " + uuid + ".");
            return CompletableFuture.completedFuture(false);
        }
        return playerDataService.reset(uuid);
    }

    public CompletableFuture<Boolean> resetChallengeProgression(
            UUID resetId,
            UUID playerId
    ) {
        if (!Bukkit.isPrimaryThread()) {
            getLogger().severe(
                    "SECURITY: Refused idempotent Challenge reset outside "
                            + "the Paper main thread for " + playerId + ".");
            return CompletableFuture.completedFuture(false);
        }
        return playerDataService.resetChallengeProgression(
                resetId,
                playerId);
    }

    public boolean matchesChallengeAwardProof(
            org.bukkit.entity.Player player,
            Optional<ChallengeXpAwardExpectation> expectation
    ) {
        if (!Bukkit.isPrimaryThread()
                || playerDataService == null
                || player == null
                || !player.isOnline()) {
            return false;
        }
        ChallengeKeyAwardProof proof =
                playerDataService.get(player).challengeKeyAwardProof();
        if (!proof.valid()) {
            return false;
        }
        Optional<ChallengeXpAwardExpectation> expected =
                expectation == null ? Optional.empty() : expectation;
        if (expected.isEmpty()) {
            return proof.state() == ChallengeKeyAwardProof.State.NONE
                    && proof.sequence() == 0L
                    && proof.operationId().isEmpty()
                    && proof.receiptSha256Bytes().isEmpty();
        }
        ChallengeXpAwardExpectation value = expected.orElseThrow();
        return proof.state() == ChallengeKeyAwardProof.State.APPLIED
                && proof.sequence() == value.awardSequence()
                && proof.operationId().filter(
                value.operationId()::equals).isPresent()
                && MessageDigest.isEqual(
                proof.chainSha256Bytes(),
                value.awardChainSha256())
                && proof.receiptSha256Bytes()
                .filter(receipt -> MessageDigest.isEqual(
                        receipt,
                        value.awardReceiptSha256()))
                .isPresent();
    }

    /**
     * Applies one prepared Challenge XP award using the durable per-player
     * hash chain. This method must be entered on the Paper main thread, but its
     * returned future completes asynchronously after the player YAML
     * replacement is durable. Callers must never join it on the main thread.
     */
    public CompletableFuture<ChallengeXpAwardResult> applyChallengeAward(
            org.bukkit.entity.Player player,
            ChallengeXpAwardRequest request
    ) {
        if (!Bukkit.isPrimaryThread()) {
            return CompletableFuture.completedFuture(failedAward(
                    request,
                    ChallengeXpAwardStatus.CONFLICT,
                    "MAIN_THREAD_REQUIRED"));
        }
        if (playerDataService == null
                || player == null
                || !player.isOnline()
                || !player.getUniqueId().equals(request.playerId())) {
            return CompletableFuture.completedFuture(failedAward(
                    request,
                    ChallengeXpAwardStatus.STORAGE_UNAVAILABLE,
                    "PLAYER_NOT_AVAILABLE"));
        }

        PlayerData data = playerDataService.get(player);
        ChallengeKeyAwardProof proof = data.challengeKeyAwardProof();
        if (!proof.valid()) {
            getLogger().severe(
                    "SECURITY: Refused Challenge Key award for "
                            + request.playerId()
                            + " because its durable award proof is invalid.");
            return CompletableFuture.completedFuture(failedAward(
                    request,
                    ChallengeXpAwardStatus.CONFLICT,
                    "INVALID_STORED_AWARD_PROOF"));
        }

        if (proof.state() != ChallengeKeyAwardProof.State.NONE
                && proof.sequence() == request.awardSequence()) {
            boolean exactReplay = proof.operationId()
                    .filter(request.operationId()::equals)
                    .isPresent()
                    && Arrays.equals(
                    proof.chainSha256Bytes(),
                    request.awardChainSha256())
                    && proof.receiptSha256Bytes().isPresent();
            if (!exactReplay) {
                getLogger().severe(
                        "SECURITY: Conflicting Challenge Key award sequence "
                                + request.awardSequence() + " for "
                                + request.playerId() + ".");
                return CompletableFuture.completedFuture(failedAward(
                        request,
                        ChallengeXpAwardStatus.CONFLICT,
                        "CONFLICTING_AWARD_SEQUENCE"));
            }
            if (proof.state() == ChallengeKeyAwardProof.State.PENDING) {
                getLogger().severe("SECURITY: Challenge Key award "
                        + request.operationId() + " for " + request.playerId()
                        + " is in manual hold and will not be replayed automatically.");
                return CompletableFuture.completedFuture(failedAward(
                        request, ChallengeXpAwardStatus.CONFLICT,
                        "KEY_DELIVERY_MANUAL_HOLD"));
            }
            byte[] receipt = proof.receiptSha256Bytes().orElseThrow();
            return playerDataService.saveDurable(data).thenApply(saved ->
                    saved
                            ? successfulAward(
                            request,
                            ChallengeXpAwardStatus.ALREADY_APPLIED,
                            receipt,
                            Optional.empty())
                            : failedAward(
                            request,
                            ChallengeXpAwardStatus.STORAGE_UNAVAILABLE,
                            "PLAYER_DATA_SAVE_FAILED"));
        }

        boolean nextInChain;
        try {
            nextInChain = proof.sequence()
                    == Math.subtractExact(request.awardSequence(), 1L)
                    && Arrays.equals(
                    proof.chainSha256Bytes(),
                    request.previousChainSha256());
        } catch (ArithmeticException exception) {
            nextInChain = false;
        }
        if (!nextInChain) {
            getLogger().severe(
                    "SECURITY: Refused out-of-order Challenge XP award "
                            + request.awardSequence() + " for "
                            + request.playerId() + ".");
            return CompletableFuture.completedFuture(failedAward(
                    request,
                    ChallengeXpAwardStatus.CONFLICT,
                    "AWARD_CHAIN_MISMATCH"));
        }

        if (rejectedChallengeDeposits.getOrDefault(request.operationId(), 0)
                >= MAX_REJECTED_CHALLENGE_DEPOSITS) {
            // Already logged once when the limit was reached; nothing staged.
            return CompletableFuture.completedFuture(failedAward(
                    request, ChallengeXpAwardStatus.REJECTED,
                    "KEY_DEPOSIT_REJECTED"));
        }
        byte[] receipt = ChallengeXpAwardCodec.keyReceipt(request);
        data.setChallengeKeyAwardProof(ChallengeKeyAwardProof.pending(
                request.awardSequence(),
                request.awardChainSha256(),
                request.operationId(),
                receipt));
        ChallengeKeyAwardProof previousProof = proof;
        return playerDataService.saveDurable(data).thenCompose(staged ->
                onMainThread(() -> {
            if (!staged) {
                data.setChallengeKeyAwardProof(previousProof);
                return CompletableFuture.completedFuture(failedAward(
                        request, ChallengeXpAwardStatus.STORAGE_UNAVAILABLE,
                        "KEY_DELIVERY_STAGE_FAILED"));
            }
            return plugin.depositKeys(request.playerId(), plugin.keyCurrency(),
                    request.adjustedXp())
                    .handle((outcome, failure) -> failure != null || outcome == null
                            ? KeyDepositResult.UNKNOWN
                            : outcome)
                    .thenCompose(deposited ->
                    onMainThread(() -> {
                if (deposited == KeyDepositResult.UNKNOWN) {
                    /*
                     * The provider may have committed (timeout, error after
                     * commit). The durable PENDING proof stays exactly as
                     * staged: every replay of this claim then stops at the
                     * manual-hold branch above instead of depositing again.
                     */
                    getLogger().severe("SECURITY: Challenge Key deposit for claim "
                            + request.operationId() + " (" + request.adjustedXp()
                            + " Keys to " + request.playerId() + ") has an unknown outcome;"
                            + " durable pending hold retained. Check the Keys balance and"
                            + " resolve it manually.");
                    return CompletableFuture.completedFuture(failedAward(
                            request, ChallengeXpAwardStatus.CONFLICT,
                            "KEY_DELIVERY_MANUAL_HOLD"));
                }
                if (deposited != KeyDepositResult.APPLIED) {
                    data.setChallengeKeyAwardProof(previousProof);
                    return playerDataService.saveDurable(data).thenCompose(rolledBack ->
                            onMainThread(() -> {
                        if (!rolledBack) {
                            data.setChallengeKeyAwardProof(ChallengeKeyAwardProof.pending(
                                    request.awardSequence(), request.awardChainSha256(),
                                    request.operationId(), receipt));
                            getLogger().severe("SECURITY: Failed Challenge Key deposit rollback for "
                                    + request.operationId() + "; durable pending hold retained.");
                            return CompletableFuture.completedFuture(failedAward(request,
                                    ChallengeXpAwardStatus.CONFLICT,
                                    "KEY_DELIVERY_MANUAL_HOLD"));
                        }
                        int attempts = rejectedChallengeDeposits.merge(
                                request.operationId(), 1, Integer::sum);
                        if (attempts < MAX_REJECTED_CHALLENGE_DEPOSITS) {
                            return CompletableFuture.completedFuture(failedAward(request,
                                    ChallengeXpAwardStatus.STORAGE_UNAVAILABLE,
                                    "KEY_DEPOSIT_FAILED"));
                        }
                        if (attempts == MAX_REJECTED_CHALLENGE_DEPOSITS) {
                            getLogger().warning("Challenge Key deposit for claim "
                                    + request.operationId() + " (" + request.adjustedXp()
                                    + " Keys to " + request.playerId() + ") was refused "
                                    + attempts + " times; automatic retries stopped. Check that"
                                    + " Keyshop and ExcellentEconomy are loaded and that the"
                                    + " keyshop.yml currency exists, then restart; the claim"
                                    + " stays prepared and nothing was paid.");
                        }
                        return CompletableFuture.completedFuture(failedAward(request,
                                ChallengeXpAwardStatus.REJECTED,
                                "KEY_DEPOSIT_REJECTED"));
                            }));
                }
                rejectedChallengeDeposits.remove(request.operationId());
                data.setChallengeKeyAwardProof(ChallengeKeyAwardProof.applied(
                        request.awardSequence(), request.awardChainSha256(),
                        request.operationId(), receipt));
                return playerDataService.saveDurable(data).thenCompose(finalized ->
                        onMainThread(() -> {
                    if (!finalized) {
                        data.setChallengeKeyAwardProof(ChallengeKeyAwardProof.pending(
                                request.awardSequence(), request.awardChainSha256(),
                                request.operationId(), receipt));
                        getLogger().severe("SECURITY: Keys were deposited for Challenge claim "
                                + request.operationId() + " but its receipt was not durable; manual hold retained.");
                        return CompletableFuture.completedFuture(failedAward(
                                request, ChallengeXpAwardStatus.CONFLICT,
                                "KEY_DELIVERY_MANUAL_HOLD"));
                    }
                    return CompletableFuture.completedFuture(successfulAward(
                            request, ChallengeXpAwardStatus.APPLIED,
                            receipt, Optional.empty()));
                        }));
                    }));
                }));
    }

    public void sendChallengeAwardFeedback(
            org.bukkit.entity.Player player,
            ChallengeXpAwardResult result
    ) {
        if (!Bukkit.isPrimaryThread()) {
            throw new IllegalStateException(
                    "Challenge XP feedback must run on the Paper main thread.");
        }
        // The Challenge module sends the configurable claimed-Keys message.
    }

    public long effectiveChallengeXp(org.bukkit.entity.Player player, long xp) {
        return xp;
    }

    public double xpMultiplier(org.bukkit.entity.Player player) {
        return 1D;
    }

    private <T> CompletableFuture<T> onMainThread(
            java.util.function.Supplier<CompletableFuture<T>> action
    ) {
        if (Bukkit.isPrimaryThread()) {
            return action.get();
        }
        CompletableFuture<T> result = new CompletableFuture<>();
        Bukkit.getScheduler().runTask(plugin, () -> {
            try {
                action.get().whenComplete((value, failure) -> {
                    if (failure == null) {
                        result.complete(value);
                    } else {
                        result.completeExceptionally(failure);
                    }
                });
            } catch (RuntimeException exception) {
                result.completeExceptionally(exception);
            }
        });
        return result;
    }

    public PluginConfig pluginConfig() {
        return pluginConfig;
    }

    public java.util.List<com.shotzok.advancementxp.gui.LeaderboardEntry> publicLeaderboard(String id) {
        return leaderboardMenu == null ? java.util.List.of() : leaderboardMenu.publicEntries(id);
    }

    public Messages messages() {
        return messages;
    }

    public Logger getLogger() {
        return plugin.getLogger();
    }

    public String version() {
        return plugin.getPluginMeta().getVersion();
    }

    private YamlConfiguration getConfig() {
        return config;
    }

    private void applyLeaderboardsConfig(YamlConfiguration leaderboards) {
        for (String path : List.of("leaderboards-menu", "top-gui")) {
            ConfigurationSection section = leaderboards.getConfigurationSection(path);
            if (section == null) {
                continue;
            }
            config.set(path, null);
            copyValues(config, section, path);
        }
    }

    private void copyValues(ConfigurationSection target, ConfigurationSection source, String path) {
        for (String key : source.getKeys(false)) {
            String childPath = path.isEmpty() ? key : path + "." + key;
            if (source.isConfigurationSection(key)) {
                copyValues(target, source.getConfigurationSection(key), childPath);
                continue;
            }
            target.set(childPath, source.get(key));
        }
    }

    private void saveMessagesIfMissing() {
        if (messagesFile.exists()) {
            return;
        }
        File legacyMessages = new File("plugins/AdvancementXP/messages.yml");
        if (legacyMessages.isFile()) {
            try {
                StrictYamlConfigLoader.LoadedYaml legacy =
                        StrictYamlConfigLoader.load(legacyMessages.toPath());
                AtomicConfigWriter.writeUtf8(
                        messagesFile.toPath(),
                        legacy.raw());
                getLogger().info(
                        "Migrated advancement-xp-messages.yml from AdvancementXP.");
            } catch (IOException exception) {
                getLogger().warning(
                        "Could not migrate advancement-xp-messages.yml: "
                                + boundedReason(exception));
            }
            return;
        }
        writeBundledResource(MESSAGES_RESOURCE, messagesFile);
    }

    private void saveLeaderboardsIfMissing() {
        if (leaderboardsFile.exists()) {
            return;
        }
        ConfigurationSection existingMenu =
                config.getConfigurationSection("leaderboards-menu");
        if (existingMenu != null) {
            YamlConfiguration leaderboards = new YamlConfiguration();
            copyValues(leaderboards, existingMenu, "leaderboards-menu");
            ConfigurationSection existingTop =
                    config.getConfigurationSection("top-gui");
            if (existingTop != null) {
                copyValues(leaderboards, existingTop, "top-gui");
            }
            try {
                String serialized = leaderboards.saveToString();
                StrictYamlConfigLoader.parse(
                        "generated leaderboards.yml",
                        serialized);
                AtomicConfigWriter.writeUtf8(
                        leaderboardsFile.toPath(),
                        serialized);
                getLogger().info("Created leaderboards.yml from existing advancement-xp.yml leaderboard menu.");
                return;
            } catch (IOException exception) {
                getLogger().warning("Could not create leaderboards.yml from existing config: " + exception.getMessage());
                return;
            }
        }
        writeBundledResource(LEADERBOARDS_RESOURCE, leaderboardsFile);
    }

    private void migrateLegacyData() {
        if (!dataFolder.exists() && !dataFolder.mkdirs()) {
            getLogger().warning("Could not create AdvancementXP data folder.");
        }
        File target = new File(dataFolder, "players");
        if (target.exists()) {
            return;
        }
        File legacyPlayers = new File("plugins/AdvancementXP/players");
        if (legacyPlayers.isDirectory()) {
            copyDirectory(legacyPlayers, target);
            getLogger().info("Migrated AdvancementXP player data.");
        }
    }

    private void patchResourceDefaults(String resourcePath, File file) {
        if (!file.exists()) {
            writeBundledResource(resourcePath, file);
            return;
        }

        try {
            YamlConfiguration current =
                    StrictYamlConfigLoader.load(file.toPath()).yaml();
            YamlConfiguration defaults =
                    bundledResource(resourcePath).yaml();
            if (resourcePath.equals(LEADERBOARDS_RESOURCE)) {
                LeaderboardConfigValidation.validate(current);
                LeaderboardConfigValidation.validate(defaults);
            }
            List<String> ownerManagedEntries = resourcePath.equals(CONFIG_RESOURCE)
                    ? List.of("level-rewards.levels")
                    : resourcePath.equals(LEADERBOARDS_RESOURCE)
                    ? List.of("leaderboards-menu.entries", "top-gui")
                    : List.of();
            boolean changed = removeArchivedQuestDefaults(current, resourcePath);
            if (resourcePath.equals(CONFIG_RESOURCE)
                    || resourcePath.equals(LEADERBOARDS_RESOURCE)) {
                changed |= migrateLegacyLeaderboardLayout(current);
            }
            if (resourcePath.equals(LEADERBOARDS_RESOURCE)
                    && current.getInt("config-migrations.phase8", 0) < 1) {
                if (!current.contains("leaderboards-menu.entries.money")) {
                    int moneySlot = phase8MoneySlot(current);
                    if (moneySlot >= 0) {
                        current.set(
                                "leaderboards-menu.entries.money",
                                defaults.get("leaderboards-menu.entries.money"));
                        current.set(
                                "leaderboards-menu.entries.money.slot",
                                moneySlot);
                    }
                }
                List<Integer> slots = new java.util.ArrayList<>(
                        current.getIntegerList("leaderboards-menu.entry-slots"));
                int moneySlot = current.getInt(
                        "leaderboards-menu.entries.money.slot", -1);
                if (moneySlot >= 0 && !slots.contains(moneySlot)) {
                    slots.add(Math.min(3, slots.size()), moneySlot);
                    current.set("leaderboards-menu.entry-slots", slots);
                }
                current.set("config-migrations.phase8", 1);
                changed = true;
            }
            if (resourcePath.equals(LEADERBOARDS_RESOURCE)
                    && current.getInt(
                    "config-migrations.result-head-values", 0) < 1) {
                ConfigurationSection defaultTop =
                        defaults.getConfigurationSection("top-gui");
                if (defaultTop != null) {
                    if (!current.isConfigurationSection("top-gui")) {
                        current.set("top-gui", defaults.get("top-gui"));
                        changed = true;
                    } else {
                        changed |= copyMissing(
                                current, defaultTop, "top-gui", List.of());
                    }
                }
                current.set("config-migrations.result-head-values", 1);
                changed = true;
            }
            if (resourcePath.equals(LEADERBOARDS_RESOURCE)
                    && current.getBoolean(
                            "leaderboards-menu.entries.levels.enabled", false)) {
                current.set("leaderboards-menu.entries.levels.enabled", false);
                current.set("config-migrations.progression-retirement", 1);
                changed = true;
            }
            changed |= copyMissing(current, defaults, "", ownerManagedEntries);
            if (changed) {
                String serialized = current.saveToString();
                StrictYamlConfigLoader.parse(
                        "updated " + resourcePath,
                        serialized);
                if (resourcePath.equals(LEADERBOARDS_RESOURCE)) {
                    LeaderboardConfigValidation.validate(current);
                }
                ConfigBackups.backupRequired(plugin, file);
                AtomicConfigWriter.writeUtf8(file.toPath(), serialized);
                StrictYamlConfigLoader.LoadedYaml written =
                        StrictYamlConfigLoader.load(file.toPath());
                if (!written.raw().equals(serialized)) {
                    throw new IOException(
                            resourcePath + " write did not verify.");
                }
                if (resourcePath.equals(LEADERBOARDS_RESOURCE)) {
                    LeaderboardConfigValidation.validate(written.yaml());
                }
                getLogger().info("Updated " + resourcePath + " with missing default options.");
            }
        } catch (IOException exception) {
            getLogger().warning("Could not update " + resourcePath
                    + " defaults; the existing file was retained: "
                    + boundedReason(exception));
        }
    }

    private void writeBundledResource(String resourcePath, File target) {
        try {
            StrictYamlConfigLoader.LoadedYaml bundled =
                    bundledResource(resourcePath);
            AtomicConfigWriter.writeUtf8(target.toPath(), bundled.raw());
        } catch (IOException exception) {
            getLogger().warning("Could not create " + resourcePath + ": "
                    + boundedReason(exception));
        }
    }

    private StrictYamlConfigLoader.LoadedYaml bundledResource(
            String resourcePath
    ) throws IOException {
        try (InputStream input = plugin.getResource(resourcePath)) {
            if (input == null) {
                throw new IOException(
                        "Bundled resource is missing: " + resourcePath);
            }
            String raw = decodeUtf8(input.readAllBytes(), resourcePath);
            return StrictYamlConfigLoader.parse(resourcePath, raw);
        }
    }

    private static String decodeUtf8(byte[] bytes, String label)
            throws IOException {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException exception) {
            throw new IOException(label + " is not valid UTF-8.", exception);
        }
    }

    private YamlConfiguration loadStrictAuxConfig(File file, String label) {
        try {
            return StrictYamlConfigLoader.load(file.toPath()).yaml();
        } catch (IOException exception) {
            getLogger().warning(label
                    + " was rejected and will not be activated: "
                    + boundedReason(exception));
            return new YamlConfiguration();
        }
    }

    private YamlConfiguration loadLeaderboardsInitial() {
        try {
            return loadValidatedLeaderboards();
        } catch (IOException exception) {
            throw new IllegalStateException(
                    "leaderboards.yml could not be validated.", exception);
        }
    }

    private YamlConfiguration loadValidatedLeaderboards()
            throws IOException {
        YamlConfiguration candidate = StrictYamlConfigLoader.load(
                leaderboardsFile.toPath()).yaml();
        return LeaderboardConfigValidation.validate(candidate);
    }

    private static String boundedReason(IOException exception) {
        String message = exception.getMessage();
        if (message == null || message.isBlank()) {
            return exception.getClass().getSimpleName();
        }
        String singleLine = message.replace('\r', ' ').replace('\n', ' ');
        return singleLine.length() <= 240
                ? singleLine
                : singleLine.substring(0, 240) + "...";
    }

    static boolean migrateLegacyLeaderboardLayout(YamlConfiguration current) {
        if (current.getInt("config-migrations.leaderboard-six-row", 0) >= 1) {
            return false;
        }
        List<Integer> legacySlots = List.of(10, 11, 12, 13, 14, 15, 16);
        boolean legacyLayout = current.getInt("top-gui.size", 27) == 27
                && current.getInt("top-gui.previous-slot", 18) == 18
                && current.getInt("top-gui.next-slot", 26) == 26
                && current.getInt("top-gui.own-slot", 22) == 22
                && current.getIntegerList("top-gui.slots").equals(legacySlots);
        if (legacyLayout) {
            current.set("top-gui.size", 54);
            current.set("top-gui.previous-slot", 45);
            current.set("top-gui.next-slot", 53);
            current.set("top-gui.own-slot", 49);
            current.set(
                    "top-gui.slots",
                    java.util.stream.IntStream.range(0, 45).boxed().toList());
        }
        current.set("config-migrations.leaderboard-six-row", 1);
        return true;
    }

    private int phase8MoneySlot(YamlConfiguration current) {
        java.util.Set<Integer> used = new java.util.HashSet<>();
        ConfigurationSection entries = current.getConfigurationSection(
                "leaderboards-menu.entries");
        if (entries != null) {
            for (String entry : entries.getKeys(false)) {
                used.add(current.getInt(
                        "leaderboards-menu.entries." + entry + ".slot", -1));
            }
        }
        if (!used.contains(13)) {
            return 13;
        }
        for (int candidate : current.getIntegerList(
                "leaderboards-menu.entry-slots")) {
            if (candidate >= 0 && candidate < 54 && !used.contains(candidate)) {
                getLogger().warning(
                        "Money leaderboard slot 13 is occupied; using safe slot "
                                + candidate + ".");
                return candidate;
            }
        }
        int menuSize = Math.max(9, Math.min(54,
                ((current.getInt("leaderboards-menu.size", 27) + 8) / 9) * 9));
        int backSlot = current.getInt("leaderboards-menu.back-slot", 22);
        for (int candidate = 0; candidate < menuSize; candidate++) {
            if (candidate != backSlot && !used.contains(candidate)) {
                getLogger().warning(
                        "Money leaderboard slot 13 is occupied; using safe slot "
                                + candidate + ".");
                return candidate;
            }
        }
        getLogger().warning(
                "No collision-free Money leaderboard slot exists; "
                        + "the Money entry remains absent until the owner repairs the layout.");
        return -1;
    }

    private ChallengeXpAwardResult successfulAward(
            ChallengeXpAwardRequest request,
            ChallengeXpAwardStatus status,
            byte[] receipt,
            Optional<com.shotzok.advancementxp.service.LevelChangeResult> change
    ) {
        return new ChallengeXpAwardResult(
                status,
                request.operationId(),
                request.awardSequence(),
                request.awardChainSha256(),
                Optional.of(receipt),
                change,
                "");
    }

    private ChallengeXpAwardResult failedAward(
            ChallengeXpAwardRequest request,
            ChallengeXpAwardStatus status,
            String failureCode
    ) {
        return new ChallengeXpAwardResult(
                status,
                request.operationId(),
                request.awardSequence(),
                request.awardChainSha256(),
                Optional.empty(),
                Optional.empty(),
                failureCode);
    }

    static boolean removeArchivedQuestDefaults(YamlConfiguration current, String resourcePath) {
        List<String> paths;
        if (resourcePath.equals(CONFIG_RESOURCE)
                || resourcePath.equals(LEGACY_CONFIG_RESOURCE)) {
            paths = List.of(
                    "daily-quests",
                    "gui.quests-slot",
                    "gui.quests-item",
                    "rebirth.xp-multiplier.sources.daily-quests");
        } else if (resourcePath.equals(MESSAGES_RESOURCE)) {
            paths = List.of(
                    "quest-admin-usage",
                    "quest-admin-not-found",
                    "quest-admin-completed",
                    "quest-admin-reset");
        } else {
            return false;
        }
        boolean changed = false;
        for (String path : paths) {
            if (current.contains(path)) {
                current.set(path, null);
                changed = true;
            }
        }
        return changed;
    }

    private boolean copyMissing(
            ConfigurationSection current,
            ConfigurationSection defaults,
            String path,
            List<String> ownerManagedEntries
    ) {
        boolean changed = false;
        for (String key : defaults.getKeys(false)) {
            String childPath = path.isEmpty() ? key : path + "." + key;
            if (!current.contains(childPath)) {
                if (!ConfigMergePolicy.mayRestoreMissingChild(path, childPath, ownerManagedEntries)) {
                    continue;
                }
                current.set(childPath, defaults.get(key));
                changed = true;
                continue;
            }
            if (defaults.isConfigurationSection(key) && current.isConfigurationSection(childPath)) {
                changed |= copyMissing(current, defaults.getConfigurationSection(key), childPath, ownerManagedEntries);
            }
        }
        return changed;
    }

    private void copyDirectory(File source, File target) {
        try {
            Files.walk(source.toPath()).forEach(path -> {
                File destination = target.toPath().resolve(source.toPath().relativize(path)).toFile();
                if (Files.isDirectory(path)) {
                    if (!destination.exists() && !destination.mkdirs()) {
                        getLogger().warning("Could not create folder " + destination.getPath() + ".");
                    }
                    return;
                }
                copyFile(path.toFile(), destination);
            });
        } catch (IOException exception) {
            getLogger().warning("Could not migrate " + source.getPath() + ": " + exception.getMessage());
        }
    }

    private void copyFile(File source, File target) {
        try {
            File parent = target.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                getLogger().warning("Could not create folder for " + target.getPath() + ".");
                return;
            }
            Files.copy(source.toPath(), target.toPath(), StandardCopyOption.COPY_ATTRIBUTES);
        } catch (IOException exception) {
            getLogger().warning("Could not migrate " + source.getPath() + ": " + exception.getMessage());
        }
    }
}
