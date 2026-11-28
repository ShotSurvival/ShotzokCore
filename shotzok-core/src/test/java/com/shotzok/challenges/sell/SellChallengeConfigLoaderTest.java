package com.shotzok.challenges.sell;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.shotzok.challenges.ChallengeCategory;
import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.logging.Logger;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SellChallengeConfigLoaderTest {
    @TempDir
    Path temporaryDirectory;

    @BeforeAll
    static void installPaperRegistry() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void packagedPhaseThreeDefinitionsLoadStrictly() throws Exception {
        SellChallengeConfig config = loader().load();

        assertEquals(19, config.definitions().size());
        assertEquals(3, config.selectionCounts().get(ChallengeCategory.FARMING));
        assertEquals(1, config.selectionCounts().get(ChallengeCategory.MOB));
        assertEquals(1, config.selectionCounts().get(ChallengeCategory.MINING));
        assertEquals(
                10_000_000L,
                config.definition("farming_sea-pickles").target().cents());
        assertEquals(
                java.util.Set.of(Material.BONE, Material.ARROW),
                config.definition("mob_skeletons").sellMaterials());
        assertTrue(config.fingerprint().matches("[0-9a-f]{64}"));
    }

    @Test
    void ownerRemovedDefinitionIsNotRestoredForLfAndCrlf() throws Exception {
        SellChallengeConfigLoader loader = loader();
        String canonical = normalizeLineEndings(Files.readString(
                loader.file().toPath(),
                StandardCharsets.UTF_8));

        for (String lineEnding : java.util.List.of("\n", "\r\n")) {
            int start = canonical.indexOf("    wheat:\n");
            int end = canonical.indexOf("    sugar-cane:\n");
            assertTrue(start > 0 && end > start);
            String ownerEdited = canonical.substring(0, start)
                    + canonical.substring(end);
            Files.writeString(
                    loader.file().toPath(),
                    withLineEnding(ownerEdited, lineEnding),
                    StandardCharsets.UTF_8);

            SellChallengeConfig config = loader.load();

            assertEquals(18, config.definitions().size());
            assertFalse(config.definitions().stream()
                    .anyMatch(definition ->
                            definition.id().equals("farming_wheat")));
        }
    }

    @Test
    void malformedUnknownDuplicateAndZeroTargetsFailClosed() throws Exception {
        SellChallengeConfigLoader loader = loader();
        String valid = Files.readString(loader.file().toPath());

        Files.writeString(
                loader.file().toPath(),
                valid.replaceFirst("      target-money: \"100000\\.00\"",
                        "      target-money: \"10.001\""));
        assertTrue(assertThrows(IOException.class, loader::load)
                .getMessage().contains("Invalid exact Money target"));

        Files.writeString(
                loader.file().toPath(),
                valid.replaceFirst(
                        "      sell-materials: \\[CARROT\\]",
                        "      sell-materials: [CARROT, CARROT]"));
        assertTrue(assertThrows(IOException.class, loader::load)
                .getMessage().contains("Duplicate Challenge sell material"));

        Files.writeString(
                loader.file().toPath(),
                valid.replaceFirst("icon: CARROT", "icon: NOT_A_REAL_ITEM"));
        assertTrue(assertThrows(IOException.class, loader::load)
                .getMessage().contains("Unknown or non-item Material"));

        Files.writeString(
                loader.file().toPath(),
                valid.replaceFirst("      target-money: \"100000\\.00\"",
                        "      target-money: \"0.00\""));
        assertTrue(assertThrows(IOException.class, loader::load)
                .getMessage().contains("target must be positive"));
    }

    @Test
    void duplicateDefinitionKeyFailsBeforeAnyMigrationRewriteForLfAndCrlf()
            throws Exception {
        SellChallengeConfigLoader loader = loader();
        String canonical = normalizeLineEndings(Files.readString(
                loader.file().toPath(),
                StandardCharsets.UTF_8));

        for (String lineEnding : java.util.List.of("\n", "\r\n")) {
            String valid = withLineEnding(canonical, lineEnding);
            String duplicate = replaceBlockIgnoringLineEndings(
                    valid,
                    "    wheat:\n",
                    "    carrots:\n"
                            + "      enabled: true\n"
                            + "      name: \"duplicate\"\n"
                            + "      objective: \"duplicate\"\n"
                            + "      icon: \"CARROT\"\n"
                            + "      sell-materials: [\"CARROT\"]\n"
                            + "      target-money: \"1.00\"\n"
                            + "      keys: 1\n"
                            + "    wheat:\n");
            Files.writeString(
                    loader.file().toPath(),
                    duplicate,
                    StandardCharsets.UTF_8);
            byte[] before = Files.readAllBytes(loader.file().toPath());

            IOException failure = assertThrows(IOException.class, loader::load);

            assertTrue(failure.getMessage().toLowerCase(java.util.Locale.ROOT)
                    .contains("duplicate"));
            assertArrayEquals(
                    before,
                    Files.readAllBytes(loader.file().toPath()));
        }
    }

    @Test
    void quotedAndInfrastructureDuplicateKeysAlsoFailClosed() throws Exception {
        SellChallengeConfigLoader loader = loader();
        String valid = Files.readString(loader.file().toPath());
        Files.writeString(
                loader.file().toPath(),
                replaceBlockIgnoringLineEndings(
                        valid,
                        "  farming-count: 3\n",
                        "  farming-count: 3\n"
                                + "  \"farming-count\": 2\n"));

        IOException failure = assertThrows(IOException.class, loader::load);

        assertTrue(failure.getMessage().toLowerCase(java.util.Locale.ROOT)
                .contains("duplicate"));
    }

    @Test
    void legacyCountsMigrateToCentsWithoutRestoringMissingDefinitions()
            throws Exception {
        SellChallengeConfigLoader loader = loader();
        Files.writeString(loader.file().toPath(), """
                enabled: true
                schedule:
                  timezone: "Europe/Brussels"
                  reset-time: "00:00"
                selection:
                  farming-count: 1
                  mob-count: 0
                  mining-count: 0
                automatic-farms:
                  enabled: true
                definitions:
                  farming:
                    carrots:
                      enabled: true
                      name: "&6Carrot Collector"
                      objective: "Collect %target% carrots"
                      icon: "CARROT"
                      item-material: "CARROT"
                      block-materials: ["CARROTS"]
                      target: 1000
                      xp: 50
                gui:
                  quests-slot: 21
                  collector-slot: 22
                """);

        SellChallengeConfig config = loader.load();
        String migrated = Files.readString(loader.file().toPath());

        assertEquals(1, config.definitions().size());
        assertEquals(1000L, config.definitions().getFirst().target().cents());
        assertEquals(5L, config.definitions().getFirst().baseXp());
        assertEquals(
                java.util.Set.of(Material.CARROT),
                config.definitions().getFirst().sellMaterials());
        assertEquals(
                "Collect %target% carrots",
                config.definitions().getFirst().objective());
        assertFalse(migrated.contains("automatic-farms:"));
        assertFalse(migrated.contains("quests-slot:"));
        assertFalse(migrated.contains("collector-slot:"));
        assertFalse(migrated.contains("item-material:"));
        assertTrue(migrated.contains("schema-version: 4"));
        assertTrue(migrated.contains("keys: 5"));
        assertFalse(migrated.contains("xp: 50"));
    }

    @Test
    void mandatoryIntegrityCheckingCannotBeDisabled() throws Exception {
        SellChallengeConfigLoader loader = loader();
        String valid = Files.readString(loader.file().toPath(), StandardCharsets.UTF_8);
        Files.writeString(
                loader.file().toPath(),
                valid.replace(
                        "integrity-check-on-startup: true",
                        "integrity-check-on-startup: false"),
                StandardCharsets.UTF_8);

        IOException failure = assertThrows(IOException.class, loader::load);

        assertTrue(failure.getMessage().contains(
                "Challenge startup integrity checking is mandatory"));
    }

    @Test
    void malformedAndFutureSchemaVersionsAreRejectedWithoutRewriting()
            throws Exception {
        SellChallengeConfigLoader loader = loader();
        String valid = Files.readString(
                loader.file().toPath(),
                StandardCharsets.UTF_8);
        for (String configured : java.util.List.of("5", "999", "\"oops\"")) {
            String unsafe = valid.replace(
                    "schema-version: 4",
                    "schema-version: " + configured);
            Files.writeString(
                    loader.file().toPath(),
                    unsafe,
                    StandardCharsets.UTF_8);
            byte[] before = Files.readAllBytes(loader.file().toPath());

            IOException failure =
                    assertThrows(IOException.class, loader::load);

            assertTrue(failure.getMessage().contains("schema-version"));
            assertArrayEquals(
                    before,
                    Files.readAllBytes(loader.file().toPath()));
        }
    }

    @Test
    void safeMigrationAddsInfrastructureButPreservesRemovedOwnerCopy()
            throws Exception {
        SellChallengeConfigLoader loader = loader();
        String valid = Files.readString(
                loader.file().toPath(),
                StandardCharsets.UTF_8);
        String ownerEdited = replaceBlockIgnoringLineEndings(
                valid,
                "  queue-capacity: 256\n",
                "");
        ownerEdited = replaceBlockIgnoringLineEndings(
                ownerEdited,
                "  ready:\n"
                        + "    enabled: true\n"
                        + "    sound: ENTITY_VILLAGER_NO\n"
                        + "    volume: 0.8\n"
                        + "    pitch: 1.1\n",
                "");
        ownerEdited = replaceBlockIgnoringLineEndings(
                ownerEdited,
                "  ready-to-claim:\n"
                        + "    text: \"&a%challenge% is complete! "
                        + "&eClaim %keys% Keys in /challenges.\"\n"
                        + "    delivery: CHAT\n",
                "");
        Files.writeString(
                loader.file().toPath(),
                ownerEdited,
                StandardCharsets.UTF_8);

        SellChallengeConfig config = loader.load();
        String after = Files.readString(
                loader.file().toPath(),
                StandardCharsets.UTF_8);

        assertEquals(256, config.queueCapacity());
        assertTrue(after.contains("queue-capacity: 256"));
        assertFalse(after.contains("ready-to-claim:"));
        assertFalse(after.contains("sounds:\n  ready:"));
    }

    @Test
    void xpMigrationChangesOnlyExactShippedCopyAndPreservesCustomObjective()
            throws Exception {
        SellChallengeConfigLoader loader = loader();
        YamlConfiguration legacy = YamlConfiguration.loadConfiguration(
                loader.file());
        legacy.set("schema-version", 3);
        String definition = "definitions.farming.wheat";
        legacy.set(definition + ".keys", null);
        legacy.set(definition + ".xp", 50);
        legacy.set(definition + ".objective", "Owner XP wording stays exactly");
        legacy.set("gui.pending-status", "&dOwner XP status");
        legacy.set("messages.ready-to-claim", "&bOwner %xp% XP copy");
        legacy.set("gui.challenge-lore", java.util.List.of(
                "&fOwner XP lore", "&7%xp% remains owner text"));
        legacy.save(loader.file());

        SellChallengeConfig migrated = loader.load();

        assertEquals(5L, migrated.definition("farming_wheat").baseXp());
        assertEquals(
                "Owner XP wording stays exactly",
                migrated.definition("farming_wheat").objective());
        YamlConfiguration after = YamlConfiguration.loadConfiguration(
                loader.file());
        assertEquals("&dOwner XP status", after.getString("gui.pending-status"));
        assertEquals(
                "&bOwner %xp% XP copy",
                after.getString("messages.ready-to-claim"));
        assertEquals(
                java.util.List.of(
                        "&fOwner XP lore", "&7%xp% remains owner text"),
                after.getStringList("gui.challenge-lore"));
    }

    @Test
    void exactLegacyXpDefaultsMoveToCurrentKeyCopyOnce() throws Exception {
        SellChallengeConfigLoader loader = loader();
        YamlConfiguration legacy = YamlConfiguration.loadConfiguration(
                loader.file());
        legacy.set("schema-version", 3);
        legacy.set("gui.pending-status", "&eXP award pending");
        legacy.set("gui.challenge-lore", java.util.List.of(
                "&f%objective%",
                "&6+%xp% XP",
                "&f%progress%&7/%target% &8(%percent%%)",
                "&7Remaining: &f%remaining%",
                "%status%"));
        legacy.set(
                "messages.ready-to-claim",
                "&a%challenge% is complete! &eClaim %xp% XP in /challenges.");
        legacy.save(loader.file());

        loader.load();
        byte[] once = Files.readAllBytes(loader.file().toPath());
        loader.load();

        YamlConfiguration after = YamlConfiguration.loadConfiguration(
                loader.file());
        assertEquals("", after.getString("gui.pending-status"));
        assertTrue(after.getString(
                "messages.ready-to-claim.text").contains("%keys%"));
        assertTrue(after.getStringList("gui.challenge-lore").contains("&6+%keys% Keys"));
        assertArrayEquals(once, Files.readAllBytes(loader.file().toPath()));
    }

    @Test
    void isolatedRuntimeFixtureLoadsTypedAndRemainsByteStable()
            throws Exception {
        String fixtureRoot = System.getenv("SHOTZOK_A4_RUNTIME_FIXTURES");
        Assumptions.assumeTrue(fixtureRoot != null && !fixtureRoot.isBlank());
        Path fixture = Path.of(fixtureRoot).resolve(
                SellChallengeConfigLoader.RESOURCE_NAME);
        Assumptions.assumeTrue(Files.isRegularFile(fixture));
        Path target = temporaryDirectory.resolve(
                SellChallengeConfigLoader.RESOURCE_NAME);
        Files.copy(fixture, target);
        SellChallengeConfigLoader loader = loader();

        SellChallengeConfig loaded = loader.load();
        byte[] stable = Files.readAllBytes(target);
        loader.load();

        assertFalse(loaded.definitions().isEmpty());
        assertArrayEquals(stable, Files.readAllBytes(target));
    }

    private SellChallengeConfigLoader loader() throws Exception {
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        when(plugin.getDataFolder()).thenReturn(temporaryDirectory.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(plugin.getResource(SellChallengeConfigLoader.RESOURCE_NAME))
                .thenAnswer(ignored -> resource());
        doAnswer(invocation -> {
            try (InputStream input = resource()) {
                Files.write(
                        temporaryDirectory.resolve(
                                SellChallengeConfigLoader.RESOURCE_NAME),
                        input.readAllBytes());
            }
            return null;
        }).when(plugin).saveResource(
                eq(SellChallengeConfigLoader.RESOURCE_NAME),
                anyBoolean());
        SellChallengeConfigLoader loader = new SellChallengeConfigLoader(plugin);
        if (!loader.file().isFile()) {
            plugin.saveResource(SellChallengeConfigLoader.RESOURCE_NAME, false);
        }
        return loader;
    }

    private InputStream resource() throws IOException {
        InputStream input = getClass().getClassLoader().getResourceAsStream(
                SellChallengeConfigLoader.RESOURCE_NAME);
        if (input == null) {
            throw new IOException("Packaged challenges.yml is missing.");
        }
        return input;
    }

    private static String replaceBlockIgnoringLineEndings(
            String source,
            String target,
            String replacement) {
        String lineEnding = source.contains("\r\n") ? "\r\n" : "\n";
        String normalizedSource = normalizeLineEndings(source);
        String normalizedTarget = normalizeLineEndings(target);
        assertTrue(normalizedSource.contains(normalizedTarget));
        return withLineEnding(
                normalizedSource.replace(
                        normalizedTarget,
                        normalizeLineEndings(replacement)),
                lineEnding);
    }

    private static String normalizeLineEndings(String text) {
        return text.replace("\r\n", "\n").replace('\r', '\n');
    }

    private static String withLineEnding(String text, String lineEnding) {
        return normalizeLineEndings(text).replace("\n", lineEnding);
    }
}
