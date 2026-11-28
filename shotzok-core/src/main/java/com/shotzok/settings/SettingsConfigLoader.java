package com.shotzok.settings;

import com.shotzok.core.AtomicConfigWriter;
import com.shotzok.core.ConfigBackups;
import com.shotzok.core.ConfigMergePolicy;
import com.shotzok.core.StrictYamlConfigLoader;
import com.shotzok.core.gui.GuiConfigValidation;
import com.shotzok.core.sound.ConfiguredSoundAdapter;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/** Strict, last-known-good lifecycle for the owner-managed Settings config. */
final class SettingsConfigLoader {
    static final String CATEGORY_MIGRATION_MARKER =
            "config-migrations.settings-category-layout";
    static final int CATEGORY_MIGRATION_VERSION = 3;

    private static final List<String> OWNER_MANAGED_SECTIONS = List.of(
            "main-menu.buttons",
            "settings",
            "settings-categories",
            "fallback-gui.category-slots",
            "fallback-gui.setting-slots");

    private static final CategoryLayout CURRENT_LAYOUT =
            new CategoryLayout(List.of(
                    new Category("economy", List.of(
                            "receive-payments",
                            "payment-chat-messages",
                            "sell-cash-payout",
                            "auction-purchase-confirmation",
                            "auction-sounds",
                            "auction-sold-notifications",
                            "shop-funding", "auction-funding")),
                    new Category("scoreboard", List.of(
                            "scoreboard",
                            "scoreboard-money",
                            "scoreboard-keys",
                            "scoreboard-kills",
                            "scoreboard-deaths",
                            "scoreboard-playtime",
                            "scoreboard-ping")),
                    new Category("chat", List.of(
                            "public-chat",
                            "private-messages",
                            "advancement-messages",
                            "death-messages")),
                    new Category("notifications", List.of(
                            "advancementxp-feedback",
                            "passive-key-notifications")),
                    new Category("visuals", List.of("night-vision")),
                    new Category("general", List.of(
                            "mob-spawning",
                            "mob-targeting",
                            "phantom-targeting",
                            "challenge-auto-claim")),
                    new Category("tpa", List.of(
                            "tpa-auto-accept",
                            "tpa-chat-messages",
                            "outgoing-tpa-confirmation",
                            "incoming-tpa-confirmation",
                            "receive-tpa-requests",
                            "receive-tpahere-requests"))));

    private static final CategoryLayout PRE_JOIN_LEAVE_RETIREMENT_LAYOUT =
            new CategoryLayout(List.of(
                    new Category("economy", List.of(
                            "receive-payments",
                            "payment-chat-messages",
                            "auction-purchase-confirmation",
                            "auction-sounds",
                            "auction-sold-notifications")),
                    new Category("scoreboard", List.of(
                            "scoreboard",
                            "scoreboard-money",
                            "scoreboard-keys",
                            "scoreboard-kills",
                            "scoreboard-deaths",
                            "scoreboard-playtime",
                            "scoreboard-ping")),
                    new Category("chat", List.of(
                            "public-chat",
                            "private-messages",
                            "advancement-messages",
                            "join-leave-messages",
                            "death-messages")),
                    new Category("notifications", List.of(
                            "advancementxp-feedback",
                            "passive-key-notifications")),
                    new Category("visuals", List.of("night-vision")),
                    new Category("general", List.of(
                            "mob-spawning",
                            "mob-targeting",
                            "phantom-targeting",
                            "challenge-auto-claim")),
                    new Category("tpa", List.of(
                            "tpa-auto-accept",
                            "tpa-chat-messages",
                            "outgoing-tpa-confirmation",
                            "incoming-tpa-confirmation",
                            "receive-tpa-requests",
                            "receive-tpahere-requests"))));

    private static final Map<CategoryLayout, String> HISTORICAL_LAYOUTS =
            historicalLayouts();

