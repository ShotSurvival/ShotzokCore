package com.shotzok.events;

import com.shotzok.core.OwnerConfigLoader;
import com.shotzok.core.OwnerConfigProfile;
import com.shotzok.core.WorldTravelConfigValidation;
import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.text.ConfigText;
import io.papermc.paper.event.player.AsyncChatEvent;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;

public final class ShotzokEventsPlugin implements Listener {
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    private final ShotzokCorePlugin plugin;
    private final OwnerConfigLoader configLoader;
    private final EventDataStore dataStore;
    private final Map<UUID, EventPreset> drafts = new HashMap<>();
    private final Map<UUID, TournamentDraft> tournamentDrafts = new HashMap<>();
    private final Map<UUID, PendingInput> pendingInputs = new ConcurrentHashMap<>();
    private YamlConfiguration config;
    private EventAdminMenu menu;
    private EventManager eventManager;
    private TournamentManager tournamentManager;

    public ShotzokEventsPlugin(ShotzokCorePlugin plugin) {
        this.plugin = plugin;
        this.configLoader = new OwnerConfigLoader(
                plugin,
                OwnerConfigProfile.EVENTS,
                EventConfigPolicy::migrate);
        this.dataStore = new EventDataStore(plugin.getDataFolder(), plugin.getLogger());
    }

    public void onEnable() {
        initializeConfig();
        dataStore.load();
        this.eventManager = new EventManager(this);
        eventManager.onEnable();
        this.tournamentManager = new TournamentManager(this);
        tournamentManager.onEnable();
        this.menu = new EventAdminMenu(this);
        Bukkit.getPluginManager().registerEvents(this, plugin);
        Bukkit.getPluginManager().registerEvents(menu, plugin);
        Bukkit.getPluginManager().registerEvents(eventManager, plugin);
    }

    public void onDisable() {
        drafts.clear();
        tournamentDrafts.clear();
        pendingInputs.clear();
        if (menu != null) menu.clear();
        if (eventManager != null) eventManager.onDisable();
    }

    public boolean onCommand(CommandSender sender, String[] args) {
        if (args.length == 0) {
            if (!sender.hasPermission("shotzokcore.event.use")) {
                message(sender, "no-permission", Map.of());
                return true;
            }
            if (sender instanceof Player player) {
                eventManager.join(player);
            } else {
                eventManager.status(sender);
            }
            return true;
        }
        if (args[0].equalsIgnoreCase("leave")) {
            if (sender instanceof Player player) eventManager.leave(player);
            else message(sender, "player-only", Map.of());
            return true;
        }
        if (args[0].equalsIgnoreCase("spectate")) {
            if (!(sender instanceof Player player)) {
                message(sender, "player-only", Map.of());
                return true;
            }
            if (!eventManager.isSpectating(player)
                    && !player.hasPermission("shotzokcore.event.spectate")) {
                message(player, "no-permission", Map.of());
                return true;
            }
            eventManager.spectate(player);
            return true;
        }
        if (args[0].equalsIgnoreCase("status")) {
            if (sender.hasPermission("shotzokcore.event.use")) {
                if (eventManager.hasActive()) eventManager.status(sender);
                else if (tournamentManager.hasActive()) tournamentManager.status(sender);
                else eventManager.status(sender);
            }
            else message(sender, "no-permission", Map.of());
            return true;
        }
        if (!args[0].equalsIgnoreCase("admin")) {
            message(sender, "usage", Map.of());
            return true;
        }
        if (!sender.hasPermission("shotzokcore.event.admin")) {
            message(sender, "no-permission", Map.of());
            return true;
        }
        if (args.length >= 2 && args[1].equalsIgnoreCase("border")) {
            try {
                boolean shrink = args.length >= 3 && args[2].equalsIgnoreCase("shrink");
                int index = shrink || (args.length >= 3 && args[2].equalsIgnoreCase("set")) ? 3 : 2;
                if (args.length <= index || args.length > index + 2) throw new IllegalArgumentException();
                eventManager.changeBorder(sender, Double.parseDouble(args[index]), shrink,
                        args.length == index + 2 ? Integer.parseInt(args[index + 1]) : 0);
            } catch (IllegalArgumentException exception) { message(sender, "border-control-usage", Map.of()); }
            return true;
        }
        if (args.length >= 2 && args[1].equalsIgnoreCase("floor")) {
            try {
                if (args.length != 3) throw new IllegalArgumentException();
                eventManager.removeGround(sender, args[2].equalsIgnoreCase("bedrock") ? Integer.MAX_VALUE : Integer.parseInt(args[2]));
            } catch (IllegalArgumentException exception) { message(sender, "floor-control-usage", Map.of()); }
            return true;
        }
        if (!(sender instanceof Player player)) {
            if (args.length >= 2 && args[1].equalsIgnoreCase("reload")) {
                reloadAll(sender);
            } else if (args.length >= 2 && args[1].equalsIgnoreCase("stop")) {
                eventManager.stop(sender);
            } else if (args.length >= 2 && args[1].equalsIgnoreCase("status")) {
                eventManager.status(sender);
            } else {
                message(sender, "player-only", Map.of());
            }
            return true;
        }
        String action = args.length < 2 ? "" : args[1].toLowerCase(Locale.ROOT);
        switch (action) {
            case "", "menu" -> menu.openAdmin(player);
            case "create" -> {
                drafts.put(player.getUniqueId(), defaultPreset());
                menu.openBuilder(player);
            }
            case "saved", "presets" -> menu.openSaved(player, 0);
            case "kits" -> menu.openKits(player, 0, false);
            case "tournament", "tournaments" -> menu.openTournament(player);
            case "reload" -> reloadAll(player);
            case "stop" -> menu.openStopEvent(player);
            case "status" -> {
                if (eventManager.hasActive()) eventManager.status(player);
                else tournamentManager.status(player);
            }
            default -> message(player, "admin-usage", Map.of());
        }
        return true;
    }

