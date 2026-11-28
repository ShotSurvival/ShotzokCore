package com.shotzok.freekeys;

import com.shotzok.core.CommunicationConfigValidation;
import com.shotzok.core.OwnerConfigLoader;
import com.shotzok.core.OwnerConfigProfile;
import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.text.ConfigText;
import com.shotzok.keyshop.LegacyKeyCurrencySetting;
import io.papermc.paper.event.player.AsyncChatEvent;
import java.io.File;
import java.io.IOException;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Statistic;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

public final class ShotzokFreeKeysPlugin implements Listener {
    private static final String CONFIG_RESOURCE = "free-keys.yml";
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();
    private static final long MIN_DURATION_MILLIS = 60_000L;
    private static final long MAX_DURATION_MILLIS = 31_536_000_000L;

    private final ShotzokCorePlugin plugin;
    private final File dataFile;
    private final OwnerConfigLoader configLoader;
    private final Map<UUID, FreeKeysDraft> drafts = new ConcurrentHashMap<>();
    private final Map<UUID, PendingInput> pendingInputs = new ConcurrentHashMap<>();
    private final LegacyKeyCurrencySetting legacyCurrency;
    private YamlConfiguration config;
    private FreeKeysCampaignManager manager;
    private FreeKeysAdminMenu menu;

    public ShotzokFreeKeysPlugin(ShotzokCorePlugin plugin) {
        this.plugin = plugin;
        this.legacyCurrency = new LegacyKeyCurrencySetting(
                "free-keys.yml campaign.currency",
                message -> plugin.getLogger().warning(message));
        this.dataFile = new File(new File(plugin.getDataFolder(), "data"), "free-keys.yml");
        this.configLoader = new OwnerConfigLoader(
                plugin,
                OwnerConfigProfile.FREE_KEYS,
                FreeKeysConfigMigration::migrate);
    }

    public void onEnable() {
        try {
            this.config = configLoader.loadInitialValidated(
                    ShotzokFreeKeysPlugin::validateConfig);
        } catch (IOException | RuntimeException exception) {
            this.config = null;
            plugin.getLogger().log(
                    Level.SEVERE,
                    "Free Keys is unavailable because free-keys.yml failed validation.",
                    exception);
            return;
        }
        this.manager = new FreeKeysCampaignManager(
                new FreeKeysStore(dataFile, plugin.getLogger()),
                plugin.getLogger());
        this.menu = new FreeKeysAdminMenu(this);
        Bukkit.getPluginManager().registerEvents(this, plugin);
        Bukkit.getPluginManager().registerEvents(menu, plugin);
        // Keyshop is enabled first, so a stale campaign.currency is reported
        // at startup rather than on the first claim.
        keyCurrency();
    }

    /**
     * The currency every claim pays in: the one Keys currency
     * ({@link ShotzokCorePlugin#keyCurrency()}). {@code campaign.currency} and
     * the id stored on each campaign are kept for the record and ignored.
     */
    private String keyCurrency() {
        return legacyCurrency.resolve(
                config.getString("campaign.currency"),
                plugin.keyCurrency());
    }

    public void onDisable() {
        drafts.clear();
        pendingInputs.clear();
    }

    public boolean onCommand(CommandSender sender, String[] args) {
        if (config == null || manager == null) {
            return true;
        }
        if (!(sender instanceof Player player)) {
            message(sender, "player-only", Map.of());
            return true;
        }
        if (!player.hasPermission("shotzokcore.freekeys.use")) {
            message(player, "no-permission", Map.of());
            return true;
        }
        if (args.length > 0) {
            message(player, "usage", Map.of());
            return true;
        }

        UUID playerId = player.getUniqueId();
        FreeKeysClaimContext context = new FreeKeysClaimContext(
                playerId,
                player.getName(),
                player.getFirstPlayed(),
                Math.max(0L, player.getStatistic(Statistic.PLAY_ONE_MINUTE) / 20L),
                player.hasPermission("shotzokcore.freekeys.eligibility-bypass"));
        FreeKeysCampaign campaign = manager.activeCampaign(System.currentTimeMillis());
        String currency = keyCurrency();
        long reward = campaign == null ? 0L : campaign.rewardKeys();
        FreeKeysClaimResult result = manager.claim(
                context,
                System.currentTimeMillis(),
                () -> plugin.keyCurrencyAvailable(currency),
                () -> plugin.depositKeys(player, currency, reward));
        sendClaimResult(player, result, context.playtimeSeconds());
        if (result.successful()) {
            plugin.getLogger().info("[FreeKeys] " + player.getName() + " claimed "
                    + result.campaign().rewardKeys() + " keys from campaign "
                    + result.campaign().internalName() + ".");
        }
        return true;
    }