    private final Path configFile;
    private final Path backupDirectory;
    private final ResourceSource bundledSource;
    private final Consumer<String> warning;
    private final BackupOperation backupOperation;
    private final WriteOperation writeOperation;
    private YamlConfiguration active;
    private Optional<String> lastMigration = Optional.empty();
    private boolean customLayoutWarningEmitted;
    private boolean protectedAbsenceWarningEmitted;

    SettingsConfigLoader(
            Path configFile,
            Path backupDirectory,
            ResourceSource bundledSource,
            Consumer<String> warning
    ) {
        this(
                configFile,
                backupDirectory,
                bundledSource,
                warning,
                ConfigBackups::backupRequired,
                AtomicConfigWriter::write);
    }

    SettingsConfigLoader(
            Path configFile,
            Path backupDirectory,
            ResourceSource bundledSource,
            Consumer<String> warning,
            BackupOperation backupOperation,
            WriteOperation writeOperation
    ) {
        this.configFile = Objects.requireNonNull(configFile, "configFile")
                .toAbsolutePath()
                .normalize();
        this.backupDirectory = Objects.requireNonNull(
                        backupDirectory,
                        "backupDirectory")
                .toAbsolutePath()
                .normalize();
        this.bundledSource = Objects.requireNonNull(
                bundledSource,
                "bundledSource");
        this.warning = Objects.requireNonNull(warning, "warning");
        this.backupOperation = Objects.requireNonNull(
                backupOperation,
                "backupOperation");
        this.writeOperation = Objects.requireNonNull(
                writeOperation,
                "writeOperation");
    }

    YamlConfiguration loadInitial(Path legacyConfig) throws IOException {
        if (!Files.exists(configFile, LinkOption.NOFOLLOW_LINKS)) {
            createInitialConfig(legacyConfig);
        }
        YamlConfiguration candidate = loadCandidate();
        active = candidate;
        return candidate;
    }

    boolean reload() {
        try {
            YamlConfiguration candidate = loadCandidate();
            active = candidate;
            return true;
        } catch (IOException exception) {
            warning.accept(
                    "Settings reload rejected; the previous validated "
                            + "configuration remains active: "
                            + boundedReason(exception));
            return false;
        }
    }

    YamlConfiguration active() {
        if (active == null) {
            throw new IllegalStateException(
                    "Settings configuration has not been initialized.");
        }
        return active;
    }

    Optional<String> lastMigration() {
        return lastMigration;
    }

    private void createInitialConfig(Path legacyConfig) throws IOException {
        String raw;
        if (legacyConfig != null
                && Files.exists(legacyConfig, LinkOption.NOFOLLOW_LINKS)) {
            raw = StrictYamlConfigLoader.load(legacyConfig).raw();
        } else {
            byte[] bundled = bundledSource.read();
            raw = decodeUtf8(bundled, "bundled settings.yml");
            StrictYamlConfigLoader.parse("bundled settings.yml", raw);
        }
        writeOperation.write(configFile, raw.getBytes(StandardCharsets.UTF_8));
        StrictYamlConfigLoader.LoadedYaml written =
                StrictYamlConfigLoader.load(configFile);
        if (!written.raw().equals(raw)) {
            throw new IOException(
                    "Initial settings.yml write did not verify.");
        }
        validateCandidate(written.yaml());
    }