    public List<String> onTabComplete(CommandSender sender, String[] args) {
        if (args.length == 1) {
            List<String> options = new ArrayList<>(List.of("leave", "status"));
            if (sender.hasPermission("shotzokcore.event.spectate")
                    || (sender instanceof Player player
                    && eventManager.isSpectating(player))) {
                options.add("spectate");
            }
            if (sender.hasPermission("shotzokcore.event.admin")) {
                options.add("admin");
            }
            return filter(options, args[0]);
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("admin")
                && sender.hasPermission("shotzokcore.event.admin")) {
            return filter(List.of(
                    "create", "saved", "kits", "tournament",
                    "reload", "stop", "status", "border", "floor"), args[1]);
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("admin")
                && sender.hasPermission("shotzokcore.event.admin")) {
            if (args[1].equalsIgnoreCase("border")) return filter(List.of("set", "shrink"), args[2]);
            if (args[1].equalsIgnoreCase("floor")) return filter(List.of("1", "5", "bedrock"), args[2]);
        }
        return List.of();
    }

    EventPreset draft(Player player) {
        return drafts.get(player.getUniqueId());
    }

    void editPreset(Player player, String id) {
        EventPreset preset = dataStore.preset(id);
        if (preset == null) {
            message(player, "preset-not-found", Map.of());
            menu.openSaved(player, 0);
            return;
        }
        drafts.put(player.getUniqueId(), preset);
        menu.openBuilder(player);
    }

    void duplicatePreset(Player player, String id) {
        EventPreset preset = dataStore.preset(id);
        if (preset == null) {
            message(player, "preset-not-found", Map.of());
            menu.openSaved(player, 0);
            return;
        }
        preset.setId("");
        preset.setName(config.getString("text.copy-prefix", "Copy of ") + preset.name());
        drafts.put(player.getUniqueId(), preset);
        menu.openBuilder(player);
    }