    public void openAdmin(Player player) {
        if (config == null || manager == null || menu == null) {
            return;
        }
        if (!canAdmin(player)) {
            message(player, "admin-session-required", Map.of());
            player.closeInventory();
            return;
        }
        menu.openOverview(player);
    }

    boolean canAdmin(Player player) {
        return player.hasPermission("shotzokcore.freekeys.admin")
                && plugin.adminPanelAccessVerified(player);
    }

    void backToAdminPanel(Player player) {
        plugin.openAdminPanel(player);
    }

    FreeKeysCampaignManager manager() {
        return manager;
    }

    YamlConfiguration config() {
        return config;
    }

    FreeKeysDraft draft(Player player) {
        return drafts.computeIfAbsent(player.getUniqueId(), ignored -> new FreeKeysDraft(
                Math.max(1L, config.getLong("campaign.defaults.reward-keys", 500L)),
                0L,
                Math.max(MIN_DURATION_MILLIS,
                        config.getLong("campaign.defaults.duration-seconds", 259_200L) * 1_000L),
                enumValue(
                        FreeKeysEligibility.class,
                        config.getString("campaign.defaults.eligibility"),
                        FreeKeysEligibility.MAX_PLAYTIME),
                Math.max(0L, config.getLong("campaign.defaults.new-player-window-seconds", 0L)),
                Math.max(1L, config.getLong("campaign.defaults.maximum-playtime-seconds", 3_600L)),
                Math.max(0, config.getInt("campaign.defaults.maximum-claims", 0)),
                enumValue(
                        FreeKeysClaimFrequency.class,
                        config.getString("campaign.defaults.claim-frequency"),
                        FreeKeysClaimFrequency.LIFETIME)));
    }

    void discardDraft(Player player) {
        drafts.remove(player.getUniqueId());
    }

    FreeKeysCampaignManager.CreateResult create(Player player) {
        FreeKeysDraft draft = draft(player);
        FreeKeysCampaign campaign;
        try {
            campaign = draft.campaign(
                    player.getName(),
                    keyCurrency(),
                    System.currentTimeMillis());
        } catch (IllegalArgumentException | ArithmeticException exception) {
            message(player, "invalid-draft", Map.of("error", exception.getMessage()));
            return FreeKeysCampaignManager.CreateResult.STORAGE_ERROR;
        }
        FreeKeysCampaignManager.CreateResult result = manager.create(campaign, System.currentTimeMillis());
        if (result == FreeKeysCampaignManager.CreateResult.CREATED) {
            drafts.remove(player.getUniqueId());
            plugin.auditAdminAction(player, "freekeys-create", campaign.internalName());
            message(player, "campaign-created", replacements(campaign));
        } else {
            String key = switch (result) {
                case CAMPAIGN_ALREADY_RUNNING -> "campaign-already-running";
                case DUPLICATE_NAME -> "campaign-name-exists";
                case STORAGE_ERROR -> "storage-error";
                case CREATED -> "campaign-created";
            };
            message(player, key, Map.of());
        }
        return result;
    }

    boolean stop(Player player) {
        FreeKeysCampaign current = manager.currentCampaign();
        boolean stopped = manager.stopCurrent(System.currentTimeMillis());
        if (stopped && current != null) {
            plugin.auditAdminAction(player, "freekeys-stop", current.internalName());
            message(player, "campaign-stopped", replacements(current));
        } else {
            message(player, "campaign-action-failed", Map.of());
        }
        return stopped;
    }

    void beginInput(Player player, InputType type, UUID campaignId) {
        if (!canAdmin(player)) {
            message(player, "admin-session-required", Map.of());
            return;
        }
        pendingInputs.put(player.getUniqueId(), new PendingInput(type, campaignId));
        player.closeInventory();
        message(player, type.promptKey, Map.of());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncChatEvent event) {
        PendingInput input = pendingInputs.remove(event.getPlayer().getUniqueId());
        if (input == null) {
            return;
        }
        event.setCancelled(true);
        String value = PLAIN.serialize(event.message()).trim();
        Bukkit.getScheduler().runTask(plugin, () -> acceptInput(event.getPlayer(), input, value));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        pendingInputs.remove(event.getPlayer().getUniqueId());
        drafts.remove(event.getPlayer().getUniqueId());
    }

