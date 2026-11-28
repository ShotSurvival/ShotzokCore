package com.shotzok.settings;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.core.AtomicConfigWriter;
import com.shotzok.core.ConfigBackups;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;

class SettingsConfigLoaderTest {
    @TempDir
    Path temporaryDirectory;

    @BeforeAll
    static void bootstrap() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void bundledDefaultIsCreatedAtomicallyWithoutBackupOrSecondWrite()
            throws Exception {
        Path file = configFile();
        SettingsConfigLoader loader = loader(file, new ArrayList<>());

        YamlConfiguration loaded = loader.loadInitial(null);
        byte[] first = Files.readAllBytes(file);

        assertArrayEquals(bundled(), first);
        assertEquals("Chat", loaded.getString("settings-categories.chat.label"));
        assertFalse(Files.exists(backupDirectory()));
        assertTrue(loader.reload());
        assertArrayEquals(first, Files.readAllBytes(file));
        assertFalse(Files.exists(backupDirectory()));
    }

    @Test
    void noOpLoadsPreserveBothLfAndCrlfBytes() throws Exception {
        String canonical = normalizeLineEndings(
                new String(bundled(), StandardCharsets.UTF_8));
        for (String lineEnding : List.of("\n", "\r\n")) {
            Path file = temporaryDirectory.resolve(
                    lineEnding.length() == 1 ? "lf.yml" : "crlf.yml");
            byte[] expected = canonical.replace("\n", lineEnding)
                    .getBytes(StandardCharsets.UTF_8);
            Files.write(file, expected);

            loader(file, new ArrayList<>()).loadInitial(null);

            assertArrayEquals(expected, Files.readAllBytes(file));
        }
    }

    @Test
    void productionOwnerCategoriesRemainByteIdentical() throws Exception {
        assertExternalFixturePreserved("production-configs/settings.yml");
    }

    @Test
    void copiedRuntimeOwnerCategoriesRemainByteIdentical() throws Exception {
        byte[] fixture = resource("fixtures/settings/runtime-settings.yml");
        Path file = configFile();
        Files.write(file, fixture);

        loader(file, new ArrayList<>()).loadInitial(null);

        assertArrayEquals(fixture, Files.readAllBytes(file));
        assertFalse(Files.exists(backupDirectory()));
    }

    @Test
    void exactHistoricalLayoutMigratesOnceWithBackupAndMarker()
            throws Exception {
        Path file = configFile();
        YamlConfiguration historical = historicalConfig(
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
                        "auction-sold-notifications"));
        historical.set("owner.keep-this", "unchanged");
        byte[] before = historical.saveToString()
                .getBytes(StandardCharsets.UTF_8);
        Files.write(file, before);
        SettingsConfigLoader loader = loader(file, new ArrayList<>());

        YamlConfiguration migrated = loader.loadInitial(null);

        assertEquals(
                "pre-progression-retirement",
                loader.lastMigration().orElseThrow());
        assertEquals(
                SettingsConfigLoader.CATEGORY_MIGRATION_VERSION,
                migrated.getInt(SettingsConfigLoader.CATEGORY_MIGRATION_MARKER));
        assertEquals("unchanged", migrated.getString("owner.keep-this"));
        assertEquals(
                List.of(
                        "scoreboard",
                        "scoreboard-money",
                        "scoreboard-keys",
                        "scoreboard-kills",
                        "scoreboard-deaths",
                        "scoreboard-playtime",
                        "scoreboard-ping"),
                migrated.getStringList(
                        "settings-categories.scoreboard.settings"));
        assertEquals(
                List.of(
                        "public-chat", "private-messages", "advancement-messages",
                        "death-messages"),
                migrated.getStringList("settings-categories.chat.settings"));
        assertEquals(
                List.of(
                        "mob-spawning", "mob-targeting", "phantom-targeting",
                        "challenge-auto-claim"),
                migrated.getStringList("settings-categories.general.settings"));
        assertTrue(migrated.getBoolean("defaults.payment-chat-messages"));
        assertEquals("Payment Chat Messages", migrated.getString(
                "settings.payment-chat-messages.label"));
        assertEquals(List.of(
                        "receive-payments", "payment-chat-messages", "sell-cash-payout",
                        "auction-purchase-confirmation", "auction-sounds",
                        "auction-sold-notifications", "shop-funding", "auction-funding"),
                migrated.getStringList("settings-categories.economy.settings"));
        List<Path> backups = backupFiles();
        assertEquals(1, backups.size());
        assertArrayEquals(before, Files.readAllBytes(backups.getFirst()));