    private YamlConfiguration loadCandidate() throws IOException {
        lastMigration = Optional.empty();
        StrictYamlConfigLoader.LoadedYaml loaded =
                StrictYamlConfigLoader.load(configFile);
        String bundledRaw = decodeUtf8(
                bundledSource.read(),
                "bundled settings.yml");
        YamlConfiguration defaults = StrictYamlConfigLoader.parse(
                "bundled settings.yml",
                bundledRaw).yaml();
        validateCandidate(defaults);
        CategoryLayout defaultLayout = categoryLayout(defaults);
        if (!CURRENT_LAYOUT.equals(defaultLayout)) {
            throw new IOException(
                    "Bundled Settings categories do not match the reviewed layout.");
        }

        YamlConfiguration current = loaded.yaml();
        validateCandidate(current);
        warnAboutProtectedAbsences(current);
        int migrationVersion = migrationVersion(current);
        CategoryLayout currentLayout = categoryLayout(current);
        if (CURRENT_LAYOUT.equals(currentLayout)) {
            return current;
        }

        String historical = currentLayout != null
                && migrationVersion < CATEGORY_MIGRATION_VERSION
                ? HISTORICAL_LAYOUTS.get(currentLayout)
                : null;
        if (historical == null) {
            preserveCustomLayout(currentLayout);
            return current;
        }

        applyReviewedLayout(current, defaults);
        removeRetiredJoinLeaveConfig(current);
        ShotzokSettingsPlugin.addMainMenuButton(
                current, defaults, "auction", warning);
        ShotzokSettingsPlugin.addMainMenuButton(
                current, defaults, "sell", warning);
        ShotzokSettingsPlugin.addMainMenuButton(
                current, defaults, "rtp", warning);
        current.set(CATEGORY_MIGRATION_MARKER, CATEGORY_MIGRATION_VERSION);
        String migrated = current.saveToString();
        StrictYamlConfigLoader.parse("migrated settings.yml", migrated);
        validateCandidate(current);

        backupOperation.backup(configFile, backupDirectory);
        try {
            writeOperation.write(
                    configFile,
                    migrated.getBytes(StandardCharsets.UTF_8));
            StrictYamlConfigLoader.LoadedYaml written =
                    StrictYamlConfigLoader.load(configFile);
            if (!written.raw().equals(migrated)) {
                throw new IOException("settings.yml write did not verify.");
            }
            validateCandidate(written.yaml());
            lastMigration = Optional.of(historical);
            return written.yaml();
        } catch (IOException failure) {
            retainOriginalBytes(loaded.raw(), failure);
            throw failure;
        }
    }

    static void validateCandidate(YamlConfiguration candidate)
            throws IOException {
        Objects.requireNonNull(candidate, "candidate");
        if (candidate.contains("purchase-notifications.sound")) {
            ConfiguredSoundAdapter.read(
                    candidate, "purchase-notifications.sound");
        }

        positiveInt(candidate, "dialog.button-width");
        positiveInt(candidate, "dialog.columns");
        validateSettingsMenu(candidate);
        validateMainMenu(candidate);
        validateCategories(candidate);
    }

    private static void validateSettingsMenu(YamlConfiguration candidate)
            throws IOException {
        if (!candidate.contains("fallback-gui")) {
            return;
        }
        int size = candidate.contains("fallback-gui.size")
                ? GuiConfigValidation.inventorySize(
                candidate, "fallback-gui.size")
                : 45;
        for (String path : List.of(
                "fallback-gui.category-slots",
                "fallback-gui.setting-slots",
                "fallback-gui.slots")) {
            if (candidate.contains(path)) {
                GuiConfigValidation.slots(candidate, path, size);
            }
        }
        for (String path : List.of(
                "fallback-gui.back-slot",
                "fallback-gui.close-slot")) {
            if (candidate.contains(path)) {
                GuiConfigValidation.slot(candidate, path, size);
            }
        }
        for (String path : List.of(
                "fallback-gui.enabled-material",
                "fallback-gui.disabled-material",
                "fallback-gui.locked-material",
                "fallback-gui.filler.material")) {
            if (candidate.contains(path)) {
                GuiConfigValidation.material(candidate, path);
            }
        }
        if (candidate.contains("fallback-gui.item-lore")) {
            GuiConfigValidation.lore(candidate, "fallback-gui.item-lore");
        }
    }

