package com.shotzok.challenges.sell;

import com.shotzok.challenges.ChallengeCategory;
import com.shotzok.challenges.ChallengeConfigPresentation;
import com.shotzok.core.OwnerConfigLoader;
import com.shotzok.core.OwnerConfigProfile;
import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.money.MoneyAmount;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/** Strict Phase 3 owner configuration and one-way legacy model migration. */
public final class SellChallengeConfigLoader {
    public static final String RESOURCE_NAME = "challenges.yml";
    public static final int SCHEMA_VERSION = 4;
    private static final List<String> SAFE_INFRASTRUCTURE_DEFAULTS =
            List.of(
                    "database.busy-timeout-millis",
                    "database.queue-capacity",
                    "database.shutdown-timeout-millis",
                    "database.backup-retention-count",
                    "database.integrity-check-on-startup",
                    "consumer.batch-size",
                    "consumer.idle-delay-millis",
                    "consumer.retry-delay-millis");
    private static final Map<String, List<String>> LEGACY_MOB_DROPS = Map.of(
            "zombies", List.of("ROTTEN_FLESH"),
            "skeletons", List.of("BONE", "ARROW"),
            "creepers", List.of("GUNPOWDER"),
            "spiders", List.of("STRING", "SPIDER_EYE"),
            "pillagers", List.of("CROSSBOW", "ARROW"));
    private static final Map<String, String> LEGACY_XP_TEXT_DEFAULTS = Map.of(
            "gui.pending-status", "&eXP award pending",
            "messages.ready-to-claim",
            "&a%challenge% is complete! &eClaim %xp% XP in /challenges.",
            "messages.claim-pending",
            "&eYour %challenge% XP award is safely pending.",
            "messages.claimed",
            "&aClaimed %xp% XP for %challenge%! &7Your next run has started.",
            "messages.claim-failed",
            "&cThe XP award is safely retained for retry.");
    private static final List<String> LEGACY_XP_CHALLENGE_LORE = List.of(
            "&f%objective%",
            "&6+%xp% XP",
            "&f%progress%&7/%target% &8(%percent%%)",
            "&7Remaining: &f%remaining%",
            "%status%");

    private final File file;
    private final OwnerConfigLoader configLoader;

    public SellChallengeConfigLoader(ShotzokCorePlugin plugin) {
        this.file = new File(plugin.getDataFolder(), RESOURCE_NAME);
        this.configLoader = new OwnerConfigLoader(
                plugin,
                OwnerConfigProfile.CHALLENGES,
                SellChallengeConfigLoader::migrate);
    }

    public SellChallengeConfig load() throws IOException {
        return configLoader.loadInitialValidated(this::parse);
    }

    public SellChallengeConfig updateDefinitions(
            OwnerConfigLoader.ConfigMutation mutation
    ) throws IOException {
        return configLoader.updateTopLevelSectionsValidated(
                List.of("definitions"),
                mutation,
                this::parse);
    }

    private SellChallengeConfig parse(YamlConfiguration yaml) throws IOException {
        ChallengeConfigPresentation.validate(yaml);
        ZoneId zone;
        LocalTime reset;
        try {
            zone = ZoneId.of(requiredString(yaml, "schedule.timezone"));
            reset = LocalTime.parse(requiredString(yaml, "schedule.reset-time"));
        } catch (DateTimeParseException | java.time.zone.ZoneRulesException exception) {
            throw new IOException(
                    "Invalid Challenge schedule timezone/reset-time.", exception);
        }

        EnumMap<ChallengeCategory, Integer> counts =
                new EnumMap<>(ChallengeCategory.class);
        counts.put(ChallengeCategory.FARMING,
                requiredInteger(yaml, "selection.farming-count"));
        counts.put(ChallengeCategory.MOB,
                requiredInteger(yaml, "selection.mob-count"));
        counts.put(ChallengeCategory.MINING,
                requiredInteger(yaml, "selection.mining-count"));

        List<SellChallengeDefinition> definitions = definitions(yaml);
        String fingerprint = configFingerprint(
                definitions,
                counts,
                zone,
                reset);
        try {
            return new SellChallengeConfig(
                    requiredBoolean(yaml, "enabled"),
                    zone,
                    reset,
                    counts,
                    definitions,
                    requiredInteger(yaml, "database.busy-timeout-millis"),
                    requiredInteger(yaml, "database.queue-capacity"),
                    requiredInteger(yaml, "database.shutdown-timeout-millis"),
                    requiredInteger(
                            yaml,
                            "database.backup-retention-count"),
                    requiredBoolean(yaml, "database.integrity-check-on-startup"),
                    requiredInteger(yaml, "consumer.batch-size"),
                    requiredInteger(yaml, "consumer.idle-delay-millis"),
                    requiredInteger(yaml, "consumer.retry-delay-millis"),
                    fingerprint,
                    yaml);
        } catch (IllegalArgumentException exception) {
            throw new IOException(
                    "challenges.yml violates a secure Phase 3 invariant: "
                            + exception.getMessage(),
                    exception);
        }
    }

