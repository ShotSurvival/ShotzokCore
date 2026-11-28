package com.shotzok.configdesign;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.core.CoreCommands;
import com.shotzok.core.OwnerConfigProfile;
import com.shotzok.core.StrictYamlConfigLoader;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

final class C8ConfigReleaseAuditTest {
    private static final String HEADER =
            "# ============================================================";
    private static final List<String> EXPECTED_FILES = List.of(
            "admin-panel.yml",
            "advancement-keys.yml",
            "advancement-xp.yml",
            "advancement-xp-messages.yml",
            "afk-rewards.yml",
            "analytics.yml",
            "auction-house.yml",
            "bank.yml",
            "bounties.yml",
            "broadcast.yml",
            "challenges.yml",
            "discord.yml",
            "double-jump.yml",
            "economy.yml",
            "economy-operations.yml",
            "events.yml",
            "free-keys.yml",
            "guide.yml",
            "homes.yml",
            "keyshop.yml",
            "kill-rewards.yml",
            "leaderboards.yml",
            "links.yml",
            "maintenance.yml",
            "mod-panel.yml",
            "money-commands.yml",
            "money-shop.yml",
            "profile.yml",
            "ranks.yml",
            "reports.yml",
            "rtp-portals.yml",
            "rules.yml",
            "sell.yml",
            "settings.yml",
            "spawn.yml",
            "startup-banner.yml",
            "tpa.yml",
            "update-book.yml",
            "vanish.yml",
            "worth.yml");

    @Test
    void manifestAccountsForEveryStrictProductionConfigExactlyOnce()
            throws Exception {
        Path root = repositoryRoot();
        Map<String, ManifestEntry> entries = manifest(root);
        assertEquals(EXPECTED_FILES, List.copyOf(entries.keySet()));

        Path production = root.resolve("production-configs");
        Path resources = root.resolve("shotzok-core/src/main/resources");
        Set<String> actualProduction = fileNames(production);
        assertEquals(new HashSet<>(EXPECTED_FILES), actualProduction);

        Set<String> expectedResources = new HashSet<>(EXPECTED_FILES);
        expectedResources.remove("advancement-keys.yml");
        expectedResources.add("paper-plugin.yml");
        assertEquals(expectedResources, fileNames(resources));

        for (ManifestEntry entry : entries.values()) {
            Path productionFile = production.resolve(entry.filename());
            assertFalse(Files.isSymbolicLink(productionFile), entry.filename());
            byte[] bytes = Files.readAllBytes(productionFile);
            assertEquals(entry.bytes(), bytes.length, entry.filename());
            assertEquals(entry.sha256(), sha256(bytes), entry.filename());

            String raw = strictUtf8(bytes);
            assertTrue(raw.startsWith(HEADER + "\n"), entry.filename());
            YamlConfiguration yaml = StrictYamlConfigLoader.parse(
                    "C8 production " + entry.filename(), raw).yaml();
            if (!entry.schemaVersion().equals("unversioned")) {
                Object version = yaml.contains("schema-version")
                        ? yaml.get("schema-version")
                        : yaml.get("config-version");
                assertNotNull(version, entry.filename());
                assertEquals(entry.schemaVersion(), String.valueOf(version),
                        entry.filename());
            }
            assertFalse(entry.module().isBlank(), entry.filename());
            assertFalse(entry.lifecycle().isBlank(), entry.filename());
            assertFalse(entry.protectedRoots().isBlank(), entry.filename());
            assertFalse(entry.excludedState().isBlank(), entry.filename());

            if (entry.bundled().startsWith("production-only:")) {
                assertEquals("advancement-keys.yml", entry.filename());
                assertFalse(Files.exists(resources.resolve(entry.filename())));
                continue;
            }
            Path resource = resources.resolve(entry.filename());
            assertFalse(Files.isSymbolicLink(resource), entry.filename());
            byte[] resourceBytes = Files.readAllBytes(resource);
            assertEquals(entry.bundled(), sha256(resourceBytes), entry.filename());
            assertArrayEquals(bytes, resourceBytes, entry.filename());
        }
    }

