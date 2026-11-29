package com.shotzok.adminpanel;

import com.shotzok.adminpanel.auth.AdminAuthMigration;
import com.shotzok.adminpanel.auth.AdminAuthMigrationException;
import com.shotzok.adminpanel.auth.AdminAuthStore;
import com.shotzok.adminpanel.auth.AdminAuthWarning;
import com.shotzok.adminpanel.auth.CredentialPersistenceResult;
import com.shotzok.core.OwnerConfigLoader;
import com.shotzok.core.OwnerConfigProfile;
import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.StaffSecurityConfigValidation;
import com.shotzok.core.StrictYamlConfigLoader;
import io.papermc.paper.event.player.AsyncChatEvent;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.text.event.ClickCallback;
import org.bukkit.Bukkit;
import org.bukkit.Statistic;
import org.bukkit.Sound;
import org.bukkit.advancement.Advancement;
import org.bukkit.advancement.AdvancementProgress;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

public final class ShotzokAdminPanelPlugin implements Listener, TabCompleter {
    private static final String CONFIG_RESOURCE = "admin-panel.yml";
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();
    /** Code defaults for text the shipped admin-panel.yml does not (yet) contain. */
    static final String DEFAULT_INPUT_EXPIRED = "&7Admin panel input expired. Run /adminpanel to try again.";
    static final String DEFAULT_KEY_RETRY_PROMPT = "&eType your admin key again, or type &ccancel&e to stop.";
    static final String DEFAULT_DATA_RESET_PARTIAL =
            "&eReset &f%scope% &edata for &f%player%&e, but their Keys balance was &cNOT&e reset: &f%error%&e."
                    + " Reset it manually. Backups: &f%backups%&e.";
    static final List<String> DEFAULT_KEY_GENERATED = List.of(
            "&c&lTHIS IS YOUR ADMIN KEY:",
            "&f%key%",
            "&eStore it securely. If compromised, instantly report to dev and owner.",
            "&7You will not be shown this key again unless it is reset.");
    static final int DEFAULT_INPUT_TIMEOUT_SECONDS = 60;

    private final ShotzokCorePlugin plugin;
    private final File configFile;
    private final File auditFile;
    private final OwnerConfigLoader configLoader;
    private final SecureRandom random = new SecureRandom();
    private final Map<UUID, PendingInput> pendingInputs = new ConcurrentHashMap<>();
    private final Map<UUID, Long> verifiedUntil = new HashMap<>();
    private final Map<UUID, Integer> failedKeyAttempts = new HashMap<>();
    private final Map<UUID, Long> keyCooldownUntil = new HashMap<>();
    private final Map<UUID, String> searches = new HashMap<>();
    private final EnumSet<AdminAuthWarning> emittedAuthWarnings =
            EnumSet.noneOf(AdminAuthWarning.class);
    private final EnumSet<AdminAuthMigrationException.Code>
            emittedMigrationFailures = EnumSet.noneOf(
            AdminAuthMigrationException.Code.class);
    private final long startedAtMillis = System.currentTimeMillis();
    private YamlConfiguration config;
    private AdminPanelMenu menu;
    private AdminAuthStore authStore;
    private boolean authConfigValid;
    private boolean authCleanupPending;
    private boolean publicConfigLoaderInitialized;
    private boolean wipeCurrencyWarningEmitted;

    public ShotzokAdminPanelPlugin(ShotzokCorePlugin plugin) {
        this.plugin = plugin;
        this.configFile = new File(plugin.getDataFolder(), CONFIG_RESOURCE);
        this.auditFile = new File(new File(plugin.getDataFolder(), "logs"), "admin-panel.log");
        this.configLoader = new OwnerConfigLoader(
                plugin,
                OwnerConfigProfile.ADMIN_PANEL,
                ShotzokAdminPanelPlugin::migratePublicConfig);
    }

    public void onEnable() {
        saveDefaultConfig();
        applySecurityState(AdminPanelReload.apply(null, reloadSteps()));
        this.menu = new AdminPanelMenu(this);
        Bukkit.getPluginManager().registerEvents(this, plugin);
        Bukkit.getPluginManager().registerEvents(menu, plugin);
    }