    void saveDraft(Player player) {
        EventPreset draft = draft(player);
        if (draft == null) {
            message(player, "draft-missing", Map.of());
            menu.openAdmin(player);
            return;
        }
        List<String> errors = EventPresetValidator.validate(draft, themeIds(), dataStore.ids().kits());
        if (!errors.isEmpty()) {
            message(player, "preset-invalid", Map.of("errors", displayErrors(errors)));
            play(player, "sounds.error");
            return;
        }
        try {
            EventPreset saved = dataStore.savePreset(draft);
            drafts.put(player.getUniqueId(), saved);
            message(player, "preset-saved", Map.of("name", saved.name()));
            play(player, "sounds.save");
            menu.openPresetActions(player, saved.id());
        } catch (IOException exception) {
            plugin.getLogger().warning("Could not save event preset: " + exception.getMessage());
            message(player, "save-failed", Map.of());
            play(player, "sounds.error");
        }
    }

    void deletePreset(Player player, String id) {
        if (tournamentManager.usesPreset(id)) {
            message(player, "tournament-preset-in-use", Map.of());
            play(player, "sounds.error");
            menu.openPresetActions(player, id);
            return;
        }
        try {
            EventPreset preset = dataStore.preset(id);
            if (preset == null || !dataStore.deletePreset(id)) {
                message(player, "preset-not-found", Map.of());
            } else {
                message(player, "preset-deleted", Map.of("name", preset.name()));
                play(player, "sounds.delete");
            }
            menu.openSaved(player, 0);
        } catch (IOException exception) {
            plugin.getLogger().warning("Could not delete event preset: " + exception.getMessage());
            message(player, "save-failed", Map.of());
        }
    }

    void publish(Player player, String id) {
        if (tournamentManager.hasActive()) {
            message(player, "tournament-already-active", tournamentManager.values());
            return;
        }
        eventManager.publish(player, id);
    }

    void createTournamentDraft(Player player) {
        tournamentDrafts.put(player.getUniqueId(), new TournamentDraft());
        menu.openTournamentBuilder(player);
    }

    TournamentDraft tournamentDraft(Player player) {
        return tournamentDrafts.get(player.getUniqueId());
    }

    void selectTournamentPreset(Player player, int stage, String presetId) {
        TournamentDraft draft = tournamentDraft(player);
        if (draft == null) {
            message(player, "tournament-draft-missing", Map.of());
            createTournamentDraft(player);
            return;
        }
        if (preset(presetId) == null) {
            message(player, "preset-not-found", Map.of());
            menu.openTournamentBuilder(player);
            return;
        }
        draft.setPresetId(stage, presetId);
        menu.openTournamentBuilder(player);
    }

    void startTournament(Player player) {
        TournamentDraft draft = tournamentDraft(player);
        if (draft == null) {
            message(player, "tournament-draft-missing", Map.of());
            menu.openTournament(player);
            return;
        }
        if (tournamentManager.createAndStart(player, draft)) {
            tournamentDrafts.remove(player.getUniqueId());
            player.closeInventory();
        }
    }

    void startTournamentStage(Player player) {
        if (tournamentManager.startCurrentStage(player)) {
            player.closeInventory();
        }
    }

    void cancelTournament(CommandSender sender) {
        tournamentManager.cancel(sender);
    }

    boolean hasActiveTournament() {
        return tournamentManager != null && tournamentManager.hasActive();
    }

    TournamentSession activeTournament() {
        return tournamentManager == null ? null : tournamentManager.active();
    }

    Map<String, String> tournamentValues() {
        return tournamentManager == null
                ? new HashMap<>()
                : tournamentManager.values();
    }

    List<String> tournamentDraftErrors(TournamentDraft draft) {
        return tournamentManager.validateDraft(draft);
    }

    boolean launchTournamentStage(
            CommandSender owner,
            String presetId,
            TournamentEventContext context
    ) {
        return eventManager.publishTournament(owner, presetId, context);
    }

    boolean lockTournamentRoster(
            TournamentEventContext context,
            Set<UUID> participants
    ) {
        return tournamentManager.lockRoster(context, participants);
    }

