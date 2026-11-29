package com.shotzok.configdesign;

import static com.shotzok.configdesign.C1ConfigTestSupport.leaves;
import static com.shotzok.configdesign.C1ConfigTestSupport.parse;
import static com.shotzok.configdesign.C1ConfigTestSupport.productionTemplate;
import static com.shotzok.configdesign.C1ConfigTestSupport.resource;
import static com.shotzok.configdesign.C1ConfigTestSupport.sha256;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.advancementxp.config.AdvancementKeyRewards;
import com.shotzok.challenges.ChallengeConfigPresentation;
import com.shotzok.core.ConfigMergePolicy;
import com.shotzok.core.OwnerConfigProfile;
import com.shotzok.core.StrictYamlConfigLoader;
import com.shotzok.core.message.ConfiguredMessageAdapter;
import com.shotzok.core.message.MessageDelivery;
import com.shotzok.core.sound.ConfiguredSoundAdapter;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class C3ProgressionCanonicalConfigTest {
    private static final Map<String, String> SOURCES = Map.of(
            "advancement-keys.yml",
            "EB760C7BCEED3C034B484E2BFCB7054B4A49D135C121025A30841D76F5F8F2FC",
            "advancement-xp.yml",
            "D1F97F95C37AB9D99E42671915C98BF847D6D0B1E2CC6E25D20968BE6CB54EBC",
            "advancement-xp-messages.yml",
            "39BC820235920A9F79D633D365B6A71DA61F5BD4B232A01276DA4019CA4E1B03",
            "challenges.yml",
            "56839E8BF0D7D9BF52F7425E8BB9670995F4B6196FCB63787D4E3136CDC7540F",
            "kill-rewards.yml",
            "B00907230803EE98E4110FE8BED5626DBDC2E100118F7A849B69F96B1AD08DA2");
    private static final Set<String> BUNDLED = Set.of(
            "advancement-xp.yml",
            "advancement-xp-messages.yml",
            "challenges.yml",
            "kill-rewards.yml");

    @BeforeAll
    static void bootstrap() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void immutableSourcesAndCanonicalOutputsAreExact() throws Exception {
        for (Map.Entry<String, String> entry : SOURCES.entrySet()) {
            String name = entry.getKey();
            byte[] source = source(name);
            byte[] production = productionTemplate(name);
            assertEquals(entry.getValue(), sha256(source), name);
            assertTrue(new String(production, StandardCharsets.UTF_8)
                    .startsWith("# ============================================================\n"
                            + "# SHOTZOKCORE - "), name);
            if (BUNDLED.contains(name)) {
                assertArrayEquals(resource(name), production, name);
            }

            YamlConfiguration expected = parse("C3 source " + name, source);
            YamlConfiguration canonical = parse(
                    "C3 canonical " + name,
                    production);
            normalizeExpected(name, expected);
            assertEquals(leaves(expected), leaves(canonical), name);
        }
        // Since 2.0.0 the reviewed active table is bundled for fresh installs
        // (an existing table or a live legacy XP table still wins), and the
        // bundled copy is byte-identical to the production one.
        try (var bundled = getClass().getClassLoader().getResourceAsStream("advancement-keys.yml")) {
            assertNotNull(bundled);
            assertArrayEquals(productionTemplate("advancement-keys.yml"), bundled.readAllBytes());
        }
    }

    @Test
    void activeAdvancementTableAndPreservedLegacyAuthorityRemainExact()
            throws Exception {
        YamlConfiguration source = parse(
                "C3 active source",
                source("advancement-keys.yml"));
        YamlConfiguration canonical = parse(
                "C3 active canonical",
                productionTemplate("advancement-keys.yml"));
        assertEquals(
                new LinkedHashSet<>(source.getConfigurationSection(
                        "advancement-keys.rewards").getKeys(false)),
                new LinkedHashSet<>(canonical.getConfigurationSection(
                        "advancement-keys.rewards").getKeys(false)));
        assertEquals(
                subtree(source, "advancement-keys.rewards"),
                subtree(canonical, "advancement-keys.rewards"));
        assertEquals(
                source.getStringList("settings.ignore-advancements"),
                canonical.getStringList("settings.ignore-advancements"));
        assertEquals(
                source.getInt("settings.default-advancement-keys"),
                canonical.getInt("settings.default-advancement-keys"));

        AdvancementKeyRewards active = AdvancementKeyRewards.fromActive(
                canonical);
        assertEquals(2, active.keysFor("minecraft:story/mine_stone"));
        assertEquals(60, active.keysFor("minecraft:nether/all_effects"));
        assertTrue(active.isIgnored("minecraft:recipes/example"));
        assertEquals(
                MessageDelivery.ACTION_BAR,
                active.rewardMessage().delivery());

        YamlConfiguration legacy = parse(
                "C3 legacy XP",
                productionTemplate("advancement-xp.yml"));
        assertEquals(25, legacy.getInt("settings.default-advancement-xp"));
        assertTrue(legacy.contains("level-rewards"));
        assertTrue(legacy.contains("rebirth"));
    }

    @Test
    void challengeDefinitionsAndKillRewardRulesRemainExact() throws Exception {
        YamlConfiguration sourceChallenges = parse(
                "C3 challenge source",
                source("challenges.yml"));
        YamlConfiguration challenges = parse(
                "C3 challenges",
                productionTemplate("challenges.yml"));
        assertEquals(
                subtree(sourceChallenges, "definitions"),
                subtree(challenges, "definitions"));
        assertEquals(19, definitionCount(challenges));
        assertEquals(
                "100000.00",
                challenges.getString(
                        "definitions.farming.sea-pickles.target-money"));
        assertEquals(
                List.of("SEA_PICKLE"),
                challenges.getStringList(
                        "definitions.farming.sea-pickles.sell-materials"));

        YamlConfiguration sourceKill = parse(
                "C3 kill source",
                source("kill-rewards.yml"));
        YamlConfiguration kill = parse(
                "C3 kill canonical",
                productionTemplate("kill-rewards.yml"));
        assertEquals(
                subtree(sourceKill, "rewards"),
                subtree(kill, "rewards"));
        assertEquals(
                subtree(sourceKill, "anti-farming"),
                subtree(kill, "anti-farming"));
        assertEquals(1, kill.getInt("anti-farming.max-rewards-per-victim"));
        assertEquals(10.0D, kill.getDouble("rewards.default-amount"));
        assertEquals(20.0D, kill.getDouble("rewards.rank-amount"));
    }

    @Test
    void approvedAdminDeniedCorrectionIsTheOnlyBehaviorLeafChange()
            throws Exception {
        YamlConfiguration source = parse(
                "C3 challenge source",
                source("challenges.yml"));
        YamlConfiguration canonical = parse(
                "C3 challenge canonical",
                productionTemplate("challenges.yml"));
        normalizeLore(source);
        canonicalizeMessages(source, "CHAT", Set.of("prefix"));

        Map<String, Object> before = leaves(source);
        Map<String, Object> after = leaves(canonical);
        assertEquals("ENTITIY_VILLAGER_NO",
                before.get("sounds.admin-denied.sound"));
        assertEquals("ENTITY_VILLAGER_NO",
                after.get("sounds.admin-denied.sound"));
        source.set(
                "sounds.admin-denied.sound",
                "ENTITY_VILLAGER_NO");
        assertEquals(leaves(source), after);
        assertEquals(
                "ENTITY_VILLAGER_NO",
                ConfiguredSoundAdapter.read(
                        canonical,
                        "sounds.admin-denied").sound().toString());
    }

    @Test
    void invalidCanonicalCandidatesFailClosed() throws Exception {
        YamlConfiguration active = parse(
                "C3 invalid active",
                productionTemplate("advancement-keys.yml"));
        active.set("messages.advancement-reward.delivery", "TITLE");
        assertThrows(IOException.class,
                () -> AdvancementKeyRewards.fromActive(active));

        YamlConfiguration challenges = parse(
                "C3 invalid challenge sound",
                productionTemplate("challenges.yml"));
        challenges.set("sounds.admin-denied.sound", "NOT_A_SOUND");
        YamlConfiguration invalidSound = challenges;
        assertThrows(IOException.class,
                () -> ChallengeConfigPresentation.validate(invalidSound));

        challenges = parse(
                "C3 invalid challenge material",
                productionTemplate("challenges.yml"));
        challenges.set("gui.back-item.material", "NOT_A_MATERIAL");
        YamlConfiguration invalidMaterial = challenges;
        assertThrows(IOException.class,
                () -> ChallengeConfigPresentation.validate(invalidMaterial));

        challenges = parse(
                "C3 invalid challenge slot",
                productionTemplate("challenges.yml"));
        challenges.set("gui.back-slot", 27);
        YamlConfiguration invalidSlot = challenges;
        assertThrows(IOException.class,
                () -> ChallengeConfigPresentation.validate(invalidSlot));

        String duplicate = new String(
                productionTemplate("challenges.yml"),
                StandardCharsets.UTF_8) + "\nenabled: false\n";
        assertThrows(IOException.class,
                () -> StrictYamlConfigLoader.parse(
                        "C3 duplicate challenge",
                        duplicate));
    }

    @Test
    void blankMessagesLorePlaceholdersAndOwnerDeletionKeepTheirContract()
            throws Exception {
        YamlConfiguration challenge = parse(
                "C3 challenge blank values",
                productionTemplate("challenges.yml"));
        assertFalse(ConfiguredMessageAdapter.read(
                challenge,
                "messages.prefix",
                MessageDelivery.CHAT).sendsPacket());
        assertEquals(List.of(),
                challenge.getStringList("gui.back-item.lore"));
        assertEquals(List.of(""),
                List.of(challenge.getStringList("gui.challenge-lore").get(3)));
        assertEquals(
                "&#FF0000⚑ &f%challenge%&7: &#FF0000%progress%/%target%",
                challenge.getString("pinning.line"));

        assertFalse(ConfigMergePolicy.mayRestoreMissingChild(
                "definitions",
                "definitions.farming.owner-removed",
                OwnerConfigProfile.CHALLENGES.ownerManagedSections()));
        assertFalse(ConfigMergePolicy.mayRestoreMissingChild(
                "rewards.rank-permissions",
                "rewards.rank-permissions.owner-removed",
                OwnerConfigProfile.KILL_REWARDS.ownerManagedSections()));
    }

    @Test
    void unicodeLfCrlfAndRepeatedStrictReadsAreStable(@TempDir Path temporary)
            throws Exception {
        for (String name : SOURCES.keySet()) {
            String lf = new String(
                    productionTemplate(name),
                    StandardCharsets.UTF_8).replace("\r\n", "\n");
            String crlf = lf.replace("\n", "\r\n");
            assertEquals(
                    StrictYamlConfigLoader.parse(name + " LF", lf)
                            .yaml().saveToString(),
                    StrictYamlConfigLoader.parse(name + " CRLF", crlf)
                            .yaml().saveToString(),
                    name);

            Path copy = temporary.resolve(name);
            byte[] canonical = productionTemplate(name);
            Files.write(copy, canonical);
            StrictYamlConfigLoader.load(copy);
            StrictYamlConfigLoader.load(copy);
            assertArrayEquals(canonical, Files.readAllBytes(copy), name);
        }
        String challenges = new String(
                productionTemplate("challenges.yml"),
                StandardCharsets.UTF_8);
        assertTrue(challenges.contains("ᴄʜᴀʟʟᴇɴɢᴇꜱ"));
        assertTrue(challenges.contains("⚑"));
        String advancement = new String(
                productionTemplate("advancement-xp.yml"),
                StandardCharsets.UTF_8);
        assertTrue(advancement.contains("ʟᴇᴠᴇʟꜱ"));
    }

    private static byte[] source(String name) throws Exception {
        return resource("config-design/c3/source/" + name + ".gz");
    }

    private static void normalizeExpected(
            String name,
            YamlConfiguration source
    ) {
        if (name.equals("advancement-keys.yml")) {
            canonicalizeMessages(source, "ACTION_BAR", Set.of());
        } else if (name.equals("challenges.yml")) {
            normalizeLore(source);
            canonicalizeMessages(source, "CHAT", Set.of("prefix"));
            source.set(
                    "sounds.admin-denied.sound",
                    "ENTITY_VILLAGER_NO");
        } else if (name.equals("kill-rewards.yml")) {
            canonicalizeMessages(
                    source,
                    source.getBoolean("messages.use-actionbar")
                            ? "ACTION_BAR"
                            : "CHAT",
                    Set.of("use-actionbar"));
        }
    }

    private static void canonicalizeMessages(
            YamlConfiguration source,
            String delivery,
            Set<String> controls
    ) {
        ConfigurationSection messages =
                source.getConfigurationSection("messages");
        for (String key : List.copyOf(messages.getKeys(false))) {
            if (controls.contains(key)) {
                continue;
            }
            String text = source.getString("messages." + key, "");
            source.set("messages." + key, null);
            source.set("messages." + key + ".text", text);
            source.set("messages." + key + ".delivery", delivery);
        }
    }

    private static void normalizeLore(YamlConfiguration source) {
        for (String path : List.copyOf(source.getKeys(true))) {
            if (!path.endsWith(".lore")
                    || !(source.get(path) instanceof List<?> raw)) {
                continue;
            }
            source.set(path, raw.stream()
                    .filter(String.class::isInstance)
                    .map(String.class::cast)
                    .toList());
        }
    }

    private static Map<String, Object> subtree(
            YamlConfiguration yaml,
            String root
    ) {
        java.util.LinkedHashMap<String, Object> result =
                new java.util.LinkedHashMap<>();
        String prefix = root + ".";
        for (Map.Entry<String, Object> entry : leaves(yaml).entrySet()) {
            if (entry.getKey().startsWith(prefix)) {
                result.put(entry.getKey(), entry.getValue());
            }
        }
        return result;
    }

    private static int definitionCount(YamlConfiguration yaml) {
        return List.of(
                        "definitions.farming",
                        "definitions.mobs",
                        "definitions.mining").stream()
                .map(yaml::getConfigurationSection)
                .mapToInt(section -> section == null
                        ? 0
                        : section.getKeys(false).size())
                .sum();
    }
}