    @Test
    void reviewedOwnerProfilesMatchTheReleaseManifest() throws Exception {
        Map<String, ManifestEntry> entries = manifest(repositoryRoot());
        List<OwnerConfigProfile> profiles = new ArrayList<>();
        profiles.addAll(OwnerConfigProfile.A4_1_COHORT);
        profiles.addAll(OwnerConfigProfile.A4_2_COHORT);
        profiles.addAll(OwnerConfigProfile.A4_3_COHORT);
        profiles.addAll(OwnerConfigProfile.A4_4_COHORT);
        assertEquals(28, profiles.size());

        for (OwnerConfigProfile profile : profiles) {
            ManifestEntry entry = entries.get(profile.resourceName());
            assertNotNull(entry, profile.resourceName());
            assertEquals(String.join(";", profile.ownerManagedSections()),
                    entry.protectedRoots(), profile.resourceName());
        }

        assertEquals(
                "main-menu.buttons;settings;settings-categories;"
                        + "fallback-gui.category-slots;fallback-gui.setting-slots",
                entries.get("settings.yml").protectedRoots());
        assertEquals("leaderboards-menu.entries;top-gui",
                entries.get("leaderboards.yml").protectedRoots());
    }

    @Test
    void lifecycleDocumentationNamesOnlyRegisteredReloadCommands()
            throws Exception {
        Path root = repositoryRoot();
        // CoreCommands is the one table ShotzokCorePlugin registers from, so
        // the registered labels are read from it directly.
        Set<String> registered = new HashSet<>();
        for (CoreCommands.Spec spec : CoreCommands.all()) {
            registered.add(spec.name());
        }
        Map<String, ManifestEntry> entries = manifest(root);

        assertFalse(registered.contains("axp"));
        assertFalse(registered.contains("level"));
        for (String filename : List.of(
                "advancement-keys.yml",
                "advancement-xp.yml",
                "advancement-xp-messages.yml",
                "leaderboards.yml")) {
            assertTrue(entries.get(filename).lifecycle().startsWith("startup-only"));
            String header = firstLines(
                    Files.readString(root.resolve("production-configs").resolve(filename)),
                    14);
            assertFalse(header.contains("/axp reload"), filename);
            assertFalse(header.contains("/level reload"), filename);
        }

        Map<String, String> reloadCommands = Map.ofEntries(
                Map.entry("bank", "bank.yml"),
                Map.entry("adminpanel", "admin-panel.yml"),
                Map.entry("ah", "auction-house.yml"),
                Map.entry("bounty", "bounties.yml"),
                Map.entry("broadcast", "broadcast.yml"),
                Map.entry("challenges", "challenges.yml"),
                Map.entry("doublejump", "double-jump.yml"),
                Map.entry("event", "events.yml"),
                Map.entry("guide", "guide.yml"),
                Map.entry("home", "homes.yml"),
                Map.entry("keyshop", "keyshop.yml"),
                Map.entry("store", "links.yml"),
                Map.entry("maintenance", "maintenance.yml"),
                Map.entry("modpanel", "mod-panel.yml"),
                Map.entry("moneyshop", "money-shop.yml"),
                Map.entry("profile", "profile.yml"),
                Map.entry("ranks", "ranks.yml"),
                Map.entry("reports", "reports.yml"),
                Map.entry("rtpportal", "rtp-portals.yml"),
                Map.entry("rules", "rules.yml"),
                Map.entry("sell", "sell.yml"),
                Map.entry("settings", "settings.yml"),
                Map.entry("spawn", "spawn.yml"),
                Map.entry("tpa", "tpa.yml"),
                Map.entry("whatsnew", "update-book.yml"),
                Map.entry("analytics", "analytics.yml"),
                Map.entry("vanish", "vanish.yml"),
                Map.entry("worth", "worth.yml"));
        for (Map.Entry<String, String> command : reloadCommands.entrySet()) {
            assertTrue(registered.contains(command.getKey()),
                    command.getValue());
            assertTrue(entries.get(command.getValue()).lifecycle().startsWith("reload:"),
                    command.getValue());
        }
    }

    @Test
    void preservedLegacyAdvancementMessagesAreNeverDefaultsMerged()
            throws Exception {
        Path root = repositoryRoot();
        String source = Files.readString(root.resolve(
                "shotzok-core/src/main/java/com/shotzok/advancementxp/"
                        + "AdvancementXpPlugin.java"));
        assertFalse(source.contains(
                "patchResourceDefaults(MESSAGES_RESOURCE, messagesFile)"));
        assertTrue(source.contains("saveMessagesIfMissing()"));
        assertTrue(source.contains(
                "loadStrictAuxConfig(\n                messagesFile,\n"
                        + "                MESSAGES_RESOURCE)"));
    }