    private static int schemaVersion(YamlConfiguration yaml) throws IOException {
        Object configured = yaml.get("schema-version");
        if (configured == null) {
            return 0;
        }
        boolean integral = configured instanceof Byte
                || configured instanceof Short
                || configured instanceof Integer
                || configured instanceof Long;
        if (!integral) {
            throw new IOException(
                    "Malformed challenges.yml schema-version; "
                            + "the file was left unchanged.");
        }
        long value = ((Number) configured).longValue();
        if (value < 0L || value > SCHEMA_VERSION) {
            throw new IOException(
                    "Unsupported challenges.yml schema-version " + value
                            + "; the file was left unchanged.");
        }
        return Math.toIntExact(value);
    }

    public File file() {
        return file;
    }

    private List<SellChallengeDefinition> definitions(
            YamlConfiguration yaml
    ) throws IOException {
        List<SellChallengeDefinition> result = new ArrayList<>();
        loadCategory(yaml, result, ChallengeCategory.FARMING, "farming");
        loadCategory(yaml, result, ChallengeCategory.MOB, "mobs");
        loadCategory(yaml, result, ChallengeCategory.MINING, "mining");
        Set<String> ids = new HashSet<>();
        for (SellChallengeDefinition definition : result) {
            if (!ids.add(definition.id())) {
                throw new IOException(
                        "Duplicate Challenge definition ID: " + definition.id());
            }
        }
        if (result.isEmpty()) {
            throw new IOException(
                    "challenges.yml contains no definitions; owner-removed "
                            + "definitions are not restored.");
        }
        return List.copyOf(result);
    }

    private void loadCategory(
            YamlConfiguration yaml,
            List<SellChallengeDefinition> result,
            ChallengeCategory category,
            String categoryKey
    ) throws IOException {
        String root = "definitions." + categoryKey;
        ConfigurationSection section = yaml.getConfigurationSection(root);
        if (section == null) {
            return;
        }
        for (String key : new TreeMap<String, Object>(section.getValues(false))
                .keySet()) {
            if (!key.matches("[a-z0-9][a-z0-9_-]{0,63}")) {
                throw new IOException(
                        "Invalid Challenge definition key: " + root + "." + key);
            }
            String path = root + "." + key;
            if (!yaml.isConfigurationSection(path)) {
                throw new IOException(
                        "Challenge definition must be a mapping: " + path);
            }
            boolean enabled = requiredBoolean(yaml, path + ".enabled");
            String name = requiredString(yaml, path + ".name");
            String objective = requiredDisplayString(
                    yaml,
                    path + ".objective");
            Material icon = currentItem(
                    requiredString(yaml, path + ".icon"),
                    path + ".icon");
            List<String> rawMaterials = requiredStringList(
                    yaml,
                    path + ".sell-materials");
            LinkedHashSet<Material> materials = new LinkedHashSet<>();
            for (String raw : rawMaterials) {
                Material material = currentItem(
                        raw,
                        path + ".sell-materials");
                if (!materials.add(material)) {
                    throw new IOException(
                            "Duplicate Challenge sell material " + material.name()
                                    + " in " + path + ".");
                }
            }
            MoneyAmount target;
            try {
                target = MoneyAmount.parse(
                        requiredString(yaml, path + ".target-money"));
            } catch (IllegalArgumentException exception) {
                throw new IOException(
                        "Invalid exact Money target in " + path
                                + ".target-money.",
                        exception);
            }
            if (!target.isPositive()) {
                throw new IOException(
                        "Challenge target must be positive: " + path);
            }
            long xp = requiredLong(yaml, path + ".keys");
            String id = category.name().toLowerCase(Locale.ROOT)
                    + "_" + key;
            try {
                result.add(new SellChallengeDefinition(
                        id,
                        key,
                        category,
                        enabled,
                        name,
                        objective,
                        icon,
                        materials,
                        target,
                        xp,
                        definitionFingerprint(
                                id,
                                category,
                                name,
                        objective,
                        icon,
                        materials,
                        target,
                        enabled,
                        xp)));
            } catch (IllegalArgumentException exception) {
                throw new IOException(
                        "Invalid Challenge definition " + path + ": "
                                + exception.getMessage(),
                        exception);
            }
        }
    }