    private static void validateMainMenu(YamlConfiguration candidate)
            throws IOException {
        if (!candidate.contains("main-menu")) {
            return;
        }
        positiveInt(candidate, "main-menu.button-width");
        positiveInt(candidate, "main-menu.columns");
        int size = candidate.contains("main-menu.fallback-gui.size")
                ? GuiConfigValidation.inventorySize(
                candidate, "main-menu.fallback-gui.size")
                : 36;
        if (candidate.contains("main-menu.fallback-gui.filler.material")) {
            GuiConfigValidation.material(
                    candidate, "main-menu.fallback-gui.filler.material");
        }
        if (candidate.contains("main-menu.fallback-gui.item-lore")) {
            GuiConfigValidation.lore(
                    candidate, "main-menu.fallback-gui.item-lore");
        }
        ConfigurationSection buttons = candidate.getConfigurationSection(
                "main-menu.buttons");
        if (buttons == null) {
            return;
        }
        Set<Integer> occupied = new LinkedHashSet<>();
        for (String id : buttons.getKeys(false)) {
            String path = "main-menu.buttons." + id;
            GuiConfigValidation.slot(candidate, path + ".slot", size);
            GuiConfigValidation.material(candidate, path + ".material");
            if (!candidate.isString(path + ".label")
                    || !candidate.isString(path + ".command")) {
                throw new IOException(
                        "Main-menu label and command must be text: " + path);
            }
            int slot = candidate.getInt(path + ".slot");
            if (!occupied.add(slot)) {
                throw new IOException(
                        "Main-menu buttons cannot share slot " + slot + ".");
            }
        }
    }

    private static void validateCategories(YamlConfiguration candidate)
            throws IOException {
        ConfigurationSection categories = candidate.getConfigurationSection(
                "settings-categories");
        if (categories == null) {
            return;
        }
        for (String id : categories.getKeys(false)) {
            String path = "settings-categories." + id;
            if (candidate.contains(path + ".label")
                    && (!candidate.isString(path + ".label")
                    || candidate.getString(path + ".label", "").isBlank())) {
                throw new IOException(
                        "Settings category display label is invalid: " + path);
            }
            if (candidate.contains(path + ".material")) {
                GuiConfigValidation.material(candidate, path + ".material");
            }
            if (candidate.contains(path + ".lore")) {
                GuiConfigValidation.lore(candidate, path + ".lore");
            }
            Object rawSettings = candidate.get(path + ".settings");
            if (rawSettings == null) {
                continue;
            }
            if (!(rawSettings instanceof List<?> settings)
                    || settings.stream().anyMatch(value -> !(value instanceof String))) {
                throw new IOException(
                        "Settings category membership must be a text list: "
                                + path);
            }
            for (Object value : settings) {
                String key = (String) value;
                String label = "settings." + key + ".label";
                if (candidate.contains(label)
                        && (!candidate.isString(label)
                        || candidate.getString(label, "").isBlank())) {
                    throw new IOException(
                            "Listed setting has an invalid display label: " + key);
                }
            }
        }
    }

    private static void positiveInt(
            YamlConfiguration candidate,
            String path
    ) throws IOException {
        if (!candidate.contains(path)) {
            return;
        }
        if (!candidate.isInt(path) || candidate.getInt(path) <= 0) {
            throw new IOException("Expected a positive integer: " + path);
        }
    }

    private void preserveCustomLayout(CategoryLayout currentLayout) {
        if (customLayoutWarningEmitted) {
            return;
        }
        customLayoutWarningEmitted = true;

        if (currentLayout == null
                && !ConfigMergePolicy.mayRestoreMissingChild(
                "",
                "settings-categories",
                OWNER_MANAGED_SECTIONS)) {
            warning.accept(
                    "Settings owner category layout is absent; the protected "
                            + "section was not restored.");
            return;
        }

        Set<String> listed = new LinkedHashSet<>();
        if (currentLayout != null) {
            currentLayout.categories().forEach(
                    category -> listed.addAll(category.settings()));
        }
        List<String> missing = CURRENT_LAYOUT.categories().stream()
                .flatMap(category -> category.settings().stream())
                .filter(setting -> !listed.contains(setting))
                .distinct()
                .toList();
        if (missing.isEmpty()) {
            warning.accept(
                    "Custom Settings category order was preserved; automatic "
                            + "category migration is disabled for this layout.");
            return;
        }
        String sample = String.join(", ", missing.stream().limit(5).toList());
        String suffix = missing.size() > 5 ? ", ..." : "";
        warning.accept(
                "Custom Settings categories were preserved; "
                        + missing.size()
                        + " supported setting(s) remain unlisted: "
                        + sample
                        + suffix
                        + ".");
    }