    private void acceptInput(Player player, PendingInput input, String value) {
        if (!canAdmin(player)) {
            message(player, "admin-session-required", Map.of());
            return;
        }
        if (value.equalsIgnoreCase("cancel")) {
            message(player, "input-cancelled", Map.of());
            reopen(player, input);
            return;
        }
        FreeKeysDraft draft = draft(player);
        boolean accepted = switch (input.type) {
            case INTERNAL_NAME -> acceptName(player, draft, value);
            case REWARD -> acceptReward(player, draft, value);
            case DURATION -> acceptDuration(player, draft, value);
            case MAXIMUM_CLAIMS -> acceptMaximumClaims(player, draft, value);
            case NEW_PLAYER_WINDOW -> acceptNewPlayerWindow(player, draft, value);
            case MAXIMUM_PLAYTIME -> acceptMaximumPlaytime(player, draft, value);
            case START -> acceptStart(player, draft, value);
            case EXTEND -> acceptExtension(player, value);
        };
        if (accepted) {
            reopen(player, input);
        } else {
            pendingInputs.put(player.getUniqueId(), input);
        }
    }

    private boolean acceptName(Player player, FreeKeysDraft draft, String value) {
        if (!value.matches("[A-Za-z0-9_-]{3,48}")) {
            message(player, "input-invalid-name", Map.of());
            return false;
        }
        draft.internalName = value;
        return true;
    }

    private boolean acceptReward(Player player, FreeKeysDraft draft, String value) {
        long parsed = positiveLong(value);
        long maximum = Math.max(1L, config.getLong("campaign.limits.maximum-reward-keys", 1_000_000L));
        if (parsed <= 0L || parsed > maximum) {
            message(player, "input-invalid-reward", Map.of("maximum", String.valueOf(maximum)));
            return false;
        }
        draft.rewardKeys = parsed;
        return true;
    }

    private boolean acceptDuration(Player player, FreeKeysDraft draft, String value) {
        long parsed = FreeKeysDuration.parseMillis(value);
        if (parsed < MIN_DURATION_MILLIS || parsed > MAX_DURATION_MILLIS) {
            message(player, "input-invalid-duration", Map.of());
            return false;
        }
        draft.durationMillis = parsed;
        return true;
    }

    private boolean acceptMaximumClaims(Player player, FreeKeysDraft draft, String value) {
        if (isDisabled(value) || value.equalsIgnoreCase("unlimited")) {
            draft.maximumClaims = 0;
            return true;
        }
        long parsed = positiveLong(value);
        if (parsed <= 0L || parsed > 1_000_000L) {
            message(player, "input-invalid-maximum-claims", Map.of());
            return false;
        }
        draft.maximumClaims = (int) parsed;
        return true;
    }

    private boolean acceptNewPlayerWindow(Player player, FreeKeysDraft draft, String value) {
        if (isDisabled(value)) {
            draft.newPlayerWindowSeconds = 0L;
            return true;
        }
        long parsed = FreeKeysDuration.parseMillis(value);
        if (parsed < MIN_DURATION_MILLIS || parsed > MAX_DURATION_MILLIS) {
            message(player, "input-invalid-duration", Map.of());
            return false;
        }
        draft.newPlayerWindowSeconds = parsed / 1_000L;
        return true;
    }

    private boolean acceptMaximumPlaytime(Player player, FreeKeysDraft draft, String value) {
        long parsed = FreeKeysDuration.parseMillis(value);
        if (parsed < MIN_DURATION_MILLIS || parsed > MAX_DURATION_MILLIS) {
            message(player, "input-invalid-duration", Map.of());
            return false;
        }
        draft.maximumPlaytimeSeconds = parsed / 1_000L;
        return true;
    }

    private boolean acceptStart(Player player, FreeKeysDraft draft, String value) {
        long now = System.currentTimeMillis();
        long parsed = FreeKeysDuration.parseStartMillis(value, now, ZoneId.systemDefault());
        if (parsed < now - 5_000L || parsed > now + MAX_DURATION_MILLIS) {
            message(player, "input-invalid-start", Map.of());
            return false;
        }
        draft.startsAtMillis = value.equalsIgnoreCase("now") ? 0L : parsed;
        return true;
    }