    boolean recordTournamentWinner(
            TournamentEventContext context,
            List<UUID> winners
    ) {
        return tournamentManager.recordWinner(context, winners);
    }

    boolean tournamentWinnerCommandsAllowed(
            TournamentEventContext context,
            UUID winner
    ) {
        return tournamentManager.winnerCommandsAllowed(context, winner);
    }

    void tournamentEventCleaned(
            TournamentEventContext context,
            boolean completed
    ) {
        tournamentManager.eventCleaned(context, completed);
    }

    Optional<UUID> activeTournamentId() {
        return eventManager == null
                ? Optional.empty()
                : eventManager.activeTournamentId();
    }

    void stopActive(CommandSender sender) {
        eventManager.stop(sender);
    }

    boolean hasActiveEvent() {
        return eventManager != null && eventManager.hasActive();
    }

    public boolean ownsInventory(UUID playerId) {
        return eventManager != null && eventManager.ownsInventory(playerId);
    }

    public boolean isEventWorld(String worldName) {
        return eventManager != null && eventManager.isManagedEventWorld(worldName);
    }

    public String activeEventName() {
        return eventManager == null ? "" : eventManager.activeName();
    }

    public String activeEventPhase() {
        return eventManager == null ? "" : eventManager.activePhase();
    }
    public String discordPhase() { return eventManager == null ? "IDLE" : eventManager.activePhaseKey(); }

    public int activeParticipantCount() {
        return eventManager == null ? 0 : eventManager.participantCount();
    }

    EventKit saveKit(Player player, EventKit kit) {
        try {
            EventKit saved = dataStore.saveKit(kit);
            message(player, "kit-saved", Map.of("name", saved.name()));
            play(player, "sounds.save");
            return saved;
        } catch (IOException exception) {
            plugin.getLogger().warning("Could not save event kit: " + exception.getMessage());
            message(player, "save-failed", Map.of());
            play(player, "sounds.error");
            return null;
        }
    }

    void deleteKit(Player player, String id) {
        EventKit kit = dataStore.kit(id);
        try {
            if (kit == null) {
                message(player, "kit-not-found", Map.of());
            } else if (!dataStore.deleteKit(id)) {
                message(player, "kit-in-use", Map.of("name", kit.name()));
                play(player, "sounds.error");
            } else {
                message(player, "kit-deleted", Map.of("name", kit.name()));
                play(player, "sounds.delete");
            }
            menu.openKits(player, 0, false);
        } catch (IOException exception) {
            plugin.getLogger().warning("Could not delete event kit: " + exception.getMessage());
            message(player, "save-failed", Map.of());
        }
    }

    EventKit captureKit(Player player, String name) {
        return new EventKit("", name,
                player.getInventory().getStorageContents(),
                player.getInventory().getArmorContents(),
                player.getInventory().getItemInOffHand());
    }

    void requestInput(Player player, InputType type) {
        requestInput(player, new PendingInput(type, null, false));
    }

    void requestNewKit(Player player, boolean selectKit) {
        requestInput(player, new PendingInput(InputType.NEW_KIT_NAME, null, selectKit));
    }

    void requestKitRename(Player player, EventKit kit, boolean selectKit) {
        requestInput(player, new PendingInput(InputType.RENAME_KIT, kit, selectKit));
    }

    void requestInput(Player player, PendingInput input) {
        pendingInputs.put(player.getUniqueId(), input);
        player.closeInventory();
        message(player, "prompt-" + input.type().configKey, Map.of("cancel", config.getString("text.cancel-word", "cancel")));
        play(player, "sounds.input");
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncChatEvent event) {
        PendingInput input = pendingInputs.remove(event.getPlayer().getUniqueId());
        if (input == null) return;
        event.setCancelled(true);
        String value = PLAIN.serialize(event.message()).trim();
        Bukkit.getScheduler().runTask(plugin, () -> acceptInput(event.getPlayer(), input, value));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        pendingInputs.remove(event.getPlayer().getUniqueId());
        drafts.remove(event.getPlayer().getUniqueId());
        tournamentDrafts.remove(event.getPlayer().getUniqueId());
    }