    private void warnAboutProtectedAbsences(YamlConfiguration current) {
        if (protectedAbsenceWarningEmitted) {
            return;
        }
        List<String> missing = OWNER_MANAGED_SECTIONS.stream()
                .filter(path -> !current.contains(path))
                .filter(path -> !ConfigMergePolicy.mayRestoreMissingChild(
                        parentPath(path),
                        path,
                        OWNER_MANAGED_SECTIONS))
                .toList();
        if (missing.isEmpty()) {
            return;
        }
        protectedAbsenceWarningEmitted = true;
        warning.accept(
                "Settings owner-managed section(s) are absent and were not "
                        + "restored: "
                        + String.join(", ", missing)
                        + ".");
    }

    private static String parentPath(String path) {
        int separator = path.lastIndexOf('.');
        return separator < 0 ? "" : path.substring(0, separator);
    }

    private static void applyReviewedLayout(
            YamlConfiguration current,
            YamlConfiguration defaults
    ) throws IOException {
        if (!current.contains("settings.sell-cash-payout")) {
            current.set("settings.sell-cash-payout", defaults.get("settings.sell-cash-payout"));
        }
        for (String key : List.of("shop-funding", "auction-funding")) {
            if (!current.contains("settings." + key)) current.set("settings." + key, defaults.get("settings." + key));
        }
        if (!current.contains("defaults.payment-chat-messages")) {
            current.set("defaults.payment-chat-messages",
                    defaults.getBoolean("defaults.payment-chat-messages", true));
        }
        if (!current.contains("settings.payment-chat-messages")) {
            current.set("settings.payment-chat-messages",
                    defaults.get("settings.payment-chat-messages"));
        }
        for (Category category : CURRENT_LAYOUT.categories()) {
            String path = "settings-categories."
                    + category.name()
                    + ".settings";
            if (!current.contains(path.substring(
                    0,
                    path.length() - ".settings".length()))) {
                throw new IOException(
                        "Reviewed Settings category unexpectedly disappeared.");
            }
            current.set(path, defaults.getStringList(path));
        }
    }

    private static int migrationVersion(YamlConfiguration current)
            throws IOException {
        Object raw = current.get(CATEGORY_MIGRATION_MARKER);
        if (raw == null) {
            return 0;
        }
        if (raw instanceof Integer value && value >= 0) {
            return value;
        }
        if (raw instanceof Long value
                && value >= 0L
                && value <= Integer.MAX_VALUE) {
            return value.intValue();
        }
        throw new IOException(
                "Settings category migration marker must be a non-negative integer.");
    }

    private static CategoryLayout categoryLayout(YamlConfiguration yaml) {
        ConfigurationSection categories =
                yaml.getConfigurationSection("settings-categories");
        if (categories == null) {
            return null;
        }
        List<Category> layout = new ArrayList<>();
        for (String category : categories.getKeys(false)) {
            String path = "settings-categories." + category + ".settings";
            Object raw = yaml.get(path);
            if (raw != null && !(raw instanceof List<?>)) {
                return new CategoryLayout(List.of(
                        new Category("<invalid>", List.of())));
            }
            if (raw instanceof List<?> values
                    && values.stream().anyMatch(value -> !(value instanceof String))) {
                return new CategoryLayout(List.of(
                        new Category("<invalid>", List.of())));
            }
            layout.add(new Category(
                    category,
                    List.copyOf(yaml.getStringList(path))));
        }
        return new CategoryLayout(List.copyOf(layout));
    }

