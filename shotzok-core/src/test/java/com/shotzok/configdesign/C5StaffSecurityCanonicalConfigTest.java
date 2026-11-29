package com.shotzok.configdesign;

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

import com.shotzok.core.ConfigMergePolicy;
import com.shotzok.core.OwnerConfigProfile;
import com.shotzok.core.StaffSecurityConfigValidation;
import com.shotzok.core.StrictYamlConfigLoader;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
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
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class C5StaffSecurityCanonicalConfigTest {
    private static final Map<String, String> NON_SENSITIVE_SOURCES = Map.of(
            "mod-panel.yml",
            "0CAD69C044FF201AC8121491DEBA55B03B560F53ED8315299B705DA08028D596",
            "vanish.yml",
            "F84DDD36D700D636745202605E5841A7D54EF4568C04E80589809F6FA48989F8",
            "afk-rewards.yml",
            "DF3E33C0CDBB6127FF842B3DFE3FB0BE2242BD543D1CC7E990E961767DFF8011");
    private static final String SANITIZED_MAINTENANCE_FIXTURE_SHA256 =
            "250C5B1E2F2EFDFD0929697A525959751602311917182F8E279E23C9F581D30C";
    private static final List<String> ALL = List.of(
            "admin-panel.yml",
            "mod-panel.yml",
            "reports.yml",
            "maintenance.yml",
            "vanish.yml",
            "afk-rewards.yml");
    private static final List<String> PRIVATE_ADMIN_ROOTS = List.of(
            "security.allowed-staff",
            "security.allowed-staff-uuids",
            "security.reset-keys",
            "staff");

    @BeforeAll
    static void bootstrap() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void immutableNonSensitiveSourcesRemainLeafEquivalent() throws Exception {
        for (Map.Entry<String, String> entry : NON_SENSITIVE_SOURCES.entrySet()) {
            String name = entry.getKey();
            byte[] source = source(name);
            assertEquals(entry.getValue(), sha256(source), name);
            YamlConfiguration expected = parse("C5 source " + name, forwardPort(name, source));
            normalizeLore(expected);
            if (name.equals("mod-panel.yml")) {
                canonicalizeStaffInventoryCommands(expected);
                canonicalizeSignModeration(expected);

            }
            if (name.equals("vanish.yml")) {
                expected.set("messages.fake-join", null);
                expected.set("messages.fake-leave", null);
                expected.set("staff-heads.enabled", true);
            }
            YamlConfiguration actual = parse(
                    "C5 canonical " + name,
                    productionTemplate(name));
            if (name.equals("mod-panel.yml")) {
                // Additive helper UI has its own validation and permission tests.
                actual.set("helper-panel", null);
                for (String key : List.of("unmuted", "unmute-unconfirmed", "helper-input-expired")) actual.set("messages." + key, null);
            }
            assertLeafEquivalent(expected, actual, name);
        }

        byte[] maintenanceSource = source("maintenance.yml");
        assertEquals(SANITIZED_MAINTENANCE_FIXTURE_SHA256,
                sha256(maintenanceSource));
        YamlConfiguration expectedMaintenance = parse(
                "C5 sanitized maintenance source",
                forwardPort("maintenance.yml", maintenanceSource));
        assertTrue(expectedMaintenance.getStringList("allowed-players").isEmpty());
        assertTrue(expectedMaintenance.getConfigurationSection(
                "allowed-player-names").getKeys(false).isEmpty());
        YamlConfiguration actualMaintenance = parse(
                "C5 canonical maintenance", productionTemplate("maintenance.yml"));
        assertLeafEquivalent(expectedMaintenance, actualMaintenance,
                "maintenance.yml sanitized public surface");
    }

    /**
     * The standalone /invsee, /ecsee, /ecclear and /invclear commands added
     * their own player-facing copy. Sign moderation adds the other reviewed
     * leaves since the immutable C5 source fixture.
     */
    private static void canonicalizeStaffInventoryCommands(
            YamlConfiguration expected) {
        expected.set("messages.staff-inventory-usage",
                "&cUsage: /%command% <online player>");
        expected.set("messages.ecclear-confirm",
                "&eRun &f/ecclear %player% confirm&e to clear their ender chest.");
        expected.set("messages.ecclear-done",
                "&aCleared &f%player%&a's ender chest.");
        expected.set("messages.invclear-confirm",
                "&eRun &f/invclear %player% confirm&e to clear their inventory.");
        expected.set("messages.invclear-done",
                "&aCleared &f%player%&a's inventory.");
    }

    private static void canonicalizeSignModeration(
            YamlConfiguration expected) {
        expected.set("litebans.mute-reasons", List.of(
                "Death-Threats/Extreme-Hate-Speech",
                "Inappropriate-Content",
                "Prohibited-Reference",
                "Spamming",
                "Advertising"));
        expected.set("sign-moderation.enabled", true);
        expected.set("sign-moderation.bypass-permission",
                "shotzokcore.signmoderation.bypass");
        expected.set("sign-moderation.notify-permission",
                "shotzokcore.signmoderation.notify");
        expected.set("sign-moderation.replacement", "[censored]");
        expected.set("sign-moderation.advertising-allowed-hosts", List.of());
        expected.set("sign-moderation.rules.racism.enabled", true);
        expected.set("sign-moderation.rules.racism.priority", 300);
        expected.set("sign-moderation.rules.racism.detection", "TERMS");
        expected.set("sign-moderation.rules.racism.action", "BAN");
        expected.set("sign-moderation.rules.racism.template", "Racism");
        expected.set("sign-moderation.rules.racism.terms",
                List.of(
                        "nigger", "niggers", "nigga", "niggas",
                        "chink", "chinks", "kike", "kikes",
                        "spic", "spics", "wetback", "wetbacks",
                        "gook", "gooks", "coon", "coons",
                        "beaner", "beaners", "raghead", "ragheads",
                        "paki", "pakis"));
        expected.set("sign-moderation.rules.extreme-hate-speech.enabled", true);
        expected.set("sign-moderation.rules.extreme-hate-speech.priority", 200);
        expected.set("sign-moderation.rules.extreme-hate-speech.detection", "TERMS");
        expected.set("sign-moderation.rules.extreme-hate-speech.action", "MUTE");
        expected.set("sign-moderation.rules.extreme-hate-speech.template",
                "Death-Threats/Extreme-Hate-Speech");
        expected.set("sign-moderation.rules.extreme-hate-speech.terms", List.of(
                "kill yourself", "kys", "heil hitler", "sieg heil",
                "gas the jews"));
        expected.set("sign-moderation.rules.prohibited-references.enabled", true);
        expected.set("sign-moderation.rules.prohibited-references.priority", 175);
        expected.set("sign-moderation.rules.prohibited-references.detection", "TERMS");
        expected.set("sign-moderation.rules.prohibited-references.action", "MUTE");
        expected.set("sign-moderation.rules.prohibited-references.template",
                "Prohibited-Reference");
        expected.set("sign-moderation.rules.prohibited-references.terms", List.of(
                "hitler", "hitlr", "adolf hitler", "nazi", "nazis",
                "epstein", "jeffrey epstein", "diddy", "p diddy",
                "puff daddy", "sean combs"));
        expected.set("sign-moderation.rules.inappropriate-content.enabled", true);
        expected.set("sign-moderation.rules.inappropriate-content.priority", 150);
        expected.set("sign-moderation.rules.inappropriate-content.detection", "TERMS");
        expected.set("sign-moderation.rules.inappropriate-content.action", "MUTE");
        expected.set("sign-moderation.rules.inappropriate-content.template",
                "Inappropriate-Content");
        expected.set("sign-moderation.rules.inappropriate-content.terms",
                List.of(
                        "porn", "porno", "pornography", "sex", "sexual",
                        "cum", "cumming", "fuck", "fucker", "fuckers",
                        "fucking", "rape", "raped", "raping", "rapist",
                        "faggot", "faggots", "tranny", "trannies",
                        "retard", "retards", "retarded", "bitch", "bitches",
                        "bastard", "bastards", "shit", "bullshit",
                        "asshole", "assholes", "whore", "whores",
                        "slut", "sluts"));
        expected.set("sign-moderation.rules.advertising.enabled", true);
        expected.set("sign-moderation.rules.advertising.priority", 100);
        expected.set("sign-moderation.rules.advertising.detection", "ADVERTISING");
        expected.set("sign-moderation.rules.advertising.action", "MUTE");
        expected.set("sign-moderation.rules.advertising.template", "Advertising");
        expected.set("sign-moderation.rules.advertising.terms", List.of());
        expected.set("sign-moderation.messages.player-notice",
                "&cThat text is not allowed on signs.");
        expected.set("sign-moderation.messages.staff-alert",
                "&c[Sign] &f%player% &7triggered &f%rule% &7at &f%world% "
                        + "%x% %y% %z% &8(%incident%)");
        expected.set("sign-moderation.messages.rename-player-notice",
                "&cThat item name is not allowed.");
        expected.set("sign-moderation.messages.rename-staff-alert",
                "&c[Rename] &f%player% &7triggered &f%rule% &7at &f%world% "
                        + "%x% %y% %z% &8(%incident%)");
    }


    @Test
    void publicAdminAndReportsExcludeOnlySyntheticSensitivePaths()
            throws Exception {
        YamlConfiguration legacyAdmin = parse(
                "synthetic legacy admin",
                forwardPort("admin-panel.yml", resource("config-design/c5/synthetic/"
                        + "admin-panel-legacy-synthetic.yml")));
        assertTrue(legacyAdmin.getStringList("security.allowed-staff")
                .getFirst().startsWith("Synthetic"));
        PRIVATE_ADMIN_ROOTS.forEach(path -> legacyAdmin.set(path, null));
        YamlConfiguration publicAdmin = parse(
                "canonical admin", productionTemplate("admin-panel.yml"));
        assertLeafEquivalent(legacyAdmin, publicAdmin, "admin-panel.yml");
        for (String path : PRIVATE_ADMIN_ROOTS) {
            assertFalse(publicAdmin.contains(path), path);
        }

        YamlConfiguration legacyReports = parse(
                "synthetic legacy reports",
                resource("config-design/c5/synthetic/"
                        + "reports-legacy-synthetic.yml"));
        assertTrue(legacyReports.getString("webhooks.report.url", "")
                .contains("example.invalid"));
        legacyReports.set("webhooks.report.url", "");
        legacyReports.set("webhooks.bug.url", "");
        YamlConfiguration publicReports = parse(
                "canonical reports", productionTemplate("reports.yml"));
        assertLeafEquivalent(legacyReports, publicReports, "reports.yml");
        assertEquals("SHOTSURVIVAL_REPORT_WEBHOOK", publicReports.getString(
                "webhooks.report.environment"));
        assertEquals("SHOTSURVIVAL_BUG_WEBHOOK", publicReports.getString(
                "webhooks.bug.environment"));
        assertEquals("", publicReports.getString("webhooks.report.url"));
        assertEquals("", publicReports.getString("webhooks.bug.url"));
    }

    @Test
    void bundledAndProductionOutputsAreIdenticalAndStrictlyValidated()
            throws Exception {
        for (String name : ALL) {
            byte[] bundled = resource(name);
            byte[] production = productionTemplate(name);
            assertArrayEquals(bundled, production, name);
            assertTrue(new String(production, StandardCharsets.UTF_8)
                    .startsWith("# ============================================================\n"
                            + "# SHOTZOKCORE - "), name);
            YamlConfiguration config = parse("C5 " + name, production);
            switch (name) {
                case "admin-panel.yml" ->
                        StaffSecurityConfigValidation.adminPanel(config);
                case "mod-panel.yml" ->
                        StaffSecurityConfigValidation.modPanel(config);
                case "reports.yml" ->
                        StaffSecurityConfigValidation.reports(config);
                case "maintenance.yml" ->
                        StaffSecurityConfigValidation.maintenance(config);
                case "vanish.yml" ->
                        StaffSecurityConfigValidation.vanish(config);
                case "afk-rewards.yml" ->
                        StaffSecurityConfigValidation.afkRewards(config);
                default -> throw new AssertionError(name);
            }
        }
    }

    @Test
    void productionAuthorityRepresentativeValuesRemainExact()
            throws Exception {
        YamlConfiguration admin = parse(
                "admin", productionTemplate("admin-panel.yml"));
        assertEquals(1440, admin.getInt("security.remember-minutes"));
        assertEquals(19, admin.getInt("menus.main.free-keys.slot"));
        assertTrue(admin.getBoolean("menus.broadcasts.custom.enabled"));
        assertEquals("TRIPWIRE_HOOK", admin.getString(
                "menus.snapshot.progression.material"));
        assertFalse(admin.contains("menus.actions.levels"));
        assertFalse(admin.contains("menus.level-actions"));

        YamlConfiguration reports = parse(
                "reports", productionTemplate("reports.yml"));
        assertEquals(0.0D, reports.getDouble(
                "sounds.staff-notification.volume"));
        assertEquals(List.of("cheating", "chat", "inappropriate", "other"),
                List.copyOf(reports.getConfigurationSection(
                        "categories.report").getKeys(false)));
        assertEquals(List.of(
                "command", "menu", "teleport", "rewards", "challenges", "other"),
                List.copyOf(reports.getConfigurationSection(
                        "categories.bug").getKeys(false)));

        YamlConfiguration maintenance = parse(
                "maintenance", productionTemplate("maintenance.yml"));
        assertTrue(maintenance.getStringList("allowed-players").isEmpty());
        assertTrue(maintenance.getConfigurationSection(
                "allowed-player-names").getKeys(false).isEmpty());
        assertEquals("", maintenance.getString("messages.enabled"));
        assertEquals("", maintenance.getString("messages.disabled"));

        YamlConfiguration alt = parse(
                "alt manager", productionTemplate("afk-rewards.yml"));
        assertEquals(List.of("big", "small1", "small2", "small3", "volc"),
                List.copyOf(alt.getConfigurationSection("areas").getKeys(false)));

        YamlConfiguration vanish = parse(
                "vanish", productionTemplate("vanish.yml"));
        assertFalse(vanish.contains("messages.fake-join"));
        assertFalse(vanish.contains("messages.fake-leave"));
    }

    @Test
    void malformedGuiSoundMessageNumericAndDuplicateCandidatesFailClosed()
            throws Exception {
        YamlConfiguration admin = parse(
                "invalid admin", productionTemplate("admin-panel.yml"));
        admin.set("menus.main.player-search.slot", 27);
        assertThrows(IOException.class,
                () -> StaffSecurityConfigValidation.adminPanel(admin));

        YamlConfiguration mod = parse(
                "invalid mod", productionTemplate("mod-panel.yml"));
        mod.set("menus.actions.kick.material", "NOT_A_MATERIAL");
        YamlConfiguration invalidModMaterial = mod;
        assertThrows(IOException.class,
                () -> StaffSecurityConfigValidation.modPanel(invalidModMaterial));

        mod = parse("invalid sign template", productionTemplate("mod-panel.yml"));
        mod.set("sign-moderation.rules.racism.template", "Racism; stop");
        YamlConfiguration invalidSignTemplate = mod;
        assertThrows(IOException.class,
                () -> StaffSecurityConfigValidation.modPanel(invalidSignTemplate));

        mod = parse("duplicate sign priority", productionTemplate("mod-panel.yml"));
        mod.set("sign-moderation.rules.advertising.priority", 300);
        YamlConfiguration duplicateSignPriority = mod;
        assertThrows(IOException.class,
                () -> StaffSecurityConfigValidation.modPanel(duplicateSignPriority));

        YamlConfiguration reports = parse(
                "invalid reports", productionTemplate("reports.yml"));
        reports.set("sounds.submitted.sound", "NOT_A_SOUND");
        YamlConfiguration invalidSound = reports;
        assertThrows(IOException.class,
                () -> StaffSecurityConfigValidation.reports(invalidSound));

        reports = parse(
                "invalid report message", productionTemplate("reports.yml"));
        reports.set("messages.submitted", Map.of(
                "text", "&aSaved", "delivery", "TITLE"));
        YamlConfiguration invalidMessage = reports;
        assertThrows(IOException.class,
                () -> StaffSecurityConfigValidation.reports(invalidMessage));

        YamlConfiguration vanish = parse(
                "invalid vanish", productionTemplate("vanish.yml"));
        vanish.set("sounds.enabled.pitch", Double.NaN);
        assertThrows(IOException.class,
                () -> StaffSecurityConfigValidation.vanish(vanish));

        YamlConfiguration heads = parse("invalid staff heads", productionTemplate("vanish.yml"));
        heads.set("staff-heads.enabled", "yes");
        assertThrows(IOException.class, () -> StaffSecurityConfigValidation.vanish(heads));
        heads.set("staff-heads", "broken");
        assertThrows(IOException.class, () -> StaffSecurityConfigValidation.vanish(heads));
        heads.set("staff-heads", null);
        StaffSecurityConfigValidation.vanish(heads); // Older live files use the enabled fallback.

        YamlConfiguration alt = parse(
                "invalid alt", productionTemplate("afk-rewards.yml"));
        alt.set("rewards.interval-seconds", 0);
        assertThrows(IOException.class,
                () -> StaffSecurityConfigValidation.afkRewards(alt));

        String duplicate = new String(
                productionTemplate("maintenance.yml"), StandardCharsets.UTF_8)
                + "\nenabled: true\n";
        assertThrows(IOException.class,
                () -> StrictYamlConfigLoader.parse(
                        "duplicate maintenance", duplicate));
    }

    @Test
    void ownerDeletionBoundariesMatchReviewedProfiles() {
        assertProtected(OwnerConfigProfile.ADMIN_PANEL, "menus", "menus.owner-removed");
        assertProtected(OwnerConfigProfile.MOD_PANEL,
                "litebans.ban-reasons", "litebans.ban-reasons.owner-removed");
        assertProtected(OwnerConfigProfile.MOD_PANEL,
                "sign-moderation", "sign-moderation.rules.owner-removed");
        assertProtected(OwnerConfigProfile.REPORTS,
                "categories.report", "categories.report.owner-removed");
        assertProtected(OwnerConfigProfile.MAINTENANCE,
                "allowed-players", "allowed-players.owner-removed");
        assertProtected(OwnerConfigProfile.VANISH,
                "menu", "menu.owner-removed");
        assertProtected(OwnerConfigProfile.AFK_REWARDS,
                "areas", "areas.owner-removed");
    }

    @Test
    void documentedC5ProtectionExactlyMatchesReviewedProfiles()
            throws Exception {
        String docs = Files.readString(configDesignDocument(), StandardCharsets.UTF_8);
        for (OwnerConfigProfile profile : List.of(
                OwnerConfigProfile.ADMIN_PANEL,
                OwnerConfigProfile.MOD_PANEL,
                OwnerConfigProfile.REPORTS,
                OwnerConfigProfile.MAINTENANCE,
                OwnerConfigProfile.VANISH,
                OwnerConfigProfile.AFK_REWARDS)) {
            assertEquals(
                    new LinkedHashSet<>(profile.ownerManagedSections()),
                    documentedRoots(docs, profile.resourceName()),
                    profile.resourceName());
        }
    }

    @Test
    void removedOptionalOwnerFieldsRemainValidButIncompleteAreasFailClosed()
            throws Exception {
        YamlConfiguration alt = parse(
                "owner-deleted alt fields", productionTemplate("afk-rewards.yml"));
        alt.set("rewards.rank-permissions", null);
        StaffSecurityConfigValidation.afkRewards(alt);

        alt = parse("incomplete area", productionTemplate("afk-rewards.yml"));
        alt.set("areas.big.min.x", null);
        YamlConfiguration incompleteArea = alt;
        assertThrows(IOException.class,
                () -> StaffSecurityConfigValidation.afkRewards(incompleteArea));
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

    private static byte[] source(String name) throws Exception {
        return resource("config-design/c5/source/" + name + ".gz");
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
