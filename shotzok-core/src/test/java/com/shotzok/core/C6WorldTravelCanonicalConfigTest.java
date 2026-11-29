package com.shotzok.core;

import static com.shotzok.configdesign.NeutralDefaults.forwardPort;
import static com.shotzok.configdesign.C1ConfigTestSupport.leaves;
import static com.shotzok.configdesign.C1ConfigTestSupport.parse;
import static com.shotzok.configdesign.C1ConfigTestSupport.productionTemplate;
import static com.shotzok.configdesign.C1ConfigTestSupport.resource;
import static com.shotzok.configdesign.C1ConfigTestSupport.sha256;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import com.shotzok.core.text.ConfigText;
import com.shotzok.core.text.ConfiguredLore;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class C6WorldTravelCanonicalConfigTest {
    private static final Map<String, String> SOURCES = Map.of(
            "spawn.yml", "BD38ED3EA12ED4715A6BF975ACF925AE224768DDA305E00CD5453C05605B7179",
            "homes.yml", "9B8F0E2C395EEE5F7861AFBC6877F2739E924EB1489C2D3BB228E364F350F5C6",
            "rtp-portals.yml", "1C2D638523D8FA3CAA3998AE5A9E292DA5645B2752BB8861EAD1D38E0350427A",
            "double-jump.yml", "E7FCE7BA84C09DDCFDB2C64E358EADDF8C4781B69E9E8699ABE8C22ABA73578A",
            "events.yml", "B91DEBBE1F9C1D74D7A89249A65C3EE52761E7C9291E0DAB4165C554878A6514");
    private static final List<String> ALL = List.copyOf(SOURCES.keySet());

    @BeforeAll
    static void bootstrap() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void immutableProductionSourcesRemainLeafEquivalent(@TempDir Path temporary)
            throws Exception {
        for (Map.Entry<String, String> entry : SOURCES.entrySet()) {
            String name = entry.getKey();
            byte[] source = source(name);
            assertEquals(entry.getValue(), sha256(source), name);
            YamlConfiguration expected = parse("C6 source " + name, forwardPort(name, source));
            if (name.equals("rtp-portals.yml")) {
                canonicalizeRtpCenterExclusion(expected);
            }
            if (name.equals("events.yml")) {
                normalizeLore(expected);
                canonicalizeTournament(expected);
            }
            switch (name) {
                case "spawn.yml" -> WorldTravelConfigValidation.spawn(expected);
                case "homes.yml" -> WorldTravelConfigValidation.homes(expected);
                case "double-jump.yml" ->
                        WorldTravelConfigValidation.doubleJump(expected);
                case "events.yml" -> WorldTravelConfigValidation.events(expected);
                case "rtp-portals.yml" -> loadRtp(temporary, source);
                default -> throw new AssertionError(name);
            }
            YamlConfiguration actual = parse(
                    "C6 canonical " + name, productionTemplate(name));
            // Additive, opt-in entity routing does not rewrite the immutable spawn fixture.
            if (name.equals("spawn.yml")) actual.set("end-entity-exit", null);
            if (name.equals("rtp-portals.yml")) {
                actual.set("rank-benefits", null);
                actual.set("anti-esp", null);
            }
            if (name.equals("events.yml")) {
                actual.set("combat", null);
                actual.set("ground-removal", null);
                actual.set("celebration", null);
                for (String key : List.of("eliminated-spectating", "kill-credited", "arena-controls-live-only",
                        "border-control-usage", "border-controlled", "floor-control-usage", "floor-no-bedrock", "floor-controlled")) {
                    actual.set("messages." + key, null);
                }
            }
            assertLeafEquivalent(expected, actual, name);
        }
    }

    @Test
    void bundledAndProductionOutputsAreIdenticalAndStrictlyValidated(
            @TempDir Path temporary
    ) throws Exception {
        for (String name : ALL) {
            byte[] bundled = resource(name);
            byte[] production = productionTemplate(name);
            assertArrayEquals(bundled, production, name);
            assertTrue(new String(production, StandardCharsets.UTF_8)
                    .startsWith("# ============================================================\n"
                            + "# SHOTZOKCORE - "), name);
            YamlConfiguration config = parse("C6 " + name, production);
            switch (name) {
                case "spawn.yml" -> WorldTravelConfigValidation.spawn(config);
                case "homes.yml" -> WorldTravelConfigValidation.homes(config);
                case "double-jump.yml" ->
                        WorldTravelConfigValidation.doubleJump(config);
                case "events.yml" -> WorldTravelConfigValidation.events(config);
                case "rtp-portals.yml" -> loadRtp(temporary, production);
                default -> throw new AssertionError(name);
            }
        }
    }

    @Test
    void productionAuthorityLocationsLimitsAndSchedulesRemainExact()
            throws Exception {
        YamlConfiguration spawn = parse("spawn", productionTemplate("spawn.yml"));
        assertEquals("world_spawn", spawn.getString("spawn.world"));
        assertEquals(148.4121416599309D, spawn.getDouble("spawn.x"));
        assertEquals(-0.01074414D, spawn.getDouble("spawn.yaw"));
        assertEquals(5, spawn.getInt("teleport.warmup-seconds"));
        assertEquals(List.of(0, 10), spawn.getMapList(
                        "teleport.cooldown-permissions").stream()
                .map(rule -> ((Number) rule.get("seconds")).intValue()).toList());

        YamlConfiguration homes = parse("homes", productionTemplate("homes.yml"));
        assertEquals(3, homes.getInt("limits.default"));
        assertEquals(9, homes.getMapList("limits.permission-limits")
                .getFirst().get("homes"));
        assertEquals(List.of(10, 11, 12, 13, 14),
                homes.getIntegerList("fallback-gui.home-slots"));
        assertEquals("https://example.com/store",
                homes.getString("locked-homes.store-link"));

        YamlConfiguration rtp = parse("rtp", productionTemplate("rtp-portals.yml"));
        assertEquals(0, rtp.getInt("defaults.warmup-seconds"));
        assertEquals(5, rtp.getInt("command.warmup-seconds"));
        assertEquals(10_000, rtp.getInt("command.target-size"));
        assertEquals(0, rtp.getInt(
                "command.minimum-distance-from-center"));
        assertEquals(0, rtp.getInt(
                "defaults.minimum-distance-from-center"));
        assertEquals("world_spawn", rtp.getString("portals.spawn.source-world"));
        assertEquals(144, rtp.getInt("portals.spawn.min.x"));
        assertEquals(161, rtp.getInt("portals.spawn.min.z"));

        YamlConfiguration jump = parse(
                "double jump", productionTemplate("double-jump.yml"));
        assertEquals("world_spawn", jump.getString("regions.spawn.world"));
        assertEquals(12, jump.getInt("regions.spawn.min.x"));
        assertEquals(253, jump.getInt("regions.spawn.max.z"));
        assertEquals(1.6D, jump.getDouble("tiers.rank.forward-strength"));

        YamlConfiguration events = parse("events", productionTemplate("events.yml"));
        assertEquals(List.of(120, 60, 30, 10, 5, 4, 3, 2, 1),
                events.getIntegerList("join.countdown-broadcast-seconds"));
        assertEquals(10, events.getInt("live.countdown-seconds"));
        assertEquals(List.of("plains", "desert", "snow"), List.copyOf(
                events.getConfigurationSection("world-themes").getKeys(false)));
        assertEquals(43, events.getMapList("world-themes.plains.layers")
                .get(2).get("height"));
    }

    @Test
    void malformedCoordinatesMaterialsSoundsParticlesAndDuplicatesFailClosed()
            throws Exception {
        YamlConfiguration spawn = parse("spawn", productionTemplate("spawn.yml"));
        spawn.set("spawn.x", Double.NaN);
        assertThrows(IOException.class,
                () -> WorldTravelConfigValidation.spawn(spawn));

        YamlConfiguration homes = parse("homes", productionTemplate("homes.yml"));
        homes.set("fallback-gui.detail.teleport-slot", 27);
        assertThrows(IOException.class,
                () -> WorldTravelConfigValidation.homes(homes));

        YamlConfiguration jump = parse(
                "double jump", productionTemplate("double-jump.yml"));
        jump.set("regions.spawn.max.z", null);
        YamlConfiguration incompleteRegion = jump;
        assertThrows(IOException.class,
                () -> WorldTravelConfigValidation.doubleJump(incompleteRegion));
        jump = parse("double jump", productionTemplate("double-jump.yml"));
        jump.set("effects.particles.particle", "NOT_A_PARTICLE");
        YamlConfiguration invalidParticle = jump;
        assertThrows(IOException.class,
                () -> WorldTravelConfigValidation.doubleJump(invalidParticle));

        YamlConfiguration events = parse("events", productionTemplate("events.yml"));
        events.set("world-themes.plains.layers", List.of(Map.of(
                "material", "NOT_A_MATERIAL", "height", 1)));
        YamlConfiguration invalidTheme = events;
        assertThrows(IOException.class,
                () -> WorldTravelConfigValidation.events(invalidTheme));
        events = parse("events", productionTemplate("events.yml"));
        events.set("sounds.live.sound", "NOT_A_SOUND");
        YamlConfiguration invalidSound = events;
        assertThrows(IOException.class,
                () -> WorldTravelConfigValidation.events(invalidSound));
        events = parse("events", productionTemplate("events.yml"));
        events.set("world-themes.plains.biome", "NOT_A_BIOME");
        YamlConfiguration invalidBiome = events;
        assertThrows(IOException.class,
                () -> WorldTravelConfigValidation.events(invalidBiome));
        events = parse("events", productionTemplate("events.yml"));
        events.set("defaults.join-seconds", 1);
        YamlConfiguration invalidSchedule = events;
        assertThrows(IOException.class,
                () -> WorldTravelConfigValidation.events(invalidSchedule));

        String duplicate = new String(
                productionTemplate("spawn.yml"), StandardCharsets.UTF_8)
                + "\nspawn: {}\n";
        assertThrows(IOException.class,
                () -> StrictYamlConfigLoader.parse("duplicate spawn", duplicate));
    }

    @Test
    void ownerDeletedOptionalRootsRemainAbsentAndProtected() throws Exception {
        YamlConfiguration homes = parse("homes", productionTemplate("homes.yml"));
        homes.set("limits.permission-limits", null);
        WorldTravelConfigValidation.homes(homes);
        assertFalse(homes.contains("limits.permission-limits"));
        assertProtected(OwnerConfigProfile.HOMES,
                "limits", "limits.permission-limits");
        assertProtected(OwnerConfigProfile.SPAWN,
                "teleport", "teleport.sounds");
        assertProtected(OwnerConfigProfile.RTP,
                "portals", "portals.owner-removed");
        assertProtected(OwnerConfigProfile.DOUBLE_JUMP,
                "regions", "regions.owner-removed");
        assertProtected(OwnerConfigProfile.EVENTS,
                "world-themes", "world-themes.owner-removed");
    }

    @Test
    void locationPlaceholdersStayLiteralAndLoreEmptyContractIsCanonical() {
        String plain = net.kyori.adventure.text.serializer.plain
                .PlainTextComponentSerializer.plainText().serialize(
                        ConfigText.parse(
                                "&aWorld: %world%",
                                Map.of("world", "<red>&cowner_world")));
        assertEquals("World: <red>&cowner_world", plain);
        assertEquals(List.of(" ", "&7Coordinate: %x%"),
                ConfiguredLore.visibleLines(List.of(
                        "", " ", "&7Coordinate: %x%")));
    }

    @Test
    void documentedProtectionExactlyMatchesReviewedProfiles() throws Exception {
        String docs = Files.readString(configDesignDocument(), StandardCharsets.UTF_8);
        for (OwnerConfigProfile profile : List.of(
                OwnerConfigProfile.SPAWN,
                OwnerConfigProfile.HOMES,
                OwnerConfigProfile.RTP,
                OwnerConfigProfile.DOUBLE_JUMP,
                OwnerConfigProfile.EVENTS)) {
            assertEquals(new LinkedHashSet<>(profile.ownerManagedSections()),
                    documentedRoots(docs, profile.resourceName()),
                    profile.resourceName());
        }
    }

    @Test
    void strictLfCrLfAndRepeatedReadsNeverRewrite(@TempDir Path temporary)
            throws Exception {
        for (String name : ALL) {
            byte[] canonical = productionTemplate(name);
            String lf = new String(canonical, StandardCharsets.UTF_8)
                    .replace("\r\n", "\n");
            String crlf = lf.replace("\n", "\r\n");
            assertEquals(
                    StrictYamlConfigLoader.parse(name + " LF", lf)
                            .yaml().saveToString(),
                    StrictYamlConfigLoader.parse(name + " CRLF", crlf)
                            .yaml().saveToString(),
                    name);
            Path copy = temporary.resolve(name);
            Files.write(copy, canonical);
            StrictYamlConfigLoader.load(copy);
            StrictYamlConfigLoader.load(copy);
            assertArrayEquals(canonical, Files.readAllBytes(copy), name);
        }
    }

    private static RtpLoadedConfig loadRtp(Path temporary, byte[] canonical)
            throws Exception {
        Path folder = temporary.resolve("rtp-" + System.nanoTime());
        Files.createDirectories(folder);
        Files.write(folder.resolve("rtp-portals.yml"), canonical);
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        Logger logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        when(plugin.getDataFolder()).thenReturn(folder.toFile());
        when(plugin.getLogger()).thenReturn(logger);
        when(plugin.getResource("rtp-portals.yml")).thenReturn(
                new ByteArrayInputStream(canonical));
        return new RtpConfigLoader(plugin).load();
    }

    private static byte[] source(String name) throws Exception {
        return resource("config-design/c6/source/" + name + ".gz");
    }

    private static void normalizeLore(YamlConfiguration config) {
        for (String path : List.copyOf(config.getKeys(true))) {
            if (!path.endsWith(".lore")
                    || !(config.get(path) instanceof List<?> raw)) {
                continue;
            }
            List<String> normalized = new ArrayList<>();
            for (Object value : raw) {
                if (value == null) {
                    continue;
                }
                String line = String.valueOf(value);
                normalized.add(line.isEmpty() ? " " : line);
            }
            config.set(path, normalized);
        }
    }

    private static void canonicalizeRtpCenterExclusion(
            YamlConfiguration expected
    ) {
        expected.set("config-version", 3);
        expected.set("defaults.minimum-distance-from-center", 0);
        expected.set("command.minimum-distance-from-center", 0);
    }

    /**
     * Tournament orchestration is the reviewed post-C6 additive Events surface.
     * Keep the immutable C6 fixture authoritative for every older event leaf.
     */
    private static void canonicalizeTournament(YamlConfiguration expected) {
        expected.set("config-version", 4);
        expected.set("messages.usage",
                "&cUsage: /event [leave|spectate|status] or /event admin");
        expected.set("messages.spectating",
                "&aYou are now spectating &f%event%&a. Use &f/event leave &ato return safely.");
        expected.set("messages.spectate-left",
                "&aYou stopped spectating and returned to your previous location.");
        expected.set("messages.spectate-failed",
                "&cYou could not be moved into spectator mode safely.");
        expected.set("messages.spectate-participant-denied",
                "&cLeave the event as a participant before spectating it.");
        expected.set("messages.spectate-leave-first",
                "&cUse &f/event leave &cto stop spectating before joining the event.");
        expected.set("messages.spectate-teleport-blocked",
                "&cSpectators cannot leave the event world. Use &f/event leave&c.");
        expected.set("messages.spectate-gamemode-locked",
                "&cUse &f/event leave &cbefore changing game mode.");
        expected.set("messages.admin-usage",
                "&cUsage: /event admin [create|saved|kits|tournament|stop|status|reload]");
        expected.set("messages.reload-active-blocked",
                "&cStop the active event or tournament before reloading event data.");
        expected.set("messages.tournament-storage-unavailable",
                "&cTournament storage is unavailable. Fix the data file and restart before creating one.");
        expected.set("messages.tournament-already-active",
                "&cA tournament is already active at stage &f%stage%&c.");
        expected.set("messages.tournament-invalid",
                "&cTournament setup is invalid: &f%errors%&c.");
        expected.set("messages.tournament-save-failed",
                "&cTournament progress could not be saved. Check the console.");
        expected.set("messages.tournament-created",
                "&aCreated the tournament and started preparing stage &f%stage%&a: &f%event%&a.");
        expected.set("messages.tournament-created-paused",
                "&eCreated the tournament, but stage &f%stage% &ecould not start. Staff can retry it from Tournament Control.");
        expected.set("messages.tournament-already-finished",
                "&eThat tournament has already finished.");
        expected.set("messages.no-active-tournament",
                "&eThere is no active tournament.");
        expected.set("messages.tournament-preset-missing",
                "&cThe saved event for tournament stage &f%stage% &cno longer exists.");
        expected.set("messages.tournament-preset-invalid",
                "&cTournament event &f%event% &cis invalid: &f%errors%&c.");
        expected.set("messages.tournament-not-enough-eligible",
                "&cStage &f%stage% &cdoes not have enough eligible players to start.");
        expected.set("messages.tournament-not-eligible",
                "&cYou are not eligible for this tournament stage.");
        expected.set("messages.tournament-preset-in-use",
                "&cThat event is used by the active tournament and cannot be deleted.");
        expected.set("messages.tournament-draft-missing",
                "&cYour tournament draft expired. Create it again.");
        expected.set("messages.tournament-one-winner-required",
                "&cA tournament stage must use an event configured for exactly one winner.");
        expected.set("messages.tournament-status",
                "&eTournament stage &f%stage%&e/3: &f%event% &8| &f%roster% &7registered");
        expected.set("messages.broadcast-tournament-roster-locked",
                "&6Tournament registration closed with &f%roster% players&6.");
        expected.set("messages.broadcast-tournament-save-failed",
                "&cTournament progress could not be saved. The current stage is stopping safely.");
        expected.set("messages.broadcast-tournament-stage-paused",
                "&eTournament stage &f%stage% &ewas stopped. Staff can retry the same stage.");
        expected.set("messages.broadcast-tournament-stage-complete",
                "&6Round %completed_round% is finished. Round %round% will start soon.");
        expected.set("messages.broadcast-tournament-final-point",
                "&6Final score: &f%finalist_one% &e%finalist_one_wins% &8- &e%finalist_two_wins% &f%finalist_two% &8(first to %final_first_to%)");
        expected.set("messages.broadcast-tournament-final-rematch",
                "&eFinal match &f%final_match% &estarts automatically in a fresh arena.");
        expected.set("messages.broadcast-tournament-final-rematch-paused",
                "&eThe next final match is paused until both finalists are online. Staff can retry it.");
        expected.set("messages.broadcast-tournament-champion",
                "&6&lTOURNAMENT CHAMPION: &f%winner%");
        expected.set("messages.broadcast-tournament-cancelled",
                "&cThe tournament was cancelled by staff.");

        expected.set("menus.admin.tournament.material", "NETHER_STAR");
        expected.set("menus.admin.tournament.name", "&dTournament");
        expected.set("menus.admin.tournament.lore", List.of(
                "&7Select three saved events",
                "&7and run one shared roster.",
                " ",
                "&eClick to manage."));
        expected.set("menus.admin.tournament-active.material", "NETHER_STAR");
        expected.set("menus.admin.tournament-active.name", "&6Active Tournament");
        expected.set("menus.admin.tournament-active.lore", List.of(
                "&7Stage: &f%stage%&7/3",
                "&7Current: &f%event%",
                " ",
                "&eClick to manage."));

        expected.set("menus.tournament-builder.title", "&8Tournament Builder");
        setTournamentStageItem(expected, "stage-1", "END_CRYSTAL",
                "&eStage %stage%");
        setTournamentStageItem(expected, "stage-2", "DIAMOND_CHESTPLATE",
                "&eStage %stage%");
        setTournamentStageItem(expected, "stage-3", "MACE",
                "&eStage %stage% - Final");
        expected.set("menus.tournament-builder.first-to.slot", 20);
        expected.set("menus.tournament-builder.first-to.material", "TARGET");
        expected.set("menus.tournament-builder.first-to.name",
                "&dFinal: First to %final_first_to%");
        expected.set("menus.tournament-builder.first-to.lore", List.of(
                "&7Each point uses a fresh event world",
                "&7with reset kits and the same finalists.",
                " ",
                "&eLeft-click: +1",
                "&eRight-click: -1",
                "&eShift-click: reset to 1"));
        expected.set("menus.tournament-builder.start.material", "LIME_CONCRETE");
        expected.set("menus.tournament-builder.start.name", "&aStart Tournament");
        expected.set("menus.tournament-builder.start.lore", List.of(
                "&f%errors%", " ", "&eClick to start stage 1."));
        expected.set("menus.tournament-builder.start-invalid.material", "RED_CONCRETE");
        expected.set("menus.tournament-builder.start-invalid.name",
                "&cTournament Not Ready");
        expected.set("menus.tournament-builder.start-invalid.lore", List.of(
                "&c%errors%", " ", "&7Select three valid events first."));
        expected.set("menus.tournament-presets.title",
                "&8Select Stage %stage% Event");

        expected.set("menus.tournament-control.title", "&8Tournament Control");
        expected.set("menus.tournament-control.summary.material", "NETHER_STAR");
        expected.set("menus.tournament-control.summary.name", "&6Tournament Status");
        expected.set("menus.tournament-control.summary.lore", List.of(
                "&7Stage 1: &f%stage_one%",
                "&7Stage 2: &f%stage_two%",
                "&7Stage 3: &f%stage_three%",
                " ",
                "&7Roster: &f%roster%",
                "&7Winner 1: &f%stage_one_winner%",
                "&7Winner 2: &f%stage_two_winner%"));
        expected.set("menus.tournament-control.start-stage.material", "LIME_CONCRETE");
        expected.set("menus.tournament-control.start-stage.name", "&aStart Stage %stage%");
        expected.set("menus.tournament-control.start-stage.lore", List.of(
                "&f%event%", " ", "&eClick to open this stage."));
        expected.set("menus.tournament-control.running.material", "CLOCK");
        expected.set("menus.tournament-control.running.name", "&eStage %stage% Running");
        expected.set("menus.tournament-control.running.lore", List.of(
                "&f%event%", " ", "&7Finish or stop the active event first."));
        expected.set("menus.tournament-control.cancel.material", "RED_CONCRETE");
        expected.set("menus.tournament-control.cancel.name", "&cCancel Tournament");
        expected.set("menus.tournament-control.cancel.lore", List.of(
                "&7Stops the active stage and", "&7clears the tournament roster."));

        expected.set("menus.cancel-tournament.title", "&8Cancel Tournament?");
        expected.set("menus.cancel-tournament.confirm.material", "RED_CONCRETE");
        expected.set("menus.cancel-tournament.confirm.name", "&cCancel Tournament");
        expected.set("menus.cancel-tournament.confirm.lore", List.of(
                "&7Stop the current stage and", "&7clear all tournament progress."));
        expected.set("menus.cancel-tournament.cancel.material", "LIME_CONCRETE");
        expected.set("menus.cancel-tournament.cancel.name", "&aKeep Tournament");
        expected.set("menus.cancel-tournament.cancel.lore", List.of());
    }

    private static void setTournamentStageItem(
            YamlConfiguration expected,
            String key,
            String material,
            String name
    ) {
        String root = "menus.tournament-builder." + key;
        expected.set(root + ".material", material);
        expected.set(root + ".name", name);
        expected.set(root + ".lore", List.of(
                "&f%event%", " ", "&eClick to select an event."));
    }

    private static void assertLeafEquivalent(
            YamlConfiguration expected,
            YamlConfiguration actual,
            String name
    ) {
        Map<String, Object> expectedLeaves = leaves(expected);
        Map<String, Object> actualLeaves = leaves(actual);
        Map<String, Object> differences = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : expectedLeaves.entrySet()) {
            if (!java.util.Objects.equals(
                    entry.getValue(), actualLeaves.get(entry.getKey()))) {
                differences.put(entry.getKey(), List.of(
                        entry.getValue(), actualLeaves.get(entry.getKey())));
            }
        }
        assertEquals(expectedLeaves.keySet(), actualLeaves.keySet(), name);
        assertTrue(differences.isEmpty(), name + " changed leaves: " + differences);
    }

    private static void assertProtected(
            OwnerConfigProfile profile,
            String parent,
            String child
    ) {
        assertFalse(ConfigMergePolicy.mayRestoreMissingChild(
                parent, child, profile.ownerManagedSections()));
    }

    private static Set<String> documentedRoots(String docs, String resourceName) {
        String marker = "| `" + resourceName + "` |";
        String row = docs.lines()
                .filter(line -> line.startsWith(marker))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "Missing documented profile row: " + resourceName));
        String roots = row.substring(marker.length(), row.lastIndexOf('|')).trim();
        Set<String> documented = new LinkedHashSet<>();
        for (String root : roots.split(",")) {
            documented.add(root.trim().replace("`", ""));
        }
        return documented;
    }

    private static Path configDesignDocument() {
        Path current = Path.of("").toAbsolutePath();
        for (Path candidate : List.of(
                current.resolve("docs/CONFIG-DESIGN.md"),
                current.resolve("../docs/CONFIG-DESIGN.md").normalize())) {
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
        }
        throw new AssertionError("Could not locate docs/CONFIG-DESIGN.md");
    }
}