    private static Map<CategoryLayout, String> historicalLayouts() {
        Map<CategoryLayout, String> layouts = new LinkedHashMap<>();
        layouts.put(
                PRE_JOIN_LEAVE_RETIREMENT_LAYOUT,
                "join-leave-retirement");
        layouts.put(
                new CategoryLayout(List.of(
                        new Category("economy", List.of(
                                "receive-payments",
                                "auction-purchase-confirmation",
                                "auction-sounds",
                                "auction-sold-notifications")),
                        new Category("scoreboard", List.of(
                                "scoreboard", "scoreboard-money", "scoreboard-keys",
                                "scoreboard-kills", "scoreboard-deaths",
                                "scoreboard-playtime", "scoreboard-ping")),
                        new Category("chat", List.of(
                                "public-chat", "private-messages",
                                "advancement-messages", "death-messages")),
                        new Category("notifications", List.of(
                                "advancementxp-feedback",
                                "passive-key-notifications")),
                        new Category("visuals", List.of("night-vision")),
                        new Category("general", List.of(
                                "mob-spawning", "mob-targeting",
                                "phantom-targeting", "challenge-auto-claim")),
                        new Category("tpa", List.of(
                                "tpa-auto-accept", "tpa-chat-messages",
                                "outgoing-tpa-confirmation",
                                "incoming-tpa-confirmation",
                                "receive-tpa-requests",
                                "receive-tpahere-requests")))),
                "pre-payment-chat-messages");
        layouts.put(
                new CategoryLayout(List.of(
                        new Category("economy", List.of(
                                "receive-payments",
                                "auction-purchase-confirmation",
                                "auction-sounds",
                                "auction-sold-notifications")),
                        new Category("scoreboard", List.of(
                                "scoreboard",
                                "scoreboard-money",
                                "scoreboard-keys",
                                "scoreboard-kills",
                                "scoreboard-deaths",
                                "scoreboard-playtime",
                                "scoreboard-ping")),
                        new Category("chat", List.of("advancement-messages")),
                        new Category("notifications", List.of(
                                "passive-key-notifications")),
                        new Category("visuals", List.of("night-vision")),
                        new Category("general", List.of(
                                "mob-spawning",
                                "challenge-auto-claim")),
                        new Category("tpa", List.of(
                                "tpa-auto-accept",
                                "tpa-chat-messages",
                                "outgoing-tpa-confirmation",
                                "incoming-tpa-confirmation",
                                "receive-tpa-requests",
                                "receive-tpahere-requests")))),
                "economy-overhaul-missing-settings");
        layouts.put(
                new CategoryLayout(List.of(
                        new Category("economy", List.of(
                                "receive-payments",
                                "payment-chat-messages",
                                "auction-purchase-confirmation",
                                "auction-sounds",
                                "auction-sold-notifications")),
                        new Category("scoreboard", List.of(
                                "scoreboard", "scoreboard-money", "scoreboard-keys",
                                "scoreboard-kills", "scoreboard-deaths",
                                "scoreboard-playtime", "scoreboard-ping")),
                        new Category("chat", List.of("advancement-messages")),
                        new Category("notifications", List.of(
                                "passive-key-notifications")),
                        new Category("visuals", List.of("night-vision")),
                        new Category("general", List.of(
                                "mob-spawning", "challenge-auto-claim")),
                        new Category("tpa", List.of(
                                "tpa-auto-accept", "tpa-chat-messages",
                                "outgoing-tpa-confirmation",
                                "incoming-tpa-confirmation",
                                "receive-tpa-requests",
                                "receive-tpahere-requests")))),
                "economy-overhaul-missing-settings");
        layouts.put(
                layout(
                        List.of(
                                "scoreboard",
                                "scoreboard-money",
                                "scoreboard-keys",
                                "scoreboard-rebirth",
                                "scoreboard-level",
                                "scoreboard-playtime",
                                "scoreboard-ping"),
                        List.of("receive-payments")),
                "phase8-generated");
        layouts.put(
                layout(
                        List.of(
                                "scoreboard",
                                "scoreboard-keys",
                                "scoreboard-money",
                                "scoreboard-rebirth",
                                "scoreboard-level",
                                "scoreboard-playtime",
                                "scoreboard-ping"),
                        List.of("receive-payments")),
                "economy-ui-generated");
        layouts.put(
                layout(
                        List.of(
                                "scoreboard",
                                "scoreboard-keys",
                                "scoreboard-money",
                                "scoreboard-rebirth",
                                "scoreboard-level",
                                "scoreboard-playtime",
                                "scoreboard-ping"),
                        List.of(
                                "receive-payments",
                                "auction-purchase-confirmation",
                                "auction-sounds",
                                "auction-sold-notifications")),
                "pre-progression-retirement");
        return Map.copyOf(layouts);
    }