    private boolean acceptExtension(Player player, String value) {
        long parsed = FreeKeysDuration.parseMillis(value);
        if (parsed < MIN_DURATION_MILLIS || parsed > MAX_DURATION_MILLIS
                || !manager.extendCurrent(parsed, System.currentTimeMillis())) {
            message(player, "input-invalid-extension", Map.of());
            return false;
        }
        FreeKeysCampaign campaign = manager.currentCampaign();
        plugin.auditAdminAction(player, "freekeys-extend",
                campaign == null ? value : campaign.internalName() + " +" + value);
        message(player, "campaign-extended", campaign == null ? Map.of() : replacements(campaign));
        return true;
    }

    private void reopen(Player player, PendingInput input) {
        if (input.type == InputType.EXTEND && input.campaignId != null) {
            menu.openDetails(player, input.campaignId);
        } else {
            menu.openCreate(player);
        }
    }

    private void sendClaimResult(Player player, FreeKeysClaimResult result, long playtimeSeconds) {
        FreeKeysCampaign campaign = result.campaign();
        Map<String, String> values = campaign == null
                ? Map.of()
                : Map.of(
                        "keys", String.valueOf(campaign.rewardKeys()),
                        "campaign", campaign.internalName(),
                        "playtime", FreeKeysDuration.formatElapsedSeconds(playtimeSeconds),
                        "maximum_playtime", FreeKeysDuration.formatSeconds(campaign.maximumPlaytimeSeconds()));
        String key = switch (result.status()) {
            case SUCCESS -> "claim-success";
            case NO_ACTIVE_CAMPAIGN -> "no-active-campaign";
            case NOT_NEW_PLAYER -> "not-new-player";
            case NEW_PLAYER_WINDOW_EXPIRED -> "new-player-window-expired";
            case TOO_MUCH_PLAYTIME -> "too-much-playtime";
            case ALREADY_CLAIMED -> "already-claimed";
            case MAXIMUM_CLAIMS_REACHED -> "maximum-claims-reached";
            case ECONOMY_UNAVAILABLE -> "economy-unavailable";
            case STORAGE_ERROR -> "storage-error";
        };
        message(player, key, values);
    }

    Map<String, String> replacements(FreeKeysCampaign campaign) {
        long now = System.currentTimeMillis();
        long remaining = Math.max(0L, campaign.endsAtMillis() - now);
        return Map.ofEntries(
                Map.entry("campaign", campaign.internalName()),
                Map.entry("status", label("status." + campaign.status(now).name(), campaign.status(now).name())),
                Map.entry("keys", String.valueOf(campaign.rewardKeys())),
                Map.entry("currency", campaign.currency()),
                Map.entry("eligibility", eligibilityLabel(campaign.eligibility())),
                Map.entry("new_player_window", FreeKeysDuration.formatSeconds(campaign.newPlayerWindowSeconds())),
                Map.entry("maximum_playtime", FreeKeysDuration.formatSeconds(campaign.maximumPlaytimeSeconds())),
                Map.entry("maximum_claims", campaign.maximumClaims() <= 0 ? unlimitedLabel() : String.valueOf(campaign.maximumClaims())),
                Map.entry("claim_frequency", claimFrequencyLabel(campaign.claimFrequency())),
                Map.entry("claims", String.valueOf(manager.claimCount(campaign.id()))),
                Map.entry("pending", String.valueOf(manager.pendingCount(campaign.id()))),
                Map.entry("reward_total", String.valueOf(manager.completedRewardTotal(campaign.id()))),
                Map.entry("created_by", campaign.createdBy()),
                Map.entry("created_at", date(campaign.createdAtMillis())),
                Map.entry("starts", date(campaign.startsAtMillis())),
                Map.entry("ends", date(campaign.endsAtMillis())),
                Map.entry("remaining", FreeKeysDuration.formatMillis(remaining)));
    }

