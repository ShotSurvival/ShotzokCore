package com.shotzok.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RtpPhase6ConfigTest {
    @Test
    void rankCooldownAppliesToCommandsAndPortalsWithSafeLegacyDefaults() throws Exception {
        RtpLoadedConfig loaded = loaderWithBundledFile().load();
        RtpRankBenefits benefits = loaded.snapshot().rankBenefits();
        assertEquals(60, benefits.resolve(10, false));
        assertEquals(10, benefits.resolve(10, true));
        assertEquals(60, benefits.resolve(120, true)); // A rank never waits longer than non-rank players.
        for (RtpTargetProfile profile : java.util.stream.Stream.concat(
                java.util.stream.Stream.of(loaded.snapshot().command().target()),
                loaded.snapshot().portals().stream().map(RtpPortalDefinition::target)).toList()) {
            RtpTargetProfile ordinary = profile.withCooldownSeconds(benefits.resolve(profile.cooldownSeconds(), false));
            assertEquals(60, ordinary.cooldownSeconds());
            assertEquals(profile, ordinary.withCooldownSeconds(profile.cooldownSeconds()));
        }
        YamlConfiguration legacy = loaded.yaml();
        legacy.set("rank-benefits", null);
        Files.writeString(temporaryDirectory.resolve(RtpConfigLoader.RESOURCE_NAME), legacy.saveToString());
        assertEquals(RtpRankBenefits.DEFAULTS, loader(bundled()).load().snapshot().rankBenefits());
    }

    @TempDir
    Path temporaryDirectory;

    @BeforeAll
    static void bootstrap() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void shippedCommandMatchesPortalDefaultsAndIsSecureByDefault() throws Exception {
        RtpLoadedConfig loaded = loaderWithBundledFile().load();
        RtpConfigurationSnapshot snapshot = loaded.snapshot();
        RtpCommandSnapshot command = snapshot.command();
        YamlConfiguration yaml = loaded.yaml();

        assertTrue(snapshot.enabled());
        assertTrue(command.enabled());
        assertEquals("shotzokcore.rtp.use", command.permission());
        assertEquals(yaml.getInt("defaults.target-center-x"), command.target().centerX());
        assertEquals(yaml.getInt("defaults.target-center-z"), command.target().centerZ());
        assertEquals(yaml.getInt("defaults.target-size"), command.target().targetSize());
        assertEquals(0, command.target().minimumDistanceFromCenter());
        assertEquals(0, yaml.getInt("defaults.minimum-distance-from-center"));
        assertEquals(yaml.getInt("defaults.min-y"), command.target().minimumY());
        assertEquals(yaml.getInt("defaults.max-y"), command.target().maximumY());
        assertEquals(0, yaml.getInt("defaults.warmup-seconds"));
        assertEquals(5, command.target().warmupSeconds(),
                "/rtp keeps its production warmup independent from portal defaults");
        assertEquals(yaml.getInt("defaults.cooldown-seconds"), command.target().cooldownSeconds());
        assertTrue(command.target().cancelOnDamage());
        assertFalse(yaml.getBoolean("defaults.cancel-on-damage"));
        assertEquals(RtpMessageDelivery.DISABLED, command.delivery().get("success"));
        assertEquals(3, yaml.getInt("config-version"));
    }

    @Test
    void versionOneMigrationInheritsOwnerDefaultsAndPreservesPortals() throws Exception {
        String bundled = bundled();
        YamlConfiguration legacy = new YamlConfiguration();
        legacy.loadFromString(bundled);
        legacy.set("config-version", null);
        legacy.set("command", null);
        legacy.set("engine", null);
        legacy.set("cooldown-store", null);
        legacy.set("defaults.target-size", 777);
        legacy.set("defaults.cooldown-seconds", 91);
        legacy.set("defaults.search-attempts", 17);
        legacy.set("defaults.trigger-debounce-seconds", 7);
        legacy.set("portals.owner.source-world", "owner_world");
        legacy.set("portals.owner.target-world", "world");
        legacy.set("portals.owner.min.x", 1);
        legacy.set("portals.owner.min.y", 2);
        legacy.set("portals.owner.min.z", 3);
        legacy.set("portals.owner.max.x", 4);
        legacy.set("portals.owner.max.y", 5);
        legacy.set("portals.owner.max.z", 6);
        legacy.set("portals.owner.min-y", 300);
        legacy.set("portals.owner.max-y", -20);
        Path file = temporaryDirectory.resolve(RtpConfigLoader.RESOURCE_NAME);
        Files.writeString(file, legacy.saveToString(), StandardCharsets.UTF_8);

        RtpLoadedConfig loaded = loader(bundled).load();

        assertEquals(3, loaded.yaml().getInt("config-version"));
        assertEquals(777, loaded.snapshot().command().target().targetSize());
        assertEquals(0, loaded.snapshot().command().target()
                .minimumDistanceFromCenter());
        assertEquals(91, loaded.snapshot().command().target().cooldownSeconds());
        assertEquals(17, loaded.snapshot().maximumAttempts());
        assertEquals(7, loaded.snapshot().triggerDebounceSeconds());
        assertEquals("owner_world", loaded.yaml().getString(
                "portals.owner.source-world"));
        assertEquals(2, loaded.snapshot().portals().size(),
                "the production spawn portal and migrated owner portal both remain");
        assertEquals("owner", loaded.snapshot().portals().getFirst().id());
        assertEquals(-20, loaded.snapshot().portals().getFirst().target().minimumY());
        assertEquals(300, loaded.snapshot().portals().getFirst().target().maximumY());
    }

    @Test
    void versionTwoMigrationAddsBoundedCommandCenterExclusionOnlyOnce()
            throws Exception {
        String bundled = bundled();
        YamlConfiguration versionTwo = new YamlConfiguration();
        versionTwo.loadFromString(bundled);
        versionTwo.set("config-version", 2);
        versionTwo.set("defaults.minimum-distance-from-center", null);
        versionTwo.set("command.minimum-distance-from-center", null);
        versionTwo.set("command.target-size", 6_000);
        Path file = temporaryDirectory.resolve(RtpConfigLoader.RESOURCE_NAME);
        Files.writeString(file, versionTwo.saveToString(), StandardCharsets.UTF_8);

        RtpLoadedConfig loaded = loader(bundled).load();

        assertEquals(3, loaded.yaml().getInt("config-version"));
        assertEquals(0, loaded.yaml().getInt(
                "defaults.minimum-distance-from-center"));
        assertEquals(0, loaded.snapshot().command().target()
                .minimumDistanceFromCenter());

        loaded.yaml().set("command.minimum-distance-from-center", 1_234);
        Files.writeString(file, loaded.yaml().saveToString(), StandardCharsets.UTF_8);
        assertEquals(1_234, loader(bundled).load().snapshot().command().target()
                .minimumDistanceFromCenter());
    }

    @Test
    void currentOwnerRemovedCommandIsNotRestored() throws Exception {
        String bundled = bundled();
        YamlConfiguration current = new YamlConfiguration();
        current.loadFromString(bundled);
        current.set("command", null);
        Files.writeString(
                temporaryDirectory.resolve(RtpConfigLoader.RESOURCE_NAME),
                current.saveToString(),
                StandardCharsets.UTF_8);

        IOException failure = assertThrows(IOException.class, () -> loader(bundled).load());

        assertTrue(failure.getMessage().contains("command.messages.prefix"));
        YamlConfiguration unchanged = YamlConfiguration.loadConfiguration(
                temporaryDirectory.resolve(RtpConfigLoader.RESOURCE_NAME).toFile());
        assertFalse(unchanged.contains("command"));
    }

    @Test
    void unsafeOrMalformedCommandFailsClosed() throws Exception {
        String bundled = bundled();
        YamlConfiguration invalid = new YamlConfiguration();
        invalid.loadFromString(bundled);
        invalid.set("command.target-size", "lots");
        Files.writeString(
                temporaryDirectory.resolve(RtpConfigLoader.RESOURCE_NAME),
                invalid.saveToString(),
                StandardCharsets.UTF_8);

        IOException failure = assertThrows(IOException.class, () -> loader(bundled).load());

        assertTrue(failure.getMessage().contains("integer"));
    }

    @Test
    void generateChunksDefaultsToTrueInCodeAndIsTypeChecked() throws Exception {
        String bundled = bundled();
        YamlConfiguration shipped = new YamlConfiguration();
        shipped.loadFromString(bundled);
        assertFalse(shipped.contains("engine.generate-chunks"),
                "the setting is a code default, not a shipped key");
        assertTrue(loaderWithBundledFile().load().snapshot().generateChunks());

        Path file = temporaryDirectory.resolve(RtpConfigLoader.RESOURCE_NAME);
        YamlConfiguration disabled = new YamlConfiguration();
        disabled.loadFromString(bundled);
        disabled.set("engine.generate-chunks", false);
        Files.writeString(file, disabled.saveToString(), StandardCharsets.UTF_8);
        assertFalse(loader(bundled).load().snapshot().generateChunks());

        disabled.set("engine.generate-chunks", "no");
        Files.writeString(file, disabled.saveToString(), StandardCharsets.UTF_8);
        IOException failure = assertThrows(IOException.class, () -> loader(bundled).load());
        assertTrue(failure.getMessage().contains("engine.generate-chunks"));
    }

    @Test
    void unsafePortalRejectsReloadWithoutRewritingItsBytes() throws Exception {
        RtpConfigLoader loader = loaderWithBundledFile();
        loader.load();
        YamlConfiguration invalid = YamlConfiguration.loadConfiguration(
                loader.file().toFile());
        invalid.set("portals.owner.enabled", true);
        invalid.set("portals.owner.source-world", "world");
        invalid.set("portals.owner.target-world", null);
        invalid.save(loader.file().toFile());
        byte[] before = Files.readAllBytes(loader.file());

        IOException failure = assertThrows(IOException.class, loader::load);

        assertTrue(failure.getMessage().contains("Unsafe RTP portal 'owner'"));
        assertArrayEquals(before, Files.readAllBytes(loader.file()));
    }

    @Test
    void targetedPortalUpdatePreservesAllOtherRawBytesForLfAndCrlf()
            throws Exception {
        String canonical = bundled().replace("\r\n", "\n");
        for (String lineEnding : java.util.List.of("\n", "\r\n")) {
            String original = ("owner-extension:\n"
                    + "  order: [second, first]\n"
                    + canonical).replace("\n", lineEnding);
            Path file = temporaryDirectory.resolve(RtpConfigLoader.RESOURCE_NAME);
            Files.writeString(file, original, StandardCharsets.UTF_8);
            RtpConfigLoader loader = loader(bundled());
            loader.load();
            String prefix = original.substring(0, original.indexOf("portals:"));

            RtpLoadedConfig updated = loader.updatePortals(yaml -> {
                String root = "portals.owner";
                yaml.set(root + ".enabled", true);
                yaml.set(root + ".source-world", "owner_source");
                yaml.set(root + ".target-world", "owner_target");
                yaml.set(root + ".min.x", -10);
                yaml.set(root + ".min.y", 20);
                yaml.set(root + ".min.z", -30);
                yaml.set(root + ".max.x", 40);
                yaml.set(root + ".max.y", 90);
                yaml.set(root + ".max.z", 60);
                yaml.set(root + ".target-center-x", 123);
                yaml.set(root + ".target-center-z", -456);
                yaml.set(root + ".target-size", 777);
                yaml.set(root + ".min-y", -20);
                yaml.set(root + ".max-y", 300);
                yaml.set(root + ".warmup-seconds", 9);
                yaml.set(root + ".cooldown-seconds", 91);
                yaml.set(root + ".cancel-on-damage", true);
                yaml.set(root + ".permission", "owner.rtp.permission");
            });

            String after = Files.readString(file, StandardCharsets.UTF_8);
            assertTrue(after.startsWith(prefix));
            assertEquals("owner_source", updated.yaml().getString(
                    "portals.owner.source-world"));
            assertEquals(777, updated.snapshot().portals().getFirst()
                    .target().targetSize());
            assertEquals(91, updated.snapshot().portals().getFirst()
                    .target().cooldownSeconds());
            assertEquals("owner.rtp.permission",
                    updated.snapshot().portals().getFirst().permission());
            assertEquals(lineEnding.equals("\r\n"), after.contains("\r\n"));
            byte[] stable = Files.readAllBytes(file);
            loader.load();
            assertArrayEquals(stable, Files.readAllBytes(file));
        }
    }

    @Test
    void isolatedRuntimeFixtureLoadsTypedAndRemainsByteStable()
            throws Exception {
        String fixtureRoot = System.getenv("SHOTZOK_A4_RUNTIME_FIXTURES");
        Assumptions.assumeTrue(fixtureRoot != null && !fixtureRoot.isBlank());
        Path fixture = Path.of(fixtureRoot).resolve(RtpConfigLoader.RESOURCE_NAME);
        Assumptions.assumeTrue(Files.isRegularFile(fixture));
        Path target = temporaryDirectory.resolve(RtpConfigLoader.RESOURCE_NAME);
        Files.copy(fixture, target);
        RtpConfigLoader loader = loader(bundled());

        RtpLoadedConfig loaded = loader.load();
        byte[] stable = Files.readAllBytes(target);
        loader.load();

        assertTrue(loaded.snapshot().maximumAttempts() > 0);
        assertArrayEquals(stable, Files.readAllBytes(target));
    }

    @Test
    void commandGateCoversPlayerOnlyUsageDisabledAndPermission() throws Exception {
        RtpCommandSnapshot command = loaderWithBundledFile().load().snapshot().command();

        assertEquals(
                RtpCommandGate.Decision.PLAYER_ONLY,
                RtpCommandGate.decide(false, 0, true, command, true));
        assertEquals(
                RtpCommandGate.Decision.USAGE,
                RtpCommandGate.decide(true, 1, true, command, true));
        assertEquals(
                RtpCommandGate.Decision.DISABLED,
                RtpCommandGate.decide(true, 0, false, command, true));
        assertEquals(
                RtpCommandGate.Decision.NO_PERMISSION,
                RtpCommandGate.decide(true, 0, true, command, false));
        assertEquals(
                RtpCommandGate.Decision.SUBMIT,
                RtpCommandGate.decide(true, 0, true, command, true));
    }

    @Test
    void coreAndPaperSurfacesRegisterOnlyTheExpectedPlayerPermission()
            throws ReflectiveOperationException, IOException {
        var routes = ShotzokCorePlugin.class.getDeclaredField("ROUTED_COMMANDS");
        routes.setAccessible(true);
        assertTrue(((Set<?>) routes.get(null)).contains("rtp"));
        YamlConfiguration paper = YamlConfiguration.loadConfiguration(
                new java.io.InputStreamReader(
                        getClass().getClassLoader().getResourceAsStream("paper-plugin.yml"),
                        StandardCharsets.UTF_8));
        assertTrue(paper.contains("permissions.shotzokcore.rtp.use"));
        assertFalse(paper.contains("permissions.shotzokcore.rtp.cost"));
    }

    private RtpConfigLoader loaderWithBundledFile() throws Exception {
        String bundled = bundled();
        Files.writeString(
                temporaryDirectory.resolve(RtpConfigLoader.RESOURCE_NAME),
                bundled,
                StandardCharsets.UTF_8);
        return loader(bundled);
    }

    private RtpConfigLoader loader(String bundled) {
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        Logger logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        when(plugin.getDataFolder()).thenReturn(temporaryDirectory.toFile());
        when(plugin.getLogger()).thenReturn(logger);
        when(plugin.getResource(RtpConfigLoader.RESOURCE_NAME)).thenAnswer(ignored ->
                new ByteArrayInputStream(bundled.getBytes(StandardCharsets.UTF_8)));
        return new RtpConfigLoader(plugin);
    }

    private String bundled() throws IOException {
        try (var input = getClass().getClassLoader()
                .getResourceAsStream(RtpConfigLoader.RESOURCE_NAME)) {
            if (input == null) {
                throw new IOException("Bundled RTP config is missing.");
            }
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