    static void migrate(
            YamlConfiguration current,
            YamlConfiguration defaults
    ) throws IOException {
        if (schemaVersion(current) < SCHEMA_VERSION) {
            migrateLegacy(current, defaults);
        } else {
            copySafeDefaults(current, defaults);
        }
    }

    private static void migrateLegacy(
            YamlConfiguration current,
            YamlConfiguration defaults
    ) throws IOException {
        ConfigurationSection definitions =
                current.getConfigurationSection("definitions");
        if (definitions != null) {
            migrateCategory(current, "farming");
            migrateCategory(current, "mobs");
            migrateCategory(current, "mining");
        }
        migrateXpRewardsToKeys(current, defaults);
        current.set("schema-version", SCHEMA_VERSION);
        current.set("automatic-farms", null);
        current.set("gui.quests-slot", null);
        current.set("gui.quests-item", null);
        current.set("gui.collector-slot", null);
        current.set("gui.collector-item", null);
        current.set("messages.automatic-farms-disabled", null);
        current.set("messages.collector-link-mode", null);
        current.set("messages.collector-linked", null);
        current.set("messages.collector-unlinked", null);
        current.set("messages.collector-limit", null);
        current.set("messages.collector-owner-limit", null);
        current.set("messages.collector-invalid", null);
        current.set("messages.collector-broken", null);
        copySafeDefaults(current, defaults);
    }

    private static void migrateXpRewardsToKeys(
            YamlConfiguration current,
            YamlConfiguration defaults
    ) throws IOException {
        ConfigurationSection definitions =
                current.getConfigurationSection("definitions");
        if (definitions == null) {
            return;
        }
        for (String category : definitions.getKeys(false)) {
            ConfigurationSection entries = definitions.getConfigurationSection(category);
            if (entries == null) {
                continue;
            }
            for (String id : entries.getKeys(false)) {
                String path = "definitions." + category + "." + id;
                if (current.contains(path + ".keys")) {
                    current.set(path + ".xp", null);
                    continue;
                }
                long legacyXp = requiredLong(current, path + ".xp");
                if (legacyXp <= 0L) {
                    throw new IOException(
                            "Legacy Challenge XP must be positive: "
                                    + path + ".xp");
                }
                current.set(path + ".keys",
                        Math.max(1L, Math.round(legacyXp / 10.0D)));
                current.set(path + ".xp", null);
            }
        }
        for (Map.Entry<String, String> legacy :
                LEGACY_XP_TEXT_DEFAULTS.entrySet()) {
            if (Objects.equals(
                    current.getString(legacy.getKey()),
                    legacy.getValue())) {
                current.set(legacy.getKey(), defaults.get(legacy.getKey()));
            }
        }
        if (LEGACY_XP_CHALLENGE_LORE.equals(
                current.getStringList("gui.challenge-lore"))) {
            current.set(
                    "gui.challenge-lore",
                    defaults.getStringList("gui.challenge-lore"));
        }
    }

