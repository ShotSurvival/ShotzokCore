package com.shotzok.advancementxp.quest;

import com.shotzok.advancementxp.config.PluginConfig;
import com.shotzok.advancementxp.data.PlayerData;
import com.shotzok.advancementxp.data.PlayerDataService;
import com.shotzok.advancementxp.feedback.FeedbackService;
import com.shotzok.advancementxp.service.LevelChangeResult;
import com.shotzok.advancementxp.service.LevelService;
import com.shotzok.advancementxp.service.RebirthService;
import com.shotzok.advancementxp.text.Text;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.HashMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

public final class DailyQuestService {
    private final JavaPlugin plugin;
    private final File folder;
    private final PlayerDataService playerDataService;
    private final LevelService levelService;
    private final FeedbackService feedbackService;
    private final RebirthService rebirthService;
    private final Map<UUID, YamlConfiguration> dataCache = new HashMap<>();
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "shotzok-daily-quests-io");
        thread.setDaemon(true);
        return thread;
    });
    private String activeQuestDate = "";
    private List<DailyQuestDefinition> activeQuestCache = List.of();
    private PluginConfig config;

    public DailyQuestService(JavaPlugin plugin, File dataFolder, PluginConfig config, PlayerDataService playerDataService,
            LevelService levelService, FeedbackService feedbackService, RebirthService rebirthService) {
        this.plugin = plugin;
        this.folder = new File(dataFolder, "daily-quests");
        this.config = config;
        this.playerDataService = playerDataService;
        this.levelService = levelService;
        this.feedbackService = feedbackService;
        this.rebirthService = rebirthService;
        if (!folder.exists() && !folder.mkdirs()) {
            plugin.getLogger().warning("Could not create daily quest data folder.");
        }
    }

    public void setConfig(PluginConfig config) {
        this.config = config;
    }

    public List<DailyQuestDefinition> activeQuests() {
        String today = currentDate();
        if (today.equals(activeQuestDate)) {
            return activeQuestCache;
        }
        List<DailyQuestDefinition> pool = questPool();
        int count = Math.max(1, config.integer("daily-quests.active-count", 3));
        if (pool.size() <= count) {
            activeQuestDate = today;
            activeQuestCache = List.copyOf(pool);
            return activeQuestCache;
        }
        List<DailyQuestDefinition> shuffled = new ArrayList<>(pool);
        Collections.shuffle(shuffled, new java.util.Random(currentDate().hashCode()));
        activeQuestDate = today;
        activeQuestCache = shuffled.stream()
                .limit(count)
                .sorted(Comparator.comparing(DailyQuestDefinition::id))
                .toList();
        return activeQuestCache;
    }

    public String remaining() {
        ZoneId zone = ZoneId.systemDefault();
        ZonedDateTime now = ZonedDateTime.now(zone);
        ZonedDateTime nextReset = now.toLocalDate().plusDays(1).atStartOfDay(zone);
        long seconds = Math.max(0L, Duration.between(now, nextReset).getSeconds());
        long hours = seconds / 3600L;
        long minutes = (seconds % 3600L) / 60L;
        return hours + "h " + minutes + "m";
    }

    public int progress(Player player, DailyQuestDefinition quest) {
        YamlConfiguration data = data(player);
        ensureToday(data);
        return Math.max(0, data.getInt(path(quest.id()) + ".progress", 0));
    }

    public boolean complete(Player player, DailyQuestDefinition quest) {
        return progress(player, quest) >= quest.target();
    }

    public long effectiveXp(Player player, DailyQuestDefinition quest) {
        return rebirthService.effectiveXp(player, quest.xp(), RebirthService.XpSource.DAILY_QUEST);
    }

    public String xpMultiplier(Player player) {
        return rebirthService.formatMultiplier(rebirthService.xpMultiplier(playerDataService.get(player)));
    }

    public boolean claimed(Player player, DailyQuestDefinition quest) {
        YamlConfiguration data = data(player);
        ensureToday(data);
        return data.getBoolean(path(quest.id()) + ".claimed", false);
    }

    public boolean autoClaimAvailable(Player player) {
        return false;
    }

    public boolean autoClaimEnabled(Player player) {
        return false;
    }

    public void addProgress(Player player, DailyQuestType type, Material material, EntityType entityType, int amount) {
        if (!config.bool("daily-quests.enabled", true) || amount <= 0) {
            return;
        }
        YamlConfiguration data = data(player);
        ensureToday(data);
        boolean changed = false;
        List<DailyQuestDefinition> autoClaims = new ArrayList<>();
        for (DailyQuestDefinition quest : activeQuests()) {
            if (quest.type() != type || claimed(player, quest) || !matches(quest, material, entityType)) {
                continue;
            }
            String path = path(quest.id());
            int before = data.getInt(path + ".progress", 0);
            int after = Math.min(quest.target(), before + amount);
            if (after == before) {
                continue;
            }
            data.set(path + ".progress", after);
            changed = true;
            actionBar(player, quest, after);
            if (before < quest.target() && after >= quest.target()) {
                if (autoClaimEnabled(player)) {
                    autoClaims.add(quest);
                } else {
                    message(player, "completed", Map.of("quest", quest.name()));
                    play(player, "daily-quests.sounds.complete");
                }
            }
        }
        if (changed) {
            saveAsync(player, data);
        }
        autoClaims.forEach(quest -> claim(player, quest));
    }

    boolean tracksPlacedMaterial(Material material) {
        return activeQuests().stream().anyMatch(quest ->
                (quest.type() == DailyQuestType.MINE_BLOCKS || quest.type() == DailyQuestType.HARVEST_CROPS)
                        && (quest.materials().isEmpty() || quest.materials().contains(material)));
    }

    public void addAdvancementProgress(Player player, String advancementKey) {
        if (config.isIgnoredAdvancement(advancementKey)) {
            return;
        }
        addProgress(player, DailyQuestType.COMPLETE_ADVANCEMENTS, null, null, 1);
    }

    public void addUniquePlayerKill(Player killer, Player victim) {
        if (!config.bool("daily-quests.enabled", true)) {
            return;
        }
        YamlConfiguration data = data(killer);
        ensureToday(data);
        boolean changed = false;
        List<DailyQuestDefinition> autoClaims = new ArrayList<>();
        String victimId = victim.getUniqueId().toString();
        for (DailyQuestDefinition quest : activeQuests()) {
            if (quest.type() != DailyQuestType.KILL_PLAYERS || claimed(killer, quest)) {
                continue;
            }
            String path = path(quest.id());
            List<String> victims = new ArrayList<>(data.getStringList(path + ".unique-victims"));
            if (victims.contains(victimId)) {
                continue;
            }
            victims.add(victimId);
            int before = data.getInt(path + ".progress", 0);
            int after = Math.min(quest.target(), victims.size());
            data.set(path + ".unique-victims", victims);
            data.set(path + ".progress", after);
            changed = true;
            actionBar(killer, quest, after);
            if (before < quest.target() && after >= quest.target()) {
                if (autoClaimEnabled(killer)) {
                    autoClaims.add(quest);
                } else {
                    message(killer, "completed", Map.of("quest", quest.name()));
                    play(killer, "daily-quests.sounds.complete");
                }
            }
        }
        if (changed) {
            saveAsync(killer, data);
        }
        autoClaims.forEach(quest -> claim(killer, quest));
    }

    public boolean claim(Player player, DailyQuestDefinition quest) {
        YamlConfiguration data = data(player);
        ensureToday(data);
        if (claimed(player, quest)) {
            message(player, "already-claimed", Map.of("quest", quest.name()));
            return false;
        }
        if (!complete(player, quest)) {
            message(player, "not-complete", Map.of("quest", quest.name()));
            return false;
        }
        data.set(path(quest.id()) + ".claimed", true);
        if (!saveAndWait(player, data)) {
            data.set(path(quest.id()) + ".claimed", false);
            message(player, "claim-failed", Map.of("quest", quest.name()));
            return false;
        }

        PlayerData playerData = playerDataService.get(player);
        int oldLevel = playerData.level();
        long oldXp = playerData.xp();
        long xp = rebirthService.effectiveXp(playerData, quest.xp(), RebirthService.XpSource.DAILY_QUEST);
        LevelChangeResult result = levelService.addXp(playerData, xp);
        if (!playerDataService.saveAndWait(playerData)) {
            playerData.setLevel(oldLevel);
            playerData.setXp(oldXp);
            data.set(path(quest.id()) + ".claimed", false);
            if (!saveAndWait(player, data)) {
                plugin.getLogger().severe("Could not roll back failed daily quest XP claim for "
                        + player.getUniqueId() + " and quest " + quest.id() + ".");
            }
            message(player, "claim-failed", Map.of("quest", quest.name()));
            return false;
        }
        feedbackService.sendQuestXpFeedback(player, xp, result);
        message(player, "claimed", Map.of(
                "quest", quest.name(),
                "xp", String.valueOf(xp),
                "base_xp", String.valueOf(quest.xp()),
                "xp_multiplier", xpMultiplier(player)));
        play(player, "daily-quests.sounds.claim");
        return true;
    }

    public boolean forceComplete(Player player, String questId) {
        DailyQuestDefinition quest = quest(questId);
        if (quest == null) {
            return false;
        }
        YamlConfiguration data = data(player);
        ensureToday(data);
        data.set(path(quest.id()) + ".progress", quest.target());
        saveAsync(player, data);
        actionBar(player, quest, quest.target());
        if (autoClaimEnabled(player)) {
            return claim(player, quest);
        }
        message(player, "completed", Map.of("quest", quest.name()));
        play(player, "daily-quests.sounds.complete");
        return true;
    }

    public boolean reset(Player player, String questId) {
        DailyQuestDefinition quest = quest(questId);
        if (quest == null) {
            return false;
        }
        YamlConfiguration data = data(player);
        ensureToday(data);
        data.set(path(quest.id()), null);
        saveAsync(player, data);
        return true;
    }

    public void resetAll(UUID uuid) throws IOException {
        dataCache.remove(uuid);
        Files.deleteIfExists(file(uuid).toPath());
    }

    public void shutdown() {
        ioExecutor.shutdown();
        try {
            if (!ioExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
                plugin.getLogger().warning("Daily quest writes did not flush within five seconds.");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    private DailyQuestDefinition quest(String questId) {
        if (questId == null || questId.isBlank()) {
            return null;
        }
        return activeQuests().stream()
                .filter(quest -> quest.id().equalsIgnoreCase(questId))
                .findFirst()
                .orElse(null);
    }

    private List<DailyQuestDefinition> questPool() {
        List<Map<?, ?>> maps = config.mapList("daily-quests.pool");
        List<DailyQuestDefinition> quests = new ArrayList<>();
        for (Map<?, ?> map : maps) {
            String id = string(map, "id", "");
            if (id.isBlank()) {
                continue;
            }
            DailyQuestType type;
            try {
                type = DailyQuestType.valueOf(string(map, "type", "MINE_BLOCKS").toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException exception) {
                plugin.getLogger().warning("Invalid daily quest type for " + id + ".");
                continue;
            }
            Material icon = Material.matchMaterial(string(map, "icon", Material.PAPER.name()));
            quests.add(new DailyQuestDefinition(
                    id.toLowerCase(Locale.ROOT),
                    type,
                    string(map, "name", id),
                    stringList(map, "lore"),
                    icon == null ? Material.PAPER : icon,
                    Math.max(1, integer(map, "target", 1)),
                    Math.max(0L, longValue(map, "xp", 0L)),
                    materials(map),
                    entityTypes(map)
            ));
        }
        return quests;
    }

    private boolean matches(DailyQuestDefinition quest, Material material, EntityType entityType) {
        if (!quest.materials().isEmpty() && material != null && !quest.materials().contains(material)) {
            return false;
        }
        if (!quest.entityTypes().isEmpty() && entityType != null && !quest.entityTypes().contains(entityType)) {
            return false;
        }
        return true;
    }

    private List<Material> materials(Map<?, ?> map) {
        return stringList(map, "materials").stream()
                .map(Material::matchMaterial)
                .filter(material -> material != null)
                .toList();
    }

    private List<EntityType> entityTypes(Map<?, ?> map) {
        List<EntityType> types = new ArrayList<>();
        for (String raw : stringList(map, "entity-types")) {
            try {
                types.add(EntityType.valueOf(raw.toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException ignored) {
                plugin.getLogger().warning("Invalid daily quest entity type: " + raw);
            }
        }
        return types;
    }

    private YamlConfiguration data(Player player) {
        return dataCache.computeIfAbsent(player.getUniqueId(), ignored ->
                YamlConfiguration.loadConfiguration(file(player)));
    }

    private void ensureToday(YamlConfiguration data) {
        String today = currentDate();
        if (!today.equals(data.getString("date", ""))) {
            data.set("date", today);
            data.set("quests", null);
        }
    }

    private CompletableFuture<Boolean> saveAsync(Player player, YamlConfiguration data) {
        String contents = data.saveToString();
        File target = file(player);
        return CompletableFuture.supplyAsync(() -> writeAtomic(target, contents), ioExecutor);
    }

    private boolean saveAndWait(Player player, YamlConfiguration data) {
        try {
            return saveAsync(player, data).get();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return false;
        } catch (java.util.concurrent.ExecutionException exception) {
            plugin.getLogger().severe("Could not save daily quest data for " + player.getUniqueId()
                    + ": " + exception.getMessage());
            return false;
        }
    }

    private boolean writeAtomic(File target, String contents) {
        File temp = new File(target.getParentFile(), target.getName() + ".tmp");
        try {
            Files.writeString(temp.toPath(), contents);
            try {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException exception) {
            plugin.getLogger().severe("Could not save daily quest data " + target.getName() + ": "
                    + exception.getMessage());
            return false;
        }
    }

    private File file(Player player) {
        return file(player.getUniqueId());
    }

    private File file(UUID uuid) {
        return new File(folder, uuid + ".yml");
    }

    private String currentDate() {
        return LocalDate.now(ZoneId.systemDefault()).toString();
    }

    private String path(String id) {
        return "quests." + id;
    }

    private String string(Map<?, ?> map, String key, String fallback) {
        Object value = map.get(key);
        return value == null ? fallback : String.valueOf(value);
    }

    private int integer(Map<?, ?> map, String key, int fallback) {
        Object value = map.get(key);
        return value instanceof Number number ? number.intValue() : fallback;
    }

    private long longValue(Map<?, ?> map, String key, long fallback) {
        Object value = map.get(key);
        return value instanceof Number number ? number.longValue() : fallback;
    }

    @SuppressWarnings("unchecked")
    private List<String> stringList(Map<?, ?> map, String key) {
        Object value = map.get(key);
        if (value instanceof List<?> list) {
            return list.stream().map(String::valueOf).toList();
        }
        if (value instanceof String string && !string.isBlank()) {
            return List.of(string);
        }
        return List.of();
    }

    private void message(Player player, String key, Map<String, String> replacements) {
        String raw = config.string("daily-quests.messages." + key, "");
        if (raw.isBlank()) {
            return;
        }
        String output = raw;
        for (Map.Entry<String, String> entry : replacements.entrySet()) {
            output = output.replace("%" + entry.getKey() + "%", entry.getValue());
        }
        player.sendMessage(Text.component(output));
    }

    private void actionBar(Player player, DailyQuestDefinition quest, int progress) {
        if (!config.bool("daily-quests.actionbar.enabled", true)) {
            return;
        }
        String raw = progress >= quest.target()
                ? config.string("daily-quests.actionbar.complete-text", "&a%quest% complete! &7Open /quest")
                : config.string("daily-quests.actionbar.progress-text", "&e%quest% &7%progress%/%target%");
        String output = raw
                .replace("%quest%", quest.name())
                .replace("%progress%", String.valueOf(progress))
                .replace("%target%", String.valueOf(quest.target()))
                .replace("%xp%", String.valueOf(effectiveXp(player, quest)))
                .replace("%base_xp%", String.valueOf(quest.xp()))
                .replace("%xp_multiplier%", xpMultiplier(player));
        if (!output.isBlank()) {
            player.sendActionBar(Text.component(output));
        }
    }

    private void play(Player player, String path) {
        if (!config.bool(path + ".enabled", true)) {
            return;
        }
        try {
            Sound sound = com.shotzok.core.sound.ConfiguredSoundAdapter.byName(config.string(path + ".sound", "UI_BUTTON_CLICK"));
            player.playSound(player.getLocation(), sound, (float) config.decimal(path + ".volume", 1.0D), (float) config.decimal(path + ".pitch", 1.0D));
        } catch (IllegalArgumentException exception) {
            plugin.getLogger().warning("Invalid daily quest sound at " + path + ".");
        }
    }
}