        byte[] afterFirstLoad = Files.readAllBytes(file);
        assertTrue(loader.reload());
        assertArrayEquals(afterFirstLoad, Files.readAllBytes(file));
        assertEquals(1, backupFiles().size());
    }

    @Test
    void economyOverhaulLayoutRestoresOnlyItsKnownMissingMemberships()
            throws Exception {
        YamlConfiguration broken = bundledYaml();
        broken.set("settings-categories.economy.settings", List.of("receive-payments", "payment-chat-messages",
                "auction-purchase-confirmation", "auction-sounds", "auction-sold-notifications"));
        broken.set("settings-categories.chat.settings",
                List.of("advancement-messages"));
        broken.set("settings-categories.notifications.settings",
                List.of("passive-key-notifications"));
        broken.set("settings-categories.general.settings",
                List.of("mob-spawning", "challenge-auto-claim"));
        broken.set(SettingsConfigLoader.CATEGORY_MIGRATION_MARKER, 1);
        broken.set("main-menu.buttons.auction", null);
        broken.set("main-menu.buttons.sell", null);
        broken.set("main-menu.buttons.rtp", null);
        Path file = configFile();
        Files.writeString(file, broken.saveToString());
        SettingsConfigLoader loader = loader(file, new ArrayList<>());

        YamlConfiguration migrated = loader.loadInitial(null);

        assertEquals("economy-overhaul-missing-settings",
                loader.lastMigration().orElseThrow());
        assertEquals(List.of(
                        "public-chat", "private-messages", "advancement-messages",
                        "death-messages"),
                migrated.getStringList("settings-categories.chat.settings"));
        assertEquals(List.of(
                        "advancementxp-feedback", "passive-key-notifications"),
                migrated.getStringList("settings-categories.notifications.settings"));
        assertEquals(List.of(
                        "mob-spawning", "mob-targeting", "phantom-targeting",
                        "challenge-auto-claim"),
                migrated.getStringList("settings-categories.general.settings"));
        assertTrue(migrated.contains("main-menu.buttons.auction"));
        assertTrue(migrated.contains("main-menu.buttons.sell"));
        assertTrue(migrated.contains("main-menu.buttons.rtp"));
    }

    @Test
    void everyReviewedHistoricalLayoutIsRecognizedExactly()
            throws Exception {
        List<List<String>> scoreboards = List.of(
                List.of(
                        "scoreboard",
                        "scoreboard-money",
                        "scoreboard-keys",
                        "scoreboard-rebirth",
                        "scoreboard-level",
                        "scoreboard-playtime",
                        "scoreboard-ping"),
                List.of(
                        "scoreboard",
                        "scoreboard-keys",
                        "scoreboard-money",
                        "scoreboard-rebirth",
                        "scoreboard-level",
                        "scoreboard-playtime",
                        "scoreboard-ping"));
        List<String> labels = List.of(
                "phase8-generated",
                "economy-ui-generated");
        for (int index = 0; index < labels.size(); index++) {
            YamlConfiguration historical = historicalConfig(
                    scoreboards.get(index),
                    List.of("receive-payments"));
            Path file = temporaryDirectory.resolve(labels.get(index) + ".yml");
            Files.writeString(file, historical.saveToString());
            SettingsConfigLoader loader = loader(file, new ArrayList<>());

            YamlConfiguration migrated = loader.loadInitial(null);

            assertEquals(labels.get(index), loader.lastMigration().orElseThrow());
            assertEquals(
                    SettingsConfigLoader.CATEGORY_MIGRATION_VERSION,
                    migrated.getInt(
                            SettingsConfigLoader.CATEGORY_MIGRATION_MARKER));
        }
    }

    @Test
    void shippedJoinLeaveLayoutIsRetiredWithoutTouchingOtherSettings()
            throws Exception {
        YamlConfiguration previous = bundledYaml();
        previous.set("settings-categories.economy.settings", List.of("receive-payments", "payment-chat-messages",
                "auction-purchase-confirmation", "auction-sounds", "auction-sold-notifications"));
        previous.set("defaults.join-leave-messages", false);
        previous.set("settings.join-leave-messages.label", "Join/Leave Messages");
        previous.set("settings-categories.chat.settings", List.of(
                "public-chat", "private-messages", "advancement-messages",
                "join-leave-messages", "death-messages"));
        previous.set(SettingsConfigLoader.CATEGORY_MIGRATION_MARKER, 2);
        previous.set("owner.keep-this", "unchanged");
        Path file = configFile();
        byte[] before = previous.saveToString().getBytes(StandardCharsets.UTF_8);
        Files.write(file, before);
        SettingsConfigLoader loader = loader(file, new ArrayList<>());

        YamlConfiguration migrated = loader.loadInitial(null);

        assertEquals("join-leave-retirement",
                loader.lastMigration().orElseThrow());
        assertEquals(SettingsConfigLoader.CATEGORY_MIGRATION_VERSION,
                migrated.getInt(SettingsConfigLoader.CATEGORY_MIGRATION_MARKER));
        assertFalse(migrated.contains("defaults.join-leave-messages"));
        assertFalse(migrated.contains("settings.join-leave-messages"));
        assertEquals(List.of(
                        "public-chat", "private-messages",
                        "advancement-messages", "death-messages"),
                migrated.getStringList("settings-categories.chat.settings"));
        assertEquals("unchanged", migrated.getString("owner.keep-this"));
        List<Path> backups = backupFiles();
        assertEquals(1, backups.size());
        assertArrayEquals(before, Files.readAllBytes(backups.getFirst()));
    }

    @Test
    void shortenedOwnerListIsNeverExpanded() throws Exception {
        YamlConfiguration custom = bundledYaml();
        custom.set(
                "settings-categories.chat.settings",
                List.of());
        assertCustomLayoutPreserved(custom);
    }

    @Test
    void reorderedOwnerListIsNeverNormalized() throws Exception {
        YamlConfiguration custom = bundledYaml();
        custom.set(
                "settings-categories.general.settings",
                List.of(
                        "challenge-auto-claim",
                        "mob-spawning",
                        "phantom-targeting",
                        "mob-targeting"));
        assertCustomLayoutPreserved(custom);
    }

    @Test
    void unknownOwnerCategoryIsNeverRemoved() throws Exception {
        YamlConfiguration custom = bundledYaml();
        custom.set("settings-categories.owner-custom.label", "Owner");
        custom.set(
                "settings-categories.owner-custom.settings",
                List.of("owner-setting"));
        assertCustomLayoutPreserved(custom);
    }

    @Test
    void missingProtectedCategorySectionIsNeverRestored() throws Exception {
        YamlConfiguration custom = bundledYaml();
        custom.set("settings-categories", null);
        assertCustomLayoutPreserved(custom);
    }

    @Test
    void missingAncestorOfProtectedSlotsIsNeverRestored() throws Exception {
        YamlConfiguration custom = bundledYaml();
        custom.set("fallback-gui", null);
        assertCustomLayoutPreserved(custom);
    }

    @Test
    void oneTimeMarkerPreventsARecognizedLayoutFromBeingReapplied()
            throws Exception {
        YamlConfiguration owner = bundledYaml();
        owner.set(
                "settings-categories.scoreboard.settings",
                List.of(
                        "scoreboard",
                        "scoreboard-keys",
                        "scoreboard-money",
                        "scoreboard-rebirth",
                        "scoreboard-level",
                        "scoreboard-playtime",
                        "scoreboard-ping"));
        owner.set(
                SettingsConfigLoader.CATEGORY_MIGRATION_MARKER,
                SettingsConfigLoader.CATEGORY_MIGRATION_VERSION);
        assertCustomLayoutPreserved(owner);
    }

    @Test
    void malformedAndDuplicateYamlAreNeverRewritten() throws Exception {
        for (String invalid : List.of(
                "settings-categories:\n  chat:\n    settings: [one\n",
                "settings-categories:\n  chat:\n    settings:\n"
                        + "      - one\n     - two\n",
                "settings-categories:\n  chat: one\n  chat: two\n")) {
            Path file = configFile();
            byte[] before = invalid.getBytes(StandardCharsets.UTF_8);
            Files.write(file, before);
            SettingsConfigLoader loader = loader(file, new ArrayList<>());

            assertThrows(IOException.class, () -> loader.loadInitial(null));

            assertArrayEquals(before, Files.readAllBytes(file));
            assertFalse(Files.exists(backupDirectory()));
        }
    }

    @Test
    void invalidMaterialCandidateFailsClosedWithoutRewriteOrBackup()
            throws Exception {
        Path file = configFile();
        YamlConfiguration invalid = bundledYaml();
        invalid.set("main-menu.buttons.profile.material", "NOT_A_MATERIAL");
        byte[] before = invalid.saveToString().getBytes(StandardCharsets.UTF_8);
        Files.write(file, before);

        assertThrows(
                IOException.class,
                () -> loader(file, new ArrayList<>()).loadInitial(null));

        assertArrayEquals(before, Files.readAllBytes(file));
        assertFalse(Files.exists(backupDirectory()));
    }

    @Test
    void failedReloadRetainsThePreviouslyValidatedConfiguration()
            throws Exception {
        Path file = configFile();
        Files.write(file, bundled());
        List<String> warnings = new ArrayList<>();
        SettingsConfigLoader loader = loader(file, warnings);
        YamlConfiguration active = loader.loadInitial(null);
        byte[] invalid = "root: one\nroot: two\n"
                .getBytes(StandardCharsets.UTF_8);
        Files.write(file, invalid);

        assertFalse(loader.reload());

        assertSame(active, loader.active());
        assertEquals("Chat", loader.active().getString(
                "settings-categories.chat.label"));
        assertArrayEquals(invalid, Files.readAllBytes(file));
        assertTrue(warnings.stream().anyMatch(
                warning -> warning.contains("previous validated")));
    }

    @Test
    void backupFailurePreventsEveryWriteAndRetainsOriginalBytes()
            throws Exception {
        Path file = configFile();
        byte[] historical = historicalRaw();
        Files.write(file, historical);
        AtomicInteger writes = new AtomicInteger();
        SettingsConfigLoader loader = new SettingsConfigLoader(
                file,
                backupDirectory(),
                this::bundled,
                ignored -> { },
                (source, directory) -> {
                    throw new IOException("forced backup failure");
                },
                (target, contents) -> writes.incrementAndGet());

        assertThrows(IOException.class, () -> loader.loadInitial(null));

        assertEquals(0, writes.get());
        assertArrayEquals(historical, Files.readAllBytes(file));
    }

    @Test
    void atomicReplacementFailureRetainsOriginalBytesAndOldActiveState()
            throws Exception {
        Path file = configFile();
        Files.write(file, bundled());
        SettingsConfigLoader loader = new SettingsConfigLoader(
                file,
                backupDirectory(),
                this::bundled,
                ignored -> { },
                ConfigBackups::backupRequired,
                (target, contents) -> {
                    throw new IOException("forced atomic replacement failure");
                });
        YamlConfiguration active = loader.loadInitial(null);
        byte[] historical = historicalRaw();
        Files.write(file, historical);

        assertFalse(loader.reload());

        assertSame(active, loader.active());
        assertArrayEquals(historical, Files.readAllBytes(file));
        assertEquals(1, backupFiles().size());
    }

    @Test
    void failedReadbackRollsBackOriginalBytesAndOldActiveState()
            throws Exception {
        Path file = configFile();
        Files.write(file, bundled());
        SettingsConfigLoader loader = new SettingsConfigLoader(
                file,
                backupDirectory(),
                this::bundled,
                ignored -> { },
                ConfigBackups::backupRequired,
                (target, contents) -> Files.writeString(
                        target, "corrupt: true\n", StandardCharsets.UTF_8));
        YamlConfiguration active = loader.loadInitial(null);
        byte[] historical = historicalRaw();
        Files.write(file, historical);

        assertFalse(loader.reload());

        assertSame(active, loader.active());
        assertArrayEquals(historical, Files.readAllBytes(file));
        assertEquals(1, backupFiles().size());
    }

    private void assertExternalFixturePreserved(String relative)
            throws Exception {
        Path source = repositoryFile(relative);
        byte[] fixture = Files.readAllBytes(source);
        Path file = configFile();
        Files.write(file, fixture);

        loader(file, new ArrayList<>()).loadInitial(null);

        assertArrayEquals(fixture, Files.readAllBytes(file));
        assertFalse(Files.exists(backupDirectory()));
    }

    private void assertCustomLayoutPreserved(YamlConfiguration custom)
            throws Exception {
        Path file = configFile();
        byte[] before = custom.saveToString()
                .getBytes(StandardCharsets.UTF_8);
        Files.write(file, before);
        List<String> warnings = new ArrayList<>();

        loader(file, warnings).loadInitial(null);

        assertArrayEquals(before, Files.readAllBytes(file));
        assertFalse(Files.exists(backupDirectory()));
        assertFalse(warnings.isEmpty());
    }

    private SettingsConfigLoader loader(Path file, List<String> warnings) {
        return new SettingsConfigLoader(
                file,
                backupDirectory(),
                this::bundled,
                warnings::add);
    }

    private byte[] historicalRaw()
            throws IOException, InvalidConfigurationException {
        YamlConfiguration historical = historicalConfig(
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
                        "auction-sold-notifications"));
        return historical.saveToString().getBytes(StandardCharsets.UTF_8);
    }

    private YamlConfiguration historicalConfig(
            List<String> scoreboard,
            List<String> economy
    ) throws IOException, InvalidConfigurationException {
        YamlConfiguration historical = bundledYaml();
        historical.set("settings-categories", null);
        historical.set("settings-categories.chat.settings", List.of(
                "public-chat", "private-messages", "advancement-messages",
                "join-leave-messages", "death-messages"));
        historical.set("settings-categories.notifications.settings", List.of(
                "advancementxp-feedback", "passive-key-notifications"));
        historical.set("settings-categories.visuals.settings", List.of(
                "night-vision"));
        historical.set("settings-categories.scoreboard.settings", scoreboard);
        historical.set("settings-categories.general.settings", List.of(
                "mob-spawning", "mob-targeting", "phantom-targeting",
                "challenge-auto-claim"));
        historical.set("settings-categories.tpa.settings", List.of(
                "tpa-auto-accept", "tpa-chat-messages",
                "outgoing-tpa-confirmation", "incoming-tpa-confirmation",
                "receive-tpa-requests", "receive-tpahere-requests"));
        historical.set("settings-categories.economy.settings", economy);
        return historical;
    }

    private YamlConfiguration bundledYaml()
            throws IOException, InvalidConfigurationException {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString(new String(bundled(), StandardCharsets.UTF_8));
        return yaml;
    }

    private byte[] bundled() throws IOException {
        return resource("settings.yml");
    }

    private static byte[] resource(String name) throws IOException {
        try (InputStream input = SettingsConfigLoaderTest.class
                .getClassLoader()
                .getResourceAsStream(name)) {
            if (input == null) {
                throw new IOException("Missing test resource " + name);
            }
            return input.readAllBytes();
        }
    }

    private Path configFile() throws IOException {
        Files.createDirectories(temporaryDirectory.resolve("plugin"));
        return temporaryDirectory.resolve("plugin/settings.yml");
    }

    private Path backupDirectory() {
        return temporaryDirectory.resolve("plugin/backups/configs");
    }

    private List<Path> backupFiles() throws IOException {
        if (!Files.isDirectory(backupDirectory())) {
            return List.of();
        }
        try (var files = Files.list(backupDirectory())) {
            return files.sorted().toList();
        }
    }

    private static Path repositoryFile(String relative) throws IOException {
        Path cursor = Path.of("").toAbsolutePath().normalize();
        for (int depth = 0; depth < 4 && cursor != null; depth++) {
            Path candidate = cursor.resolve(relative).normalize();
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
            cursor = cursor.getParent();
        }
        throw new IOException("Repository fixture is unavailable: " + relative);
    }

    private static String normalizeLineEndings(String text) {
        return text.replace("\r\n", "\n").replace('\r', '\n');
    }
}