    private static void migrateCategory(
            YamlConfiguration current,
            String category
    ) throws IOException {
        String root = "definitions." + category;
        ConfigurationSection entries = current.getConfigurationSection(root);
        if (entries == null) {
            return;
        }
        for (String key : entries.getKeys(false)) {
            String path = root + "." + key;
            if (!current.isConfigurationSection(path)) {
                continue;
            }
            if (!current.isList(path + ".sell-materials")) {
                List<String> materials = legacyMaterials(
                        current,
                        category,
                        key,
                        path);
                current.set(path + ".sell-materials", materials);
            }
            if (!current.isString(path + ".target-money")) {
                long legacyTarget = current.getLong(path + ".target", 0L);
                if (legacyTarget <= 0L
                        || legacyTarget > MoneyAmount.HARD_MAX_CENTS) {
                    throw new IOException(
                            "Legacy Challenge target cannot be safely migrated: "
                                    + path + ".target");
                }
                current.set(
                        path + ".target-money",
                        MoneyAmount.ofCents(legacyTarget).format());
            }
            if (!current.contains(path + ".objective")
                    && (current.contains(path + ".target")
                    || current.contains(path + ".item-material")
                    || current.contains(path + ".entity-types")
                    || current.contains(path + ".block-materials"))) {
                current.set(
                        path + ".objective",
                        "Earn %target% by selling "
                                + humanMaterials(current.getStringList(
                                path + ".sell-materials")));
            }
            current.set(path + ".target", null);
            current.set(path + ".item-material", null);
            current.set(path + ".entity-types", null);
            current.set(path + ".block-materials", null);
            current.set(path + ".require-mature", null);
            current.set(path + ".automatic-maximum-amount", null);
        }
    }

    private static List<String> legacyMaterials(
            YamlConfiguration current,
            String category,
            String key,
            String path
    ) throws IOException {
        if (!category.equals("mobs")) {
            String material = current.getString(path + ".item-material", "");
            if (!material.isBlank()) {
                return List.of(material);
            }
        }
        List<String> mapped = LEGACY_MOB_DROPS.get(key);
        if (mapped != null) {
            return mapped;
        }
        throw new IOException(
                "Legacy Challenge needs an explicit owner mapping before "
                        + "migration: " + path + ".sell-materials");
    }

    private static boolean copySafeDefaults(
            YamlConfiguration current,
            YamlConfiguration defaults
    ) throws IOException {
        boolean changed = false;
        for (String path : SAFE_INFRASTRUCTURE_DEFAULTS) {
            if (!defaults.contains(path)) {
                throw new IOException(
                        "Packaged challenges.yml infrastructure default is missing: "
                                + path);
            }
            if (!current.contains(path)) {
                current.set(path, defaults.get(path));
                changed = true;
            }
        }
        return changed;
    }

    private static Material currentItem(String raw, String path)
            throws IOException {
        Material material = Material.matchMaterial(raw);
        if (material == null
                || material.isLegacy()
                || !material.isItem()
                || material.isAir()) {
            throw new IOException(
                    "Unknown or non-item Material in " + path + ": " + raw);
        }
        return material;
    }

    private static boolean requiredBoolean(
            YamlConfiguration yaml,
            String path
    ) throws IOException {
        if (!yaml.isBoolean(path)) {
            throw new IOException(
                    "challenges.yml value must be boolean: " + path);
        }
        return yaml.getBoolean(path);
    }

    private static String requiredString(
            YamlConfiguration yaml,
            String path
    ) throws IOException {
        if (!yaml.isString(path)) {
            throw new IOException(
                    "challenges.yml value must be text: " + path);
        }
        String value = yaml.getString(path);
        if (value == null || value.isBlank() || value.length() > 512) {
            throw new IOException(
                    "challenges.yml text is empty or too long: " + path);
        }
        return value;
    }

    private static String requiredDisplayString(
            YamlConfiguration yaml,
            String path
    ) throws IOException {
        if (!yaml.isString(path)) {
            throw new IOException(
                    "challenges.yml display value must be text: " + path);
        }
        String value = yaml.getString(path);
        if (value == null || value.isEmpty() || value.length() > 512) {
            throw new IOException(
                    "challenges.yml display value is empty or too long: "
                            + path);
        }
        return value;
    }