    @Test
    void publicPackageAndRunbookExcludeDescriptorsSecretsAndState()
            throws Exception {
        Path root = repositoryRoot();
        Path production = root.resolve("production-configs");
        try (var files = Files.list(production)) {
            for (Path path : files.toList()) {
                assertTrue(path.getFileName().toString().endsWith(".yml"));
                assertFalse(path.getFileName().toString().equals("paper-plugin.yml"));
            }
        }

        String admin = Files.readString(production.resolve("admin-panel.yml"));
        assertFalse(admin.contains("allowed-staff:"));
        assertFalse(admin.contains("allowed-staff-uuids:"));
        assertFalse(admin.contains("reset-keys:"));
        assertFalse(admin.contains("\nstaff:"));

        String reports = Files.readString(production.resolve("reports.yml"));
        assertTrue(reports.contains("SHOTSURVIVAL_REPORT_WEBHOOK"));
        assertTrue(reports.contains("SHOTSURVIVAL_BUG_WEBHOOK"));
        assertFalse(reports.contains("https://"));
        assertFalse(reports.contains("http://"));

        YamlConfiguration maintenance = StrictYamlConfigLoader.parse(
                "public maintenance",
                Files.readString(production.resolve("maintenance.yml"))).yaml();
        assertTrue(maintenance.getStringList("allowed-players").isEmpty());
        assertTrue(maintenance.getConfigurationSection(
                "allowed-player-names").getKeys(false).isEmpty());

        String runbook = Files.readString(
                root.resolve("docs/CONFIG-RELEASE-DEPLOYMENT.md"));
        String compactRunbook = runbook.replaceAll("\\s+", " ");
        assertTrue(runbook.contains("data/private/admin-auth.yml"));
        assertTrue(runbook.contains("restricted filesystem permissions"));
        assertTrue(runbook.contains("SHOTSURVIVAL_REPORT_WEBHOOK"));
        assertTrue(runbook.contains("SHOTSURVIVAL_BUG_WEBHOOK"));
        assertTrue(runbook.contains("Maintenance allowlists"));
        assertTrue(compactRunbook.contains("Do not use `/reload`"));
        assertTrue(runbook.contains("restore the complete backup"));
        assertTrue(runbook.contains("40-file public owner-config package"));
    }

    private static Map<String, ManifestEntry> manifest(Path root)
            throws Exception {
        List<String> lines = Files.readAllLines(
                root.resolve("docs/CONFIG-RELEASE-MANIFEST.tsv"),
                StandardCharsets.UTF_8);
        assertEquals(
                "filename\tsha256\tbytes\tschema-version\tbundled-resource\t"
                        + "module\tlifecycle\towner-managed-protected-roots\t"
                        + "excluded-private-or-runtime-state",
                lines.getFirst());
        Map<String, ManifestEntry> result = new LinkedHashMap<>();
        for (String line : lines.subList(1, lines.size())) {
            String[] fields = line.split("\t", -1);
            assertEquals(9, fields.length, line);
            ManifestEntry entry = new ManifestEntry(
                    fields[0], fields[1], Long.parseLong(fields[2]), fields[3],
                    fields[4], fields[5], fields[6], fields[7], fields[8]);
            assertEquals(null, result.put(entry.filename(), entry),
                    "duplicate manifest entry: " + entry.filename());
        }
        assertEquals(40, result.size());
        return result;
    }

    private static Set<String> fileNames(Path directory) throws Exception {
        try (var files = Files.list(directory)) {
            Set<String> names = new HashSet<>();
            files.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".yml"))
                    .forEach(path -> names.add(path.getFileName().toString()));
            return names;
        }
    }

    private static String strictUtf8(byte[] bytes) throws Exception {
        return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString();
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().withUpperCase().formatHex(
                MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static String firstLines(String raw, int count) {
        return String.join("\n", raw.lines().limit(count).toList());
    }

    private static Path repositoryRoot() {
        Path working = Path.of("").toAbsolutePath().normalize();
        for (Path candidate : List.of(working, working.resolve("..").normalize())) {
            if (Files.isRegularFile(candidate.resolve("docs/CONFIG-DESIGN.md"))) {
                return candidate;
            }
        }
        throw new AssertionError("Repository root is unavailable");
    }

    private record ManifestEntry(
            String filename,
            String sha256,
            long bytes,
            String schemaVersion,
            String bundled,
            String module,
            String lifecycle,
            String protectedRoots,
            String excludedState
    ) {
    }
}