    public void onDisable() {
        pendingInputs.clear();
        verifiedUntil.clear();
        failedKeyAttempts.clear();
        keyCooldownUntil.clear();
        searches.clear();
        authStore = null;
    }

    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (command.getName().equalsIgnoreCase("adminwipe")) {
            return adminWipeCommand(sender, args);
        }
        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            if (!sender.hasPermission("shotzokcore.adminpanel.reload")) {
                message(sender, "no-permission", Map.of());
                return true;
            }
            if (!applySecurityState(AdminPanelReload.apply(currentSecurityState(), reloadSteps()))) {
                message(sender, "auth-storage-failed", Map.of());
                return true;
            }
            verifiedUntil.clear();
            failedKeyAttempts.clear();
            keyCooldownUntil.clear();
            logAudit(sender, "reload", "");
            message(sender, "reloaded", Map.of());
            return true;
        }
        if (args.length == 1 && args[0].equalsIgnoreCase("lock")) {
            if (sender instanceof Player player) {
                if (!player.hasPermission("shotzokcore.adminpanel.use")) {
                    message(player, "no-permission", Map.of());
                    return true;
                }
                verifiedUntil.remove(player.getUniqueId());
                logAudit(player, "lock-session", "");
                message(player, "locked", Map.of());
                return true;
            }
            message(sender, "player-only", Map.of());
            return true;
        }
        if (!(sender instanceof Player player)) {
            message(sender, "player-only", Map.of());
            return true;
        }
        if (!player.hasPermission("shotzokcore.adminpanel.use")) {
            message(player, "no-permission", Map.of());
            return true;
        }
        if (!authenticationAvailable()) {
            message(player, "auth-storage-failed", Map.of());
            return true;
        }
        if (!allowed(player)) {
            message(player, "not-allowed", Map.of());
            return true;
        }
        if (config.getBoolean("security.enabled", true)
                && !prepareAuthentication(player)) {
            return true;
        }
        if (!verified(player)) {
            beginKeyInput(player);
            return true;
        }
        open(player);
        logAudit(player, "open-panel", "");
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        if (command.getName().equalsIgnoreCase("adminwipe")) {
            if (args.length == 1) {
                return filter(Bukkit.getOnlinePlayers().stream().map(Player::getName).toList(), args[0]);
            }
            if (args.length == 2) {
                return filter(List.of("confirm"), args[1]);
            }
            return List.of();
        }
        if (args.length == 1) {
            List<String> values = new ArrayList<>();
            if (sender.hasPermission("shotzokcore.adminpanel.reload")) {
                values.add("reload");
            }
            if (sender instanceof Player && sender.hasPermission("shotzokcore.adminpanel.use")) {
                values.add("lock");
            }
            return filter(values, args[0]);
        }
        return List.of();
    }

    public void open(Player player) {
        menu.openMain(player);
    }

    public void openFreeKeys(Player player) {
        plugin.openFreeKeysAdmin(player);
    }

    public void beginSearch(Player player) {
        startInput(player, PendingInput.search());
        player.closeInventory();
        message(player, "search-prompt", Map.of("seconds", String.valueOf(inputTimeoutSeconds())));
    }

    /**
     * Arms a chat prompt that expires, like the Mod Panel and Broadcast
     * prompts. Without the expiry a forgotten search box or key prompt (the
     * Bedrock verification path) swallowed the player's next chat line
     * however much later it came.
     */
    private void startInput(Player player, PendingInput input) {
        pendingInputs.put(player.getUniqueId(), input);
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (pendingInputs.remove(player.getUniqueId(), input) && player.isOnline()) {
                message(player, "input-expired", DEFAULT_INPUT_EXPIRED, Map.of());
            }
        }, 20L * inputTimeoutSeconds());
    }

    /** {@code input.timeout-seconds}, same key and bounds as the Mod Panel; code default 60. */
    int inputTimeoutSeconds() {
        return clampInputTimeout(config.getInt("input.timeout-seconds", DEFAULT_INPUT_TIMEOUT_SECONDS));
    }

    static int clampInputTimeout(int seconds) {
        return Math.max(10, Math.min(300, seconds));
    }

    public void setSearch(Player player, String search) {
        if (search == null || search.isBlank()) {
            searches.remove(player.getUniqueId());
            return;
        }
        searches.put(player.getUniqueId(), search.trim());
    }

    public String search(Player player) {
        return searches.getOrDefault(player.getUniqueId(), "");
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncChatEvent event) {
        PendingInput input = pendingInputs.remove(event.getPlayer().getUniqueId());
        if (input == null) {
            return;
        }
        event.setCancelled(true);
        String message = PLAIN.serialize(event.message()).trim();
        Bukkit.getScheduler().runTask(plugin, () -> handleInput(event.getPlayer(), input, message));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        pendingInputs.remove(event.getPlayer().getUniqueId());
        searches.remove(event.getPlayer().getUniqueId());
        if (config.getBoolean("security.expire-on-logout", false)) {
            verifiedUntil.remove(event.getPlayer().getUniqueId());
        }
    }

    private void handleInput(Player player, PendingInput input, String text) {
        if (!player.isOnline()) {
            return;
        }
        if (text.equalsIgnoreCase("cancel")) {
            message(player, "input-cancelled", Map.of());
            return;
        }
        if (input.kind() == PendingInput.Kind.SEARCH) {
            if (!canUsePanel(player)) {
                message(player, "not-allowed", Map.of());
                return;
            }
            setSearch(player, text);
            menu.openPlayers(player, 0, search(player));
            return;
        }
        if (!authenticationAvailable()) {
            // The panel was locked (for example by a rejected reload) while
            // the prompt was open; this is not a failed key attempt.
            message(player, "auth-storage-failed", Map.of());
            return;
        }
        if (keyOnCooldown(player)) {
            // Not re-armed: re-prompting during the cooldown only swallowed
            // every further chat line with another "rate limited" reply.
            play(player, "sounds.failed");
            message(player, "key-rate-limited", Map.of("seconds", String.valueOf(remainingKeyCooldownSeconds(player))));
            return;
        }
        if (verifyKey(player, text)) {
            failedKeyAttempts.remove(player.getUniqueId());
            keyCooldownUntil.remove(player.getUniqueId());
            remember(player);
            logAudit(player, "verify-key", "");
            message(player, "key-verified", Map.of());
            open(player);
            logAudit(player, "open-panel", "after-verification");
            return;
        }
        play(player, "sounds.failed");
        int attempts = failedKeyAttempts.merge(player.getUniqueId(), 1, Integer::sum);
        int maxAttempts = Math.max(1, config.getInt("security.max-failed-attempts", 5));
        boolean rateLimited = attempts >= maxAttempts;
        if (rateLimited) {
            long seconds = Math.max(5L, config.getLong("security.failed-attempt-cooldown-seconds", 30L));
            keyCooldownUntil.put(player.getUniqueId(), System.currentTimeMillis() + seconds * 1000L);
            failedKeyAttempts.remove(player.getUniqueId());
            message(player, "key-rate-limited", Map.of("seconds", String.valueOf(seconds)));
        } else {
            message(player, "key-invalid", Map.of());
        }
        if (config.getBoolean("security.log-failed-attempts", true)) {
            plugin.getLogger().warning("[AdminPanel] Failed key attempt by " + player.getName() + " (" + player.getUniqueId() + ").");
        }
        logAudit(player, "failed-key", "");
        if (!rateLimited) {
            retryKeyInput(player);
        }
    }

    /**
     * Re-prompts after a wrong key. In chat the retry prompt says how to get
     * out, so the player is never left wondering why their chat vanished.
     */
    private void retryKeyInput(Player player) {
        if (plugin.shouldUseDialog(player)) {
            beginKeyInput(player);
            return;
        }
        startInput(player, PendingInput.key());
        message(player, "key-retry-prompt", DEFAULT_KEY_RETRY_PROMPT,
                Map.of("seconds", String.valueOf(inputTimeoutSeconds())));
    }

    /**
     * Asks for the admin key, by dialog or in chat.
     *
     * <p>This was dialog-only, which locked a Bedrock admin out of the panel
     * entirely: Bedrock clients are never offered dialogs, so the prompt
     * simply never arrived and there was no other way to verify. The chat
     * route already existed for the search box and {@code messages.key-prompt}
     * was already written for exactly this - it had just never been wired up.
     */
    private void beginKeyInput(Player player) {
        if (!plugin.shouldUseDialog(player)) {
            startInput(player, PendingInput.key());
            player.closeInventory();
            message(player, "key-prompt", Map.of("seconds", String.valueOf(inputTimeoutSeconds())));
            return;
        }
        player.closeInventory();
        ActionButton submit = ActionButton.builder(component(config.getString("security.dialog.submit", "&aVerify")))
                .width(300)
                .action(DialogAction.customClick((response, audience) -> {
                    if (!(audience instanceof Player clicked)) return;
                    String key = response.getText("admin_key");
                    Bukkit.getScheduler().runTask(plugin, () ->
                            handleInput(clicked, PendingInput.key(), key == null ? "" : key.trim()));
                }, ClickCallback.Options.builder().uses(1).lifetime(Duration.ofMinutes(5)).build()))
                .build();
        player.showDialog(Dialog.create(factory -> factory.empty()
                .base(DialogBase.builder(component(config.getString("security.dialog.title", "&8Admin Verification")))
                        .canCloseWithEscape(true)
                        .pause(false)
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .inputs(List.of(DialogInput.text("admin_key",
                                        component(config.getString("security.dialog.label", "&fAdmin key")))
                                .width(380).maxLength(128).build()))
                        .build())
                .type(DialogType.multiAction(List.of(submit), null, 1))));
    }

    private boolean verified(Player player) {
        if (!config.getBoolean("security.enabled", true)) {
            return true;
        }
        return verifiedUntil.getOrDefault(player.getUniqueId(), 0L) > System.currentTimeMillis();
    }

    public boolean canUsePanel(Player player) {
        return player.hasPermission("shotzokcore.adminpanel.use") && allowed(player) && verified(player);
    }

    private void remember(Player player) {
        long minutes = Math.max(1, config.getLong("security.remember-minutes", 240));
        verifiedUntil.put(player.getUniqueId(), System.currentTimeMillis() + minutes * 60_000L);
    }

    public boolean allowed(Player player) {
        return authenticationAvailable()
                && authStore.isAuthorized(
                player.getUniqueId(), player.getName());
    }

    public String verifiedRemaining(Player player) {
        long millis = verifiedUntil.getOrDefault(player.getUniqueId(), 0L) - System.currentTimeMillis();
        if (millis <= 0L || !allowed(player)) {
            return "&cLocked";
        }
        long minutes = Math.max(1L, (millis + 59_999L) / 60_000L);
        long hours = minutes / 60L;
        long remainder = minutes % 60L;
        return hours > 0 ? "&a" + hours + "h " + remainder + "m" : "&a" + minutes + "m";
    }

    private boolean prepareAuthentication(Player player) {
        if (!authenticationAvailable()) {
            // Never generate a credential while the config or store is invalid.
            message(player, "auth-storage-failed", Map.of());
            return false;
        }
        CredentialPersistenceResult result = authStore.ensureCredential(
                player.getUniqueId(),
                player.getName(),
                config.getInt("security.key-length", 16));
        if (result.status()
                == CredentialPersistenceResult.Status.NOT_AUTHORIZED) {
            message(player, "not-allowed", Map.of());
            return false;
        }
        if (!result.succeeded()) {
            warnAuth(AdminAuthWarning.PERSISTENCE_FAILED);
            message(player, "auth-storage-failed", Map.of());
            return false;
        }
        if (result.invalidatesSession()) {
            verifiedUntil.remove(player.getUniqueId());
        }
        String acknowledgedCredential =
                result.consumeAcknowledgedCredential();
        if (acknowledgedCredential != null) {
            displayAcknowledgedCredential(player, acknowledgedCredential);
        }
        return true;
    }

    private void displayAcknowledgedCredential(
            Player player,
            String credential
    ) {
        for (String line : keyGeneratedLines()) {
            String output = replace(line, Map.of("key", credential));
            Component component = component(output);
            if (line.contains("%key%")) {
                component = component
                        .clickEvent(ClickEvent.copyToClipboard(credential))
                        .hoverEvent(HoverEvent.showText(component(config.getString("messages.key-copy-hover", "&eClick to copy your admin key."))));
            }
            player.sendMessage(component);
        }
    }

    /**
     * The one-time key display. A generated key is shown exactly once, so the
     * lines always carry it: the shipped text is the code default when the
     * owner's file has no {@code messages.key-generated}, and a {@code %key%}
     * line is appended when the owner's lines have none.
     */
    private List<String> keyGeneratedLines() {
        List<String> lines = config.isList("messages.key-generated")
                ? new ArrayList<>(config.getStringList("messages.key-generated"))
                : new ArrayList<>(DEFAULT_KEY_GENERATED);
        if (lines.stream().noneMatch(line -> line != null && line.contains("%key%"))) {
            lines.add("&f%key%");
        }
        return lines;
    }

    private boolean verifyKey(Player player, String input) {
        return authenticationAvailable()
                && authStore.verifyCredential(
                player.getUniqueId(), player.getName(), input);
    }

    private boolean keyOnCooldown(Player player) {
        long until = keyCooldownUntil.getOrDefault(player.getUniqueId(), 0L);
        if (until <= System.currentTimeMillis()) {
            keyCooldownUntil.remove(player.getUniqueId());
            return false;
        }
        return true;
    }

    private long remainingKeyCooldownSeconds(Player player) {
        long millis = keyCooldownUntil.getOrDefault(player.getUniqueId(), 0L) - System.currentTimeMillis();
        return Math.max(1L, (millis + 999L) / 1000L);
    }

    public void runCommand(Player player, String command) {
        runCommand(player, command, "run-command");
    }

    public void runCommand(Player player, String command, String auditAction) {
        String cleaned = command == null ? "" : command.trim();
        while (cleaned.startsWith("/")) {
            cleaned = cleaned.substring(1);
        }
        if (cleaned.isBlank()) {
            return;
        }
        player.performCommand(cleaned);
        logAudit(player, auditAction, "/" + cleaned);
        message(player, "command-run", Map.of("command", cleaned));
    }

    public void logAudit(CommandSender sender, String action, String detail) {
        if (!config.getBoolean("audit.enabled", true)) {
            return;
        }
        try {
            File parent = auditFile.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                plugin.getLogger().warning("Could not create admin panel log folder.");
                return;
            }
            String actor = sender == null ? "console" : sender.getName();
            String uuid = sender instanceof Player player ? player.getUniqueId().toString() : "console";
            String line = Instant.now() + " actor=" + actor + " uuid=" + uuid + " action=" + action + (detail == null || detail.isBlank() ? "" : " detail=" + detail) + System.lineSeparator();
            Files.writeString(auditFile.toPath(), line, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException exception) {
            plugin.getLogger().warning("Could not write admin panel audit log: " + exception.getMessage());
        }
    }

    public boolean maintenanceEnabled() {
        File file = new File(plugin.getDataFolder(), "maintenance.yml");
        return file.isFile() && YamlConfiguration.loadConfiguration(file).getBoolean("enabled", false);
    }

    public String uptime() {
        long seconds = Math.max(0L, (System.currentTimeMillis() - startedAtMillis) / 1000L);
        long hours = seconds / 3600L;
        long minutes = (seconds % 3600L) / 60L;
        long remainder = seconds % 60L;
        if (hours > 0L) {
            return hours + "h " + minutes + "m";
        }
        return minutes > 0L ? minutes + "m " + remainder + "s" : remainder + "s";
    }

    /** Every scope {@link #resetPlayerData} can act on. */
    static final List<String> DATA_RESET_SCOPES = List.of("homes", "levels", "settings", "all", "full");
    static final String WIPE_PERMISSION = "shotzokcore.adminpanel.wipe";

    static String normalizeScope(String scope) {
        return scope == null ? "" : scope.toLowerCase(Locale.ROOT).trim();
    }

    /**
     * Scopes that erase a player's whole Shotzok record ({@code all}) or, in
     * addition, their live inventory, ender chest, Keys, XP, statistics and
     * advancements ({@code full}). They need the same wipe permission as
     * {@code /adminwipe}, whichever entry point reaches them.
     */
    static boolean requiresWipePermission(String scope) {
        String normalized = normalizeScope(scope);
        return normalized.equals("all") || normalized.equals("full");
    }

    /**
     * Only {@code full} touches the live player (inventory, XP, statistics,
     * advancements, Keys); every other scope resets UUID-keyed data and works
     * for offline players.
     */
    static boolean requiresOnlineTarget(String scope) {
        return normalizeScope(scope).equals("full");
    }

    /** Whether this actor may reset this scope at all; the menu hides buttons that fail it. */
    public static boolean mayResetScope(org.bukkit.permissions.Permissible actor, String scope) {
        String normalized = normalizeScope(scope);
        return DATA_RESET_SCOPES.contains(normalized)
                && (!requiresWipePermission(normalized) || actor.hasPermission(WIPE_PERMISSION));
    }

    public void resetPlayerData(CommandSender actor, org.bukkit.OfflinePlayer target, String scope) {
        String normalized = normalizeScope(scope);
        if (!DATA_RESET_SCOPES.contains(normalized)) {
            message(actor, "data-reset-failed", Map.of("player", String.valueOf(target.getName()), "scope", normalized, "error", "unknown scope"));
            return;
        }
        if (!mayResetScope(actor, normalized)) {
            logAudit(actor, "player-data-reset-denied", target.getUniqueId() + " scope=" + normalized
                    + " missing=" + WIPE_PERMISSION);
            message(actor, "no-permission", Map.of());
            return;
        }
        if (requiresOnlineTarget(normalized) && target.getPlayer() == null) {
            message(actor, "player-offline", Map.of());
            return;
        }
        String targetName = target.getName() == null
                ? target.getUniqueId().toString()
                : target.getName();
        try {
            String backupScope = normalized.equals("full") ? "all" : normalized;
            int backedUp = backupPlayerData(target.getUniqueId(), backupScope);
            plugin.resetPlayerData(target.getUniqueId(), backupScope)
                    .whenComplete((ignored, failure) ->
                            Bukkit.getScheduler().runTask(plugin, () -> {
                                if (failure != null) {
                                    Throwable cause = unwrap(failure);
                                    logAudit(
                                            actor,
                                            "player-data-reset-failed",
                                            targetName
                                                    + " scope=" + normalized
                                                    + " error="
                                                    + cause.getMessage());
                                    message(actor, "data-reset-failed", Map.of(
                                            "player", targetName,
                                            "scope", normalized,
                                            "error", String.valueOf(
                                            cause.getMessage())));
                                    return;
                                }
                                if (normalized.equals("full")) {
                                    Player online = target.getPlayer();
                                    if (online == null) {
                                        logAudit(
                                                actor,
                                                "player-data-reset-failed",
                                                targetName
                                                        + " scope=full error="
                                                        + "player disconnected "
                                                        + "before live wipe");
                                        message(
                                                actor,
                                                "data-reset-failed",
                                                Map.of(
                                                        "player",
                                                        targetName,
                                                        "scope",
                                                        normalized,
                                                        "error",
                                                        "player disconnected "
                                                                + "before live wipe"));
                                        return;
                                    }
                                    String keysFailure = wipeLivePlayerData(online);
                                    if (keysFailure != null) {
                                        // Everything else was wiped; say so
                                        // honestly instead of reporting a
                                        // complete wipe with Keys intact.
                                        logAudit(
                                                actor,
                                                "player-data-reset-partial",
                                                targetName + " scope=full backups=" + backedUp
                                                        + " keys=not-reset error=" + keysFailure);
                                        message(actor, "data-reset-partial", DEFAULT_DATA_RESET_PARTIAL, Map.of(
                                                "player", targetName,
                                                "scope", normalized,
                                                "backups", String.valueOf(backedUp),
                                                "error", keysFailure));
                                        return;
                                    }
                                }
                                logAudit(
                                        actor,
                                        "player-data-reset",
                                        targetName + " scope=" + normalized
                                                + " backups=" + backedUp);
                                message(actor, "data-reset", Map.of(
                                        "player", targetName,
                                        "scope", normalized,
                                        "backups",
                                        String.valueOf(backedUp)));
                            }));
        } catch (IOException exception) {
            logAudit(actor, "player-data-reset-failed", targetName + " scope=" + normalized + " error=" + exception.getMessage());
            message(actor, "data-reset-failed", Map.of("player", targetName, "scope", normalized,
                    "error", String.valueOf(exception.getMessage())));
        }
    }

    private static Throwable unwrap(Throwable failure) {
        Throwable current = failure;
        while ((current instanceof java.util.concurrent.CompletionException
                || current instanceof java.util.concurrent.ExecutionException)
                && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    private boolean adminWipeCommand(CommandSender sender, String[] args) {
        if (!ensurePanelCommandAccess(sender, WIPE_PERMISSION)) {
            return true;
        }
        if (args.length < 2 || !args[1].equalsIgnoreCase("confirm")) {
            message(sender, "adminwipe-usage", Map.of());
            return true;
        }
        Player target = Bukkit.getPlayerExact(args[0]);
        if (target == null) {
            message(sender, "player-offline", Map.of());
            return true;
        }
        resetPlayerData(sender, target, "full");
        return true;
    }

    private boolean ensurePanelCommandAccess(CommandSender sender, String permission) {
        if (!sender.hasPermission(permission)) {
            message(sender, "no-permission", Map.of());
            return false;
        }
        if (!(sender instanceof Player player)) {
            return true;
        }
        if (!player.hasPermission("shotzokcore.adminpanel.use")) {
            message(player, "no-permission", Map.of());
            return false;
        }
        if (!authenticationAvailable()) {
            message(player, "auth-storage-failed", Map.of());
            return false;
        }
        if (!allowed(player)) {
            message(player, "not-allowed", Map.of());
            return false;
        }
        if (config.getBoolean("security.enabled", true)
                && !prepareAuthentication(player)) {
            return false;
        }
        if (!verified(player)) {
            beginKeyInput(player);
            return false;
        }
        return true;
    }

    /** Wipes the live player; returns why the Keys reset failed, or {@code null} when it succeeded. */
    private String wipeLivePlayerData(Player target) {
        clearInventory(target);
        resetVanillaExperience(target);
        resetUntypedStatistics(target);
        resetAdvancements(target);
        return resetKeys(target);
    }

    private void clearInventory(Player target) {
        target.getInventory().clear();
        target.getEnderChest().clear();
        target.updateInventory();
    }

    private void resetVanillaExperience(Player target) {
        target.setExp(0F);
        target.setLevel(0);
        target.setTotalExperience(0);
    }

    private void resetUntypedStatistics(Player target) {
        for (Statistic statistic : Statistic.values()) {
            if (statistic.getType() != Statistic.Type.UNTYPED) {
                continue;
            }
            try {
                target.setStatistic(statistic, 0);
            } catch (IllegalArgumentException ignored) {
            }
        }
    }

    private void resetAdvancements(Player target) {
        java.util.Iterator<Advancement> iterator = Bukkit.advancementIterator();
        while (iterator.hasNext()) {
            AdvancementProgress progress = target.getAdvancementProgress(iterator.next());
            for (String criterion : new ArrayList<>(progress.getAwardedCriteria())) {
                progress.revokeCriteria(criterion);
            }
        }
    }

    /**
     * Sets the target's Keys balance to zero.
     *
     * <p>The currency is the one Keys currency, {@link ShotzokCorePlugin#keyCurrency()}
     * ({@code keyshop.yml}'s {@code currency}). This used to read its own
     * {@code admin-wipe.currency}, a second copy of the rule that silently
     * zeroed the wrong currency - or none - once the two disagreed. The key is
     * still read, but only to warn once that it is ignored.
     *
     * @return {@code null} on success, otherwise a short reason for the audit log
     */
    private String resetKeys(Player target) {
        String currency = plugin.keyCurrency();
        warnIgnoredWipeCurrency(currency);
        if (currency == null || currency.isBlank() || !plugin.keyCurrencyAvailable(currency)) {
            return "Keys currency is unavailable (Keyshop or ExcellentEconomy not loaded)";
        }
        try {
            Class<?> apiClass = Class.forName("su.nightexpress.excellenteconomy.api.ExcellentEconomyAPI");
            org.bukkit.plugin.RegisteredServiceProvider<?> provider = Bukkit.getServicesManager().getRegistration(apiClass);
            if (provider == null) {
                return "ExcellentEconomy is not available";
            }
            Object result = apiClass.getMethod("setBalance", Player.class, String.class, double.class)
                    .invoke(provider.getProvider(), target, currency, 0D);
            return result instanceof Boolean bool && bool
                    ? null
                    : "ExcellentEconomy refused to set the " + currency + " balance";
        } catch (ReflectiveOperationException | LinkageError exception) {
            plugin.getLogger().warning("Could not reset key balance for " + target.getName() + ": " + exception.getMessage());
            return "ExcellentEconomy call failed";
        }
    }

    private void warnIgnoredWipeCurrency(String keyCurrency) {
        String configured = config.getString("admin-wipe.currency", "");
        if (wipeCurrencyWarningEmitted
                || !wipeCurrencyDiffers(configured, keyCurrency)) {
            return;
        }
        wipeCurrencyWarningEmitted = true;
        plugin.getLogger().warning("[AdminPanel] admin-wipe.currency (" + configured
                + ") is ignored. Full wipes reset the Keys currency from keyshop.yml ("
                + (keyCurrency == null || keyCurrency.isBlank() ? "unavailable" : keyCurrency) + ").");
    }

    static boolean wipeCurrencyDiffers(String configured, String keyCurrency) {
        return configured != null
                && !configured.isBlank()
                && !configured.trim().equalsIgnoreCase(keyCurrency == null ? "" : keyCurrency.trim());
    }

    private int backupPlayerData(UUID uuid, String scope) throws IOException {
        Map<File, String> files = playerDataFiles(uuid, scope);
        List<Map.Entry<File, String>> existing = files.entrySet().stream()
                .filter(entry -> entry.getKey().isFile())
                .toList();
        if (existing.isEmpty()) {
            return 0;
        }
        String timestamp = Instant.now().toString().replace(":", "-");
        File backupFolder = new File(new File(new File(plugin.getDataFolder(), "backups"), "player-data"), timestamp + "-" + uuid + "-" + scope);
        for (Map.Entry<File, String> entry : existing) {
            File destination = new File(backupFolder, entry.getValue());
            File parent = destination.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                throw new IOException("Could not create backup folder " + parent.getPath());
            }
            Files.copy(entry.getKey().toPath(), destination.toPath(), StandardCopyOption.COPY_ATTRIBUTES, StandardCopyOption.REPLACE_EXISTING);
        }
        return existing.size();
    }

    private Map<File, String> playerDataFiles(UUID uuid, String scope) {
        Map<File, String> files = new LinkedHashMap<>();
        File data = new File(plugin.getDataFolder(), "data");
        if (scope.equals("all") || scope.equals("homes")) {
            files.put(new File(new File(data, "homes"), uuid + ".yml"), "homes/" + uuid + ".yml");
        }
        if (scope.equals("all") || scope.equals("levels")) {
            files.put(new File(new File(new File(data, "advancement-xp"), "players"), uuid + ".yml"), "advancement-xp/players/" + uuid + ".yml");
        }
        if (scope.equals("all") || scope.equals("settings")) {
            files.put(new File(new File(data, "settings"), "data.yml"), "settings/data.yml");
        }
        return files;
    }

    public void play(Player player, String path) {
        if (!config.getBoolean(path + ".enabled", true)) {
            return;
        }
        try {
            Sound sound = com.shotzok.core.sound.ConfiguredSoundAdapter.byName(config.getString(path + ".sound", "UI_BUTTON_CLICK"));
            player.playSound(player.getLocation(), sound, (float) config.getDouble(path + ".volume", 0.8D), (float) config.getDouble(path + ".pitch", 1.0D));
        } catch (IllegalArgumentException ignored) {
        }
    }

    public YamlConfiguration getConfig() {
        return config;
    }

    public ShotzokCorePlugin bukkitPlugin() {
        return plugin;
    }

    public void message(CommandSender sender, String key, Map<String, String> replacements) {
        message(sender, key, key, replacements);
    }

    /** As {@link #message(CommandSender, String, Map)}, with a code default for a key the file lacks. */
    public void message(CommandSender sender, String key, String fallback, Map<String, String> replacements) {
        if (config.isList("messages." + key)) {
            for (String line : config.getStringList("messages." + key)) {
                if (line == null || line.isBlank()) {
                    continue;
                }
                sender.sendMessage(component(replace(config.getString("messages.prefix", "") + line, replacements)));
            }
            return;
        }
        String raw = config.getString("messages." + key, fallback);
        if (raw == null || raw.isBlank()) {
            return;
        }
        sender.sendMessage(component(replace(config.getString("messages.prefix", "") + raw, replacements)));
    }

    public Component component(String input) {
        return LEGACY.deserialize(input == null ? "" : input).decoration(TextDecoration.ITALIC, false);
    }

    public String replace(String input, Map<String, String> replacements) {
        String output = input == null ? "" : input;
        for (Map.Entry<String, String> entry : replacements.entrySet()) {
            output = output.replace("%" + entry.getKey() + "%", entry.getValue());
        }
        return output;
    }

    public List<String> filter(List<String> values, String prefix) {
        String lower = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        return values.stream().filter(value -> value.toLowerCase(Locale.ROOT).startsWith(lower)).toList();
    }

    private boolean authenticationAvailable() {
        return authStore != null && authConfigValid;
    }

    private AdminPanelReload.State<AdminAuthStore, YamlConfiguration> currentSecurityState() {
        if (config == null) {
            return null;
        }
        return new AdminPanelReload.State<>(authStore, config, authCleanupPending, authConfigValid);
    }

    /**
     * Installs the outcome of a startup or reload attempt. Authentication and
     * the public config are only ever replaced together; see
     * {@link AdminPanelReload}.
     */
    private boolean applySecurityState(
            AdminPanelReload.Result<AdminAuthStore, YamlConfiguration> result
    ) {
        boolean wasValid = authenticationAvailable();
        AdminPanelReload.State<AdminAuthStore, YamlConfiguration> state = result.state();
        authStore = state.store();
        config = state.config();
        authCleanupPending = state.cleanupPending();
        authConfigValid = state.valid();
        if (!result.accepted()) {
            plugin.getLogger().warning(wasValid && state.valid()
                    ? "[AdminPanel] Reload rejected; the previous validated Admin Panel state remains active."
                    : "[AdminPanel] admin-panel.yml or private authentication was rejected; Admin Panel access stays locked.");
        }
        return result.accepted();
    }

    private AdminPanelReload.Steps<AdminAuthStore, YamlConfiguration> reloadSteps() {
        return new AdminPanelReload.Steps<>() {
            @Override
            public boolean validatePublicConfig() {
                return validatePublicConfigReadOnly();
            }

            @Override
            public AdminPanelReload.Authentication<AdminAuthStore> loadAuthentication() {
                return bootstrapAuthentication();
            }

            @Override
            public YamlConfiguration loadPublicConfig(boolean mutationAllowed) {
                return loadPublicConfigCandidate(mutationAllowed);
            }

            @Override
            public YamlConfiguration emptyConfig() {
                return new YamlConfiguration();
            }
        };
    }

    private boolean validatePublicConfigReadOnly() {
        try {
            StaffSecurityConfigValidation.adminPanel(
                    StrictYamlConfigLoader.load(configFile.toPath()).yaml());
            return true;
        } catch (IOException | RuntimeException exception) {
            warnAuth(AdminAuthWarning.LEGACY_CONFIG_REJECTED);
            return false;
        }
    }

    private AdminPanelReload.Authentication<AdminAuthStore> bootstrapAuthentication() {
        try {
            AdminAuthMigration.BootstrapResult result =
                    AdminAuthMigration.bootstrap(
                            plugin.getDataFolder().toPath(),
                            configFile.toPath(),
                            this::warnAuth,
                            random);
            if (!result.legacyConfigValid()) {
                warnAuth(AdminAuthWarning.LEGACY_CONFIG_REJECTED);
            }
            return new AdminPanelReload.Authentication<>(
                    result.store(),
                    result.cleanupPending(),
                    result.legacyConfigValid());
        } catch (AdminAuthMigrationException exception) {
            warnMigrationFailure(exception.code());
            return null;
        }
    }

    private YamlConfiguration loadPublicConfigCandidate(boolean mutationAllowed) {
        if (!mutationAllowed) {
            return loadConfigStrictly();
        }
        if (!publicConfigLoaderInitialized) {
            try {
                YamlConfiguration replacement = configLoader.loadInitialValidated(
                        StaffSecurityConfigValidation::adminPanel);
                publicConfigLoaderInitialized = true;
                logPublicConfigMutation();
                return replacement;
            } catch (IOException | RuntimeException exception) {
                warnAuth(AdminAuthWarning.LEGACY_CONFIG_REJECTED);
                return null;
            }
        }
        OwnerConfigLoader.ReloadResult<YamlConfiguration> result =
                configLoader.reloadValidated(
                        StaffSecurityConfigValidation::adminPanel);
        if (!result.accepted()) {
            return null;
        }
        logPublicConfigMutation();
        return result.value();
    }

    private YamlConfiguration loadConfigStrictly() {
        try {
            YamlConfiguration replacement = StrictYamlConfigLoader
                    .load(configFile.toPath())
                    .yaml();
            StaffSecurityConfigValidation.adminPanel(replacement);
            return replacement;
        } catch (IOException | RuntimeException exception) {
            warnAuth(AdminAuthWarning.LEGACY_CONFIG_REJECTED);
            return null;
        }
    }

    private void logPublicConfigMutation() {
        if (configLoader.lastLoadMutated()) {
            plugin.getLogger().info(
                    "Updated admin-panel.yml with reviewed public defaults.");
        }
    }

    private void warnMigrationFailure(
            AdminAuthMigrationException.Code code
    ) {
        if (!emittedMigrationFailures.add(code)) {
            return;
        }
        plugin.getLogger().warning(
                "[AdminPanel] Private authentication bootstrap was rejected ("
                        + code.name()
                        + "). Access remains fail-closed and no credential was generated.");
    }

    private void warnAuth(AdminAuthWarning warning) {
        if (!emittedAuthWarnings.add(warning)) {
            return;
        }
        String message = switch (warning) {
            case PERMISSIONS_UNSUPPORTED ->
                    "This platform exposes no supported private-file permission API; verify operating-system access manually.";
            case PERMISSIONS_NOT_APPLIED ->
                    "Restrictive private authentication permissions could not be applied; verify operating-system access manually.";
            case LEGACY_BACKUP_FAILED ->
                    "Legacy authentication cleanup is pending because its private backup could not be verified.";
            case LEGACY_CLEANUP_FAILED ->
                    "Legacy authentication cleanup is pending; the verified private store remains authoritative.";
            case LEGACY_CONFIG_REJECTED ->
                    "admin-panel.yml failed strict validation; Admin Panel access remains fail-closed.";
            case LEGACY_MARKER_UPDATE_FAILED ->
                    "Legacy authentication fields were cleaned, but migration finalization will be retried safely.";
            case RELOAD_REJECTED ->
                    "A private authentication reload or disk-state check was rejected; the last validated memory snapshot was retained.";
            case PERSISTENCE_FAILED ->
                    "A private authentication update was not durably acknowledged; the previous credential remains authoritative.";
            case ROLLBACK_FAILED ->
                    "Private authentication rollback could not be verified; further credential writes are blocked.";
        };
        plugin.getLogger().warning("[AdminPanel] " + message);
    }

    private void saveDefaultConfig() {
        if (!Files.exists(
                configFile.toPath(),
                LinkOption.NOFOLLOW_LINKS)) {
            plugin.saveResource(CONFIG_RESOURCE, false);
        }
    }

    static void migratePublicConfig(
            YamlConfiguration current,
            YamlConfiguration ignoredDefaults
    ) {
        removeArchivedQuestConfig(current);
        removeRetiredProgressionConfig(current);
    }

    static boolean removeArchivedQuestConfig(YamlConfiguration current) {
        boolean changed = false;
        for (String path : List.of(
                "messages.helper-quest",
                "menus.main.quests",
                "menus.actions.quests",
                "menus.quest-actions",
                "menus.quest-items",
                "menus.wipe.scopes.quests",
                // The live Data menu button. The quest reset service was retired,
                // so this button could only ever fail with "unknown scope".
                "menus.data-actions.buttons.quests")) {
            if (current.contains(path)) {
                current.set(path, null);
                changed = true;
            }
        }
        if ("&aLevels / Quests".equals(current.getString("menus.reload.buttons.levels.name"))) {
            current.set("menus.reload.buttons.levels.name", "&aLevels");
            changed = true;
        }
        String lorePath = "menus.wipe.scopes.all.lore";
        List<String> lore = new java.util.ArrayList<>(current.getStringList(lorePath));
        int legacyLine = lore.indexOf("&7Homes, levels, quests, and settings.");
        if (legacyLine >= 0) {
            lore.set(legacyLine, "&7Homes, levels, Challenges, and settings.");
            current.set(lorePath, lore);
            changed = true;
        }
        return changed;
    }

    static boolean removeRetiredProgressionConfig(YamlConfiguration current) {
        boolean changed = false;
        for (String path : List.of(
                "messages.helper-level",
                "menus.actions.levels",
                "menus.level-actions",
                "menus.wipe.scopes.levels",
                "menus.reload.buttons.levels")) {
            if (current.contains(path)) {
                current.set(path, null);
                changed = true;
            }
        }
        String progression = "menus.snapshot.progression";
        List<String> lore = current.getStringList(progression + ".lore");
        if (lore.stream().anyMatch(line -> line.contains("%level%")
                || line.contains("%xp%"))) {
            current.set(progression + ".name", "&6Keys");
            current.set(progression + ".material", "TRIPWIRE_HOOK");
            current.set(progression + ".lore", List.of("&7Balance: &f%keys%"));
            changed = true;
        }
        String allLorePath = "menus.wipe.scopes.all.lore";
        List<String> allLore = new java.util.ArrayList<>(
                current.getStringList(allLorePath));
        List<String> cleaned = allLore.stream()
                .map(line -> line.replace("Homes, levels, Challenges, and settings.",
                        "Homes, Challenges, and settings."))
                .toList();
        if (!cleaned.equals(allLore)) {
            current.set(allLorePath, cleaned);
            changed = true;
        }
        return changed;
    }

    /**
     * One armed prompt. The token gives each prompt its own identity, so the
     * expiry of an earlier prompt never removes a newer one of the same kind.
     */
    private record PendingInput(Kind kind, Object token) {
        enum Kind {
            KEY,
            SEARCH
        }

        static PendingInput key() {
            return new PendingInput(Kind.KEY, new Object());
        }

        static PendingInput search() {
            return new PendingInput(Kind.SEARCH, new Object());
        }

    }
}