    private void acceptInput(Player player, PendingInput input, String value) {
        if (value.equalsIgnoreCase(config.getString("text.cancel-word", "cancel"))) {
            message(player, "input-cancelled", Map.of());
            reopenAfterInput(player, input);
            return;
        }
        if (input.type() == InputType.NEW_KIT_NAME) {
            if (!validName(value)) {
                retryInput(player, input);
                return;
            }
            menu.openKitEditor(player, captureKit(player, value), input.selectKit());
            return;
        }
        if (input.type() == InputType.RENAME_KIT) {
            if (!validName(value) || input.kit() == null) {
                retryInput(player, input);
                return;
            }
            input.kit().setName(value);
            menu.openKitEditor(player, input.kit(), input.selectKit());
            return;
        }
        EventPreset draft = draft(player);
        if (draft == null) {
            message(player, "draft-missing", Map.of());
            menu.openAdmin(player);
            return;
        }
        try {
            switch (input.type()) {
                case PRESET_NAME -> {
                    if (!validName(value)) throw new IllegalArgumentException();
                    draft.setName(value);
                }
                case SEED -> draft.setSeed(value.equalsIgnoreCase("random") ? null : Long.parseLong(value));
                case START_RADIUS -> draft.setStartRadius(positive(value));
                case MINIMUM_RADIUS -> draft.setMinimumRadius(positive(value));
                case SHRINK_DELAY -> draft.setShrinkDelaySeconds(nonNegative(value));
                case SHRINK_BLOCKS -> draft.setShrinkBlocks(positive(value));
                case SHRINK_INTERVAL -> draft.setShrinkIntervalSeconds(positive(value));
                case MINIMUM_PLAYERS -> draft.setMinimumPlayers(positive(value));
                case MAXIMUM_PLAYERS -> draft.setMaximumPlayers(positive(value));
                case MAXIMUM_WINNERS -> draft.setMaximumWinners(positive(value));
                case JOIN_SECONDS -> draft.setJoinSeconds(positive(value));
                case DISCONNECT_GRACE -> draft.setDisconnectGraceSeconds(positive(value));
                case ADD_REWARD -> {
                    String command = value.replaceFirst("^/+", "").trim();
                    if (command.isBlank() || draft.winnerCommands().size() >= 45) {
                        throw new IllegalArgumentException();
                    }
                    draft.addWinnerCommand(command);
                }
                default -> throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException exception) {
            retryInput(player, input);
            return;
        }
        play(player, "sounds.click");
        reopenAfterInput(player, input);
    }

    private void retryInput(Player player, PendingInput input) {
        pendingInputs.put(player.getUniqueId(), input);
        message(player, "invalid-input", Map.of());
        message(player, "prompt-" + input.type().configKey,
                Map.of("cancel", config.getString("text.cancel-word", "cancel")));
        play(player, "sounds.error");
    }

    private void reopenAfterInput(Player player, PendingInput input) {
        if (!player.isOnline()) return;
        switch (input.type()) {
            case START_RADIUS, MINIMUM_RADIUS, SHRINK_DELAY, SHRINK_BLOCKS, SHRINK_INTERVAL ->
                    menu.openBorder(player);
            case ADD_REWARD -> menu.openRewards(player);
            case NEW_KIT_NAME, RENAME_KIT -> menu.openKits(player, 0, input.selectKit());
            default -> menu.openBuilder(player);
        }
    }

    private void reloadAll(CommandSender sender) {
        if ((eventManager != null && eventManager.hasActive())
                || (tournamentManager != null && tournamentManager.hasActive())) {
            message(sender, "reload-active-blocked", Map.of());
            return;
        }
        if (!reloadConfigSafely()) {
            return;
        }
        dataStore.load();
        drafts.clear();
        pendingInputs.clear();
        if (menu != null) menu.clear();
        message(sender, "reloaded", Map.of());
    }

    private EventPreset defaultPreset() {
        String path = "defaults.";
        return new EventPreset(
                "",
                config.getString(path + "name", "New Event"),
                config.getString(path + "theme", firstTheme()),
                null,
                config.getInt(path + "border.start-radius", 500),
                config.getInt(path + "border.minimum-radius", 25),
                config.getInt(path + "border.shrink-delay-seconds", 120),
                config.getInt(path + "border.shrink-blocks", 25),
                config.getInt(path + "border.shrink-interval-seconds", 30),
                "",
                config.getInt(path + "players.minimum", 2),
                config.getInt(path + "players.maximum", 50),
                config.getInt(path + "players.maximum-winners", 1),
                config.getInt(path + "join-seconds", 300),
                config.getBoolean(path + "rules.allow-ender-pearls", false),
                config.getBoolean(path + "rules.allow-block-break", true),
                config.getBoolean(path + "rules.allow-block-place", true),
                config.getInt(path + "disconnect-grace-seconds", 60),
                DisconnectPolicy.parse(config.getString(path + "disconnect-policy", "ELIMINATE")),
                config.getStringList(path + "winner-commands"));
    }

    Set<String> themeIds() {
        ConfigurationSection section = config.getConfigurationSection("world-themes");
        return section == null ? Set.of("plains") : new LinkedHashSet<>(section.getKeys(false));
    }

    String firstTheme() {
        return themeIds().stream().findFirst().orElse("plains");
    }

    String themeName(String id) {
        return config.getString("world-themes." + id + ".name", id);
    }

    Material themeMaterial(String id) {
        return material(config.getString("world-themes." + id + ".material", "GRASS_BLOCK"), Material.GRASS_BLOCK);
    }

    List<String> themeLore(String id) {
        return config.getStringList("world-themes." + id + ".lore");
    }

    CollectionView data() {
        return new CollectionView(dataStore.presets(), dataStore.kits());
    }

    EventPreset preset(String id) {
        return dataStore.preset(id);
    }

    EventKit kit(String id) {
        return dataStore.kit(id);
    }

    YamlConfiguration config() {
        return config;
    }

    ShotzokCorePlugin plugin() {
        return plugin;
    }

    Component text(String value) {
        return ConfigText.item(value == null ? "" : value, Map.of());
    }

    Component text(String value, Map<String, String> replacements) {
        return ConfigText.item(value == null ? "" : value, replacements);
    }

    String replace(String input, Map<String, String> replacements) {
        String output = input == null ? "" : input;
        for (Map.Entry<String, String> entry : replacements.entrySet()) {
            output = output.replace("%" + entry.getKey() + "%", entry.getValue());
        }
        return output;
    }

    void message(CommandSender sender, String key, Map<String, String> replacements) {
        String fallback = switch (key) {
            case "eliminated-spectating" -> "&cEliminated in place #%place% &8| &eKills: %kills% &7— spectating. Use /event leave to return.";
            case "kill-credited" -> "&aYou eliminated %player%! &eEvent kills: %kills%";
            case "arena-controls-live-only" -> "&cArena controls require a live event.";
            case "border-control-usage" -> "&cUse /event admin border <radius> [seconds] or border shrink <blocks> [seconds]. Radius must be at least 1 and cannot increase.";
            case "border-controlled" -> "&aEvent border shrinking to radius %radius% over %seconds%s.";
            case "floor-control-usage" -> "&cUse /event admin floor <layers|bedrock>. Layers must be positive.";
            case "floor-no-bedrock" -> "&cThis event theme has no bedrock floor; ground removal was refused.";
            case "floor-controlled" -> "&aRemoving %layers% event ground layers to Y=%y%. Bedrock is preserved.";
            default -> key;
        };
        String raw = config.getString("messages." + key, fallback);
        if (raw != null && !raw.isBlank()) {
            sender.sendMessage(text(
                    config.getString("messages.prefix", "") + raw,
                    replacements));
        }
    }

    void play(Player player, String path) {
        if (!config.getBoolean(path + ".enabled", true)) return;
        String raw = config.getString(path + ".sound", "UI_BUTTON_CLICK");
        NamespacedKey key = NamespacedKey.minecraft(raw.toLowerCase(Locale.ROOT).replace('_', '.'));
        Sound sound = Registry.SOUNDS.get(key);
        if (sound != null) {
            player.playSound(player.getLocation(), sound,
                    (float) config.getDouble(path + ".volume", 0.8D),
                    (float) config.getDouble(path + ".pitch", 1.0D));
        }
    }

    Material material(String raw, Material fallback) {
        Material material = Material.matchMaterial(raw == null ? "" : raw);
        return material == null ? fallback : material;
    }

    private String displayErrors(List<String> errors) {
        List<String> labels = new ArrayList<>();
        for (String error : errors) {
            labels.add(config.getString("validation-labels." + error, error));
        }
        return String.join(", ", labels);
    }

    private boolean validName(String value) {
        return value != null && !value.isBlank() && value.length() <= config.getInt("limits.maximum-name-length", 40);
    }

    private int positive(String value) {
        int parsed = Integer.parseInt(value);
        if (parsed < 1) throw new IllegalArgumentException();
        return parsed;
    }

    private int nonNegative(String value) {
        int parsed = Integer.parseInt(value);
        if (parsed < 0) throw new IllegalArgumentException();
        return parsed;
    }

    private List<String> filter(List<String> values, String prefix) {
        String normalized = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        return values.stream().filter(value -> value.startsWith(normalized)).toList();
    }

    private void initializeConfig() {
        try {
            this.config = configLoader.loadInitialValidated(
                    WorldTravelConfigValidation::events);
            logConfigMutation();
        } catch (IOException exception) {
            plugin.getLogger().severe(
                    "Could not initialize events.yml: "
                            + exception.getMessage());
            throw new IllegalStateException(
                    "Could not initialize events.yml.",
                    exception);
        }
    }

    void broadcast(String key, Map<String, String> replacements) {
        String raw = config.getString("messages." + key, "");
        if (raw != null && !raw.isBlank()) {
            Bukkit.broadcast(text(
                    config.getString("messages.prefix", "") + raw,
                    replacements));
        }
    }

    String playerName(UUID uuid) {
        Player online = Bukkit.getPlayer(uuid);
        if (online != null) {
            return online.getName();
        }
        String name = Bukkit.getOfflinePlayer(uuid).getName();
        return name == null ? uuid.toString() : name;
    }

    private boolean reloadConfigSafely() {
        OwnerConfigLoader.ReloadResult<YamlConfiguration> result =
                configLoader.reloadValidated(WorldTravelConfigValidation::events);
        if (!result.accepted()) {
            return false;
        }
        this.config = result.value();
        logConfigMutation();
        return true;
    }

    private void logConfigMutation() {
        if (configLoader.lastLoadMutated()) {
            plugin.getLogger().info(
                    "Updated events.yml with missing default options.");
        }
    }

    enum InputType {
        PRESET_NAME("preset-name"),
        SEED("seed"),
        START_RADIUS("start-radius"),
        MINIMUM_RADIUS("minimum-radius"),
        SHRINK_DELAY("shrink-delay"),
        SHRINK_BLOCKS("shrink-blocks"),
        SHRINK_INTERVAL("shrink-interval"),
        MINIMUM_PLAYERS("minimum-players"),
        MAXIMUM_PLAYERS("maximum-players"),
        MAXIMUM_WINNERS("maximum-winners"),
        JOIN_SECONDS("join-seconds"),
        DISCONNECT_GRACE("disconnect-grace"),
        ADD_REWARD("winner-command"),
        NEW_KIT_NAME("kit-name"),
        RENAME_KIT("kit-name");

        private final String configKey;

        InputType(String configKey) {
            this.configKey = configKey;
        }
    }

    record PendingInput(InputType type, EventKit kit, boolean selectKit) {
    }

    record CollectionView(java.util.Collection<EventPreset> presets, java.util.Collection<EventKit> kits) {
    }
}