    private static List<String> requiredStringList(
            YamlConfiguration yaml,
            String path
    ) throws IOException {
        if (!yaml.isList(path)) {
            throw new IOException(
                    "challenges.yml value must be a text list: " + path);
        }
        List<?> raw = yaml.getList(path);
        if (raw == null || raw.isEmpty()
                || raw.stream().anyMatch(value -> !(value instanceof String)
                || ((String) value).isBlank())) {
            throw new IOException(
                    "challenges.yml value must be a non-empty text list: "
                            + path);
        }
        return raw.stream().map(String.class::cast).toList();
    }

    private static int requiredInteger(
            YamlConfiguration yaml,
            String path
    ) throws IOException {
        long value = requiredLong(yaml, path);
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            throw new IOException(
                    "challenges.yml integer is out of range: " + path);
        }
        return (int) value;
    }

    private static long requiredLong(
            YamlConfiguration yaml,
            String path
    ) throws IOException {
        Object raw = yaml.get(path);
        if (!(raw instanceof Byte
                || raw instanceof Short
                || raw instanceof Integer
                || raw instanceof Long)) {
            throw new IOException(
                    "challenges.yml value must be a whole integer: " + path);
        }
        return ((Number) raw).longValue();
    }

    private static String humanMaterials(List<String> materials) {
        return materials.stream()
                .map(value -> value.toLowerCase(Locale.ROOT)
                        .replace('_', ' '))
                .sorted()
                .collect(java.util.stream.Collectors.joining(", "));
    }

    private static String definitionFingerprint(
            String id,
            ChallengeCategory category,
            String name,
            String objective,
            Material icon,
            Set<Material> materials,
            MoneyAmount target,
            boolean enabled,
            long xp
    ) throws IOException {
        MessageDigest digest = sha256();
        digest.update(id.getBytes(StandardCharsets.UTF_8));
        digest.update((byte) 0);
        digest.update(category.name().getBytes(StandardCharsets.US_ASCII));
        digest.update((byte) 0);
        digest.update(name.getBytes(StandardCharsets.UTF_8));
        digest.update((byte) 0);
        digest.update(objective.getBytes(StandardCharsets.UTF_8));
        digest.update((byte) 0);
        digest.update(icon.getKey().toString().getBytes(StandardCharsets.US_ASCII));
        digest.update((byte) 0);
        materials.stream().map(material -> material.getKey().toString())
                .sorted()
                .forEach(material -> {
                    digest.update(material.getBytes(StandardCharsets.US_ASCII));
                    digest.update((byte) 0);
                });
        digest.update(ByteBuffer.allocate(Long.BYTES)
                .putLong(target.cents())
                .array());
        digest.update((byte) (enabled ? 1 : 0));
        digest.update(ByteBuffer.allocate(Long.BYTES).putLong(xp).array());
        return HexFormat.of().formatHex(digest.digest());
    }

    private static String configFingerprint(
            List<SellChallengeDefinition> definitions,
            Map<ChallengeCategory, Integer> counts,
            ZoneId zone,
            LocalTime reset
    ) throws IOException {
        MessageDigest digest = sha256();
        digest.update(zone.getId().getBytes(StandardCharsets.UTF_8));
        digest.update((byte) 0);
        digest.update(reset.toString().getBytes(StandardCharsets.US_ASCII));
        for (ChallengeCategory category : ChallengeCategory.values()) {
            digest.update(category.name().getBytes(StandardCharsets.US_ASCII));
            digest.update(ByteBuffer.allocate(Integer.BYTES)
                    .putInt(counts.getOrDefault(category, -1))
                    .array());
        }
        definitions.stream().sorted(
                        java.util.Comparator.comparing(
                                SellChallengeDefinition::id))
                .forEach(definition ->
                        digest.update(HexFormat.of().parseHex(
                                definition.fingerprint())));
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest sha256() throws IOException {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new IOException("SHA-256 is unavailable.", exception);
        }
    }
}