    private static void removeRetiredJoinLeaveConfig(
            YamlConfiguration current
    ) {
        current.set("defaults.join-leave-messages", null);
        current.set("settings.join-leave-messages", null);
    }

    private static CategoryLayout layout(
            List<String> scoreboard,
            List<String> economy
    ) {
        return new CategoryLayout(List.of(
                new Category("chat", List.of(
                        "public-chat",
                        "private-messages",
                        "advancement-messages",
                        "join-leave-messages",
                        "death-messages")),
                new Category("notifications", List.of(
                        "advancementxp-feedback",
                        "passive-key-notifications")),
                new Category("visuals", List.of("night-vision")),
                new Category("scoreboard", List.copyOf(scoreboard)),
                new Category("general", List.of(
                        "mob-spawning",
                        "mob-targeting",
                        "phantom-targeting",
                        "challenge-auto-claim")),
                new Category("tpa", List.of(
                        "tpa-auto-accept",
                        "tpa-chat-messages",
                        "outgoing-tpa-confirmation",
                        "incoming-tpa-confirmation",
                        "receive-tpa-requests",
                        "receive-tpahere-requests")),
                new Category("economy", List.copyOf(economy))));
    }

    private static String decodeUtf8(byte[] bytes, String source)
            throws IOException {
        Objects.requireNonNull(bytes, "bytes");
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException exception) {
            throw new IOException(source + " is not valid UTF-8.", exception);
        }
    }

    private static String boundedReason(IOException exception) {
        String message = exception.getMessage();
        if (message == null || message.isBlank()) {
            return exception.getClass().getSimpleName();
        }
        String singleLine = message.replace('\r', ' ').replace('\n', ' ').trim();
        return singleLine.length() <= 240
                ? singleLine
                : singleLine.substring(0, 237) + "...";
    }

    private void retainOriginalBytes(String original, IOException failure) {
        try {
            StrictYamlConfigLoader.LoadedYaml current =
                    StrictYamlConfigLoader.load(configFile);
            if (current.raw().equals(original)) {
                return;
            }
        } catch (IOException ignored) {
            // The target changed or became invalid; attempt verified rollback.
        }
        try {
            AtomicConfigWriter.write(
                    configFile,
                    original.getBytes(StandardCharsets.UTF_8));
            if (!StrictYamlConfigLoader.load(configFile).raw().equals(original)) {
                throw new IOException("settings.yml rollback did not verify.");
            }
        } catch (IOException rollbackFailure) {
            failure.addSuppressed(rollbackFailure);
        }
    }

    @FunctionalInterface
    interface ResourceSource {
        byte[] read() throws IOException;
    }

    @FunctionalInterface
    interface BackupOperation {
        Path backup(Path source, Path directory) throws IOException;
    }

    @FunctionalInterface
    interface WriteOperation {
        void write(Path target, byte[] contents) throws IOException;
    }

    private record Category(String name, List<String> settings) {
    }

    private record CategoryLayout(List<Category> categories) {
    }
}