    Map<String, String> replacements(FreeKeysDraft draft) {
        long now = System.currentTimeMillis();
        long starts = draft.startsAtMillis <= 0L ? now : draft.startsAtMillis;
        return Map.ofEntries(
                Map.entry("campaign", draft.internalName.isBlank() ? notSetLabel() : draft.internalName),
                Map.entry("keys", String.valueOf(draft.rewardKeys)),
                Map.entry("eligibility", eligibilityLabel(draft.eligibility)),
                Map.entry("new_player_window", FreeKeysDuration.formatSeconds(draft.newPlayerWindowSeconds)),
                Map.entry("maximum_playtime", FreeKeysDuration.formatSeconds(draft.maximumPlaytimeSeconds)),
                Map.entry("maximum_claims", draft.maximumClaims <= 0 ? unlimitedLabel() : String.valueOf(draft.maximumClaims)),
                Map.entry("claim_frequency", claimFrequencyLabel(draft.claimFrequency)),
                Map.entry("starts", draft.startsAtMillis <= 0L ? label("value.immediately", "Immediately") : date(starts)),
                Map.entry("duration", FreeKeysDuration.formatMillis(draft.durationMillis)),
                Map.entry("ends", date(starts + draft.durationMillis)));
    }

    String date(long millis) {
        return java.time.Instant.ofEpochMilli(millis)
                .atZone(ZoneId.systemDefault())
                .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
    }

    private String eligibilityLabel(FreeKeysEligibility eligibility) {
        return label("eligibility." + eligibility.name(), eligibility.name());
    }

    private String claimFrequencyLabel(FreeKeysClaimFrequency frequency) {
        return label("claim-frequency." + frequency.name(), frequency.name());
    }

    private String label(String path, String fallback) {
        return config.getString("labels." + path, fallback);
    }

    /** {@code labels.value.unlimited}: a claim limit of 0. */
    private String unlimitedLabel() {
        return label("value.unlimited", "Unlimited");
    }

    /** {@code labels.value.not-set}: a draft with no internal name yet. */
    private String notSetLabel() {
        return label("value.not-set", "&cNot set");
    }

    /** {@code labels.value.unknown}: a claim with no recorded first join. */
    String unknownLabel() {
        return label("value.unknown", "Unknown");
    }

    void message(CommandSender sender, String key, Map<String, String> replacements) {
        List<String> lines = config.getStringList("messages." + key);
        if (lines.isEmpty()) {
            String single = config.getString("messages." + key, "");
            if (!single.isBlank()) {
                lines = List.of(single);
            }
        }
        String prefix = config.getString("messages.prefix", "&8[&6Free Keys&8] ");
        for (String line : lines) {
            sender.sendMessage(ConfigText.parse(prefix + line, replacements));
        }
    }

    Component component(String text) {
        return component(text, Map.of());
    }

    Component component(String text, Map<String, String> replacements) {
        Map<String, Component> trusted = new java.util.LinkedHashMap<>();
        Map<String, String> literal = new java.util.LinkedHashMap<>(replacements);
        // The not-set placeholder is owner text and keeps its colours; a real
        // internal name ([A-Za-z0-9_-]) is inserted literally.
        String notSet = notSetLabel();
        if (notSet.equals(literal.get("campaign"))) {
            literal.remove("campaign");
            trusted.put("campaign", ConfigText.parse(notSet));
        }
        return ConfigText.item(
                text == null ? "" : text,
                literal,
                trusted);
    }

    static YamlConfiguration validateConfig(YamlConfiguration candidate)
            throws IOException {
        return CommunicationConfigValidation.freeKeys(candidate);
    }

    private long positiveLong(String value) {
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException exception) {
            return -1L;
        }
    }

    private boolean isDisabled(String value) {
        return value.equalsIgnoreCase("disabled")
                || value.equalsIgnoreCase("off")
                || value.equals("0");
    }

    private static <T extends Enum<T>> T enumValue(Class<T> type, String value, T fallback) {
        if (value == null) {
            return fallback;
        }
        try {
            return Enum.valueOf(type, value.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            return fallback;
        }
    }

    enum InputType {
        INTERNAL_NAME("prompt-internal-name"),
        REWARD("prompt-reward"),
        DURATION("prompt-duration"),
        MAXIMUM_CLAIMS("prompt-maximum-claims"),
        NEW_PLAYER_WINDOW("prompt-new-player-window"),
        MAXIMUM_PLAYTIME("prompt-maximum-playtime"),
        START("prompt-start"),
        EXTEND("prompt-extension");

        private final String promptKey;

        InputType(String promptKey) {
            this.promptKey = promptKey;
        }
    }

    private record PendingInput(InputType type, UUID campaignId) {
    }
}
