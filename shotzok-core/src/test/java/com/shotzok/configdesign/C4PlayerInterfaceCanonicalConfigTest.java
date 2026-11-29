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

import com.shotzok.advancementxp.LeaderboardConfigValidation;
import com.shotzok.core.ConfigMergePolicy;
import com.shotzok.core.OwnerConfigProfile;
import com.shotzok.core.PlayerInterfaceConfigValidation;
import com.shotzok.core.StrictYamlConfigLoader;
import com.shotzok.core.text.ConfigText;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class C4PlayerInterfaceCanonicalConfigTest {
    private static final Map<String, String> SOURCES = Map.of(
            "settings.yml",
            "446E665EFAA1A513169C80B93CD93036BD9A36BEF21C3EE1E5D45BBC2C23103A",
            "leaderboards.yml",
            "9E9F5E78680785F15FD8BB1EC138644BBB39076AC784AAEC92E9630BCB19D368",
            "profile.yml",
            "B5082F77FF6DB43A6479240F2CF4BD3CB14784C86C0CE069D60926EDCC600076",
            "ranks.yml",
            "E926F12328A3474975764BF55FBA2F751825AE1DCE28F753C17328DCAC9B63BA",
            "guide.yml",
            "E45E5AB81B9712FB4BF971EE74B0A8AA8A1DEE7BC89EB0B14C4F28F3AE7087BC",
            "rules.yml",
            "4B58B316351CFE6D9309E1AA43D6D1744A419EAA8E701EBC82554364DA965D22");

    @BeforeAll
    static void bootstrap() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void immutableSourcesAndCanonicalOutputsAreLeafEquivalent()
            throws Exception {
        for (Map.Entry<String, String> entry : SOURCES.entrySet()) {
            String name = entry.getKey();
            byte[] source = source(name);
            byte[] bundled = resource(name);
            byte[] production = productionTemplate(name);
            assertEquals(entry.getValue(), sha256(source), name);
            assertArrayEquals(bundled, production, name);
            assertTrue(new String(production, StandardCharsets.UTF_8)
                    .startsWith("# ============================================================\n"
                            + "# SHOTZOKCORE - "), name);

            YamlConfiguration expected = parse("C4 source " + name, forwardPort(name, source));
            normalizeNoLore(expected);
            YamlConfiguration canonical = parse(
                    "C4 canonical " + name, production);
            if (name.equals("settings.yml")) {
                canonicalizePostC4Settings(expected);
            }
            if (name.equals("guide.yml")) {
                canonicalizeChallengeRewardLore(expected);
            }
            if (name.equals("ranks.yml")) {
                canonicalizeRankCheck(expected);
            }
            assertLeafEquivalent(expected, canonical, name);
        }
    }

    @Test
    void settingsCategoriesLabelsDefaultsAndScoreboardRemainExact()
            throws Exception {
        YamlConfiguration source = parse("C4 settings source", forwardPort("settings.yml", source(
                "settings.yml")));
        YamlConfiguration canonical = parse("C4 settings", productionTemplate(
                "settings.yml"));
        canonicalizePostC4Settings(source);
        assertLeafEquivalent(source, canonical, "settings.yml");
        assertEquals(List.of(
                "economy", "scoreboard", "chat", "notifications",
                "visuals", "general", "tpa"),
                List.copyOf(canonical.getConfigurationSection(
                        "settings-categories").getKeys(false)));
        assertEquals(List.of(
                "receive-payments", "payment-chat-messages", "sell-cash-payout",
                "auction-purchase-confirmation",
                "auction-sounds", "auction-sold-notifications", "shop-funding", "auction-funding"),
                canonical.getStringList(
                        "settings-categories.economy.settings"));
        assertEquals(List.of(
                "scoreboard", "scoreboard-money", "scoreboard-keys",
                "scoreboard-kills", "scoreboard-deaths",
                "scoreboard-playtime", "scoreboard-ping"),
                canonical.getStringList(
                        "settings-categories.scoreboard.settings"));
        assertFalse(canonical.contains("settings.scoreboard-level"));
        assertFalse(canonical.contains("settings.scoreboard-rebirth"));
        assertFalse(canonical.contains("settings.join-leave-messages"));
        assertFalse(canonical.contains("defaults.scoreboard-level"));
        assertFalse(canonical.contains("defaults.scoreboard-rebirth"));
        assertFalse(canonical.contains("defaults.join-leave-messages"));
        for (String category : canonical.getConfigurationSection(
                "settings-categories").getKeys(false)) {
            for (String setting : canonical.getStringList(
                    "settings-categories." + category + ".settings")) {
                assertFalse(canonical.getString(
                        "settings." + setting + ".label", "").isBlank(),
                        setting);
            }
        }
        assertEquals(260, canonical.getInt("dialog.button-width"));
        assertEquals("rtp", canonical.getString("main-menu.buttons.rtp.command"));
        assertEquals(28, canonical.getInt("main-menu.buttons.rtp.slot"));
    }

    @Test
    void leaderboardMetricsSlotsAndSixRowLayoutRemainExact()
            throws Exception {
        YamlConfiguration source = parse("C4 leaderboard source", source(
                "leaderboards.yml"));
        YamlConfiguration canonical = parse(
                "C4 leaderboards", productionTemplate("leaderboards.yml"));
        normalizeNoLore(source);
        assertLeafEquivalent(source, canonical, "leaderboards.yml");
        ConfigurationSection entries = canonical.getConfigurationSection(
                "leaderboards-menu.entries");
        assertEquals(new LinkedHashSet<>(List.of(
                "levels", "keys", "playtime", "deaths", "mob_kills",
                "kills", "money")),
                new LinkedHashSet<>(entries.getKeys(false)));
        assertFalse(canonical.getBoolean(
                "leaderboards-menu.entries.levels.enabled"));
        assertEquals(54, canonical.getInt("top-gui.size"));
        assertEquals(45, canonical.getIntegerList("top-gui.slots").size());
        assertEquals(45, canonical.getInt("top-gui.previous-slot"));
        assertEquals(49, canonical.getInt("top-gui.own-slot"));
        assertEquals(53, canonical.getInt("top-gui.next-slot"));
        assertTrue(canonical.getStringList(
                "top-gui.generic-player-item.lore").stream()
                .anyMatch(line -> line.contains("%value%")));
        LeaderboardConfigValidation.validate(canonical);
    }

    @Test
    void profileRanksGuideAndRulesAuthorityRemainsExact()
            throws Exception {
        YamlConfiguration profile = parse(
                "C4 profile", productionTemplate("profile.yml"));
        assertEquals(12, profile.getInt("gui.slots.money"));
        assertEquals(13, profile.getInt("gui.slots.keys"));
        assertEquals("Keys", profile.getString("keys.currency"));
        assertTrue(profile.getStringList("gui.items.stats.lore")
                .contains("&7Player Kills: &6%player_kills%"));

        YamlConfiguration ranks = parse(
                "C4 ranks", productionTemplate("ranks.yml"));
        assertEquals(12, ranks.getInt("menu.ranks.survival-plus.slot"));
        assertEquals(14, ranks.getInt("menu.ranks.creator.slot"));
        assertEquals("&fMain Requrements", ranks.getString(
                "creator-menu.items.requirements.name"));
        assertEquals("shotzokcore.ranks.check", ranks.getString(
                "check-rank.permission"));
        assertEquals(2, ranks.getInt("check-rank.time-format.maximum-parts"));

        YamlConfiguration guide = parse(
                "C4 guide", productionTemplate("guide.yml"));
        assertEquals(60, guide.getInt("first-join.duration-seconds"));
        assertEquals(40, guide.getInt("first-join.repeat-interval-ticks"));
        assertEquals("&aHey! Read through /guide to get started!",
                guide.getString("first-join.actionbar"));

        YamlConfiguration rules = parse(
                "C4 rules", productionTemplate("rules.yml"));
        assertEquals(List.of(11, 13, 15),
                rules.getIntegerList("gui.category-slots"));
        assertEquals(18, rules.getInt("gui.back-slot"));
        assertEquals("chat rules", rules.getMapList("categories")
                .get(2).get("id"));

        PlayerInterfaceConfigValidation.profile(profile);
        PlayerInterfaceConfigValidation.ranks(ranks);
        PlayerInterfaceConfigValidation.guide(guide);
        PlayerInterfaceConfigValidation.rules(rules);
    }

    @Test
    void malformedGuiSoundMessageAndNumericCandidatesFailClosed()
            throws Exception {
        YamlConfiguration leaderboards = parse(
                "invalid leaderboards", productionTemplate("leaderboards.yml"));
        leaderboards.set("leaderboards-menu.entries.money.material", "NOT_A_MATERIAL");
        YamlConfiguration invalidMaterial = leaderboards;
        assertThrows(IOException.class,
                () -> LeaderboardConfigValidation.validate(invalidMaterial));

        leaderboards = parse(
                "invalid leaderboard slot", productionTemplate("leaderboards.yml"));
        leaderboards.set("top-gui.next-slot", 54);
        YamlConfiguration invalidSlot = leaderboards;
        assertThrows(IOException.class,
                () -> LeaderboardConfigValidation.validate(invalidSlot));

        leaderboards = parse(
                "invalid leaderboard sound", productionTemplate("leaderboards.yml"));
        leaderboards.set("top-gui.sounds.page-change.sound", "NOT_A_SOUND");
        YamlConfiguration invalidSound = leaderboards;
        assertThrows(IOException.class,
                () -> LeaderboardConfigValidation.validate(invalidSound));

        YamlConfiguration profile = parse(
                "invalid profile", productionTemplate("profile.yml"));
        profile.set("gui.items.money.material", "NOT_A_MATERIAL");
        YamlConfiguration invalidProfile = profile;
        assertThrows(IOException.class,
                () -> PlayerInterfaceConfigValidation.profile(invalidProfile));

        YamlConfiguration ranks = parse(
                "invalid ranks", productionTemplate("ranks.yml"));
        ranks.set("menu.ranks.creator.slot", 27);
        assertThrows(IOException.class,
                () -> PlayerInterfaceConfigValidation.ranks(ranks));

        YamlConfiguration guide = parse(
                "invalid guide", productionTemplate("guide.yml"));
        guide.set("first-join.duration-seconds", 0);
        assertThrows(IOException.class,
                () -> PlayerInterfaceConfigValidation.guide(guide));

        YamlConfiguration rules = parse(
                "invalid rules", productionTemplate("rules.yml"));
        List<Map<?, ?>> categories = new java.util.ArrayList<>(
                rules.getMapList("categories"));
        Map<String, Object> first = new LinkedHashMap<>();
        categories.getFirst().forEach((key, value) -> first.put(
                String.valueOf(key), value));
        first.put("material", "NOT_A_MATERIAL");
        categories.set(0, first);
        rules.set("categories", categories);
        assertThrows(IOException.class,
                () -> PlayerInterfaceConfigValidation.rules(rules));

        profile = parse("invalid message", productionTemplate("profile.yml"));
        profile.set("messages.no-permission", Map.of(
                "text", "&cNo", "delivery", "TITLE"));
        YamlConfiguration invalidMessage = profile;
        assertThrows(IOException.class,
                () -> PlayerInterfaceConfigValidation.profile(invalidMessage));

        String duplicate = new String(
                productionTemplate("settings.yml"), StandardCharsets.UTF_8)
                + "\ndefaults:\n  public-chat: false\n";
        assertThrows(IOException.class,
                () -> StrictYamlConfigLoader.parse("duplicate settings", duplicate));
    }

    @Test
    void ownerDeletionAndLiteralPlaceholderContractsRemainEnforced()
            throws Exception {
        assertFalse(ConfigMergePolicy.mayRestoreMissingChild(
                "gui.items", "gui.items.owner-removed",
                OwnerConfigProfile.PROFILE.ownerManagedSections()));
        assertFalse(ConfigMergePolicy.mayRestoreMissingChild(
                "menu.ranks", "menu.ranks.owner-removed",
                OwnerConfigProfile.RANKS.ownerManagedSections()));
        assertFalse(ConfigMergePolicy.mayRestoreMissingChild(
                "check-rank", "check-rank.display-names.owner-removed",
                OwnerConfigProfile.RANKS.ownerManagedSections()));
        assertFalse(ConfigMergePolicy.mayRestoreMissingChild(
                "menu.buttons", "menu.buttons.owner-removed",
                OwnerConfigProfile.GUIDE.ownerManagedSections()));
        assertFalse(ConfigMergePolicy.mayRestoreMissingChild(
                "categories", "categories.owner-removed",
                OwnerConfigProfile.RULES.ownerManagedSections()));

        YamlConfiguration noBoards = parse(
                "removed leaderboards", productionTemplate("leaderboards.yml"));
        noBoards.set("leaderboards-menu.entries", null);
        LeaderboardConfigValidation.validate(noBoards);
        assertFalse(noBoards.contains("leaderboards-menu.entries"));

        String plain = PlainTextComponentSerializer.plainText().serialize(
                ConfigText.parse(
                        "&aPlayer: &f%player%",
                        Map.of("player", "<red>&cInjected")));
        assertEquals("Player: <red>&cInjected", plain);
    }

    @Test
    void unicodeLineEndingsAndRepeatedStrictReadsAreStable(
            @TempDir Path temporary
    ) throws Exception {
        for (String name : SOURCES.keySet()) {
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
        String settings = new String(
                productionTemplate("settings.yml"), StandardCharsets.UTF_8);
        assertTrue(settings.contains("\uA731\u1D07\u1D1B\u1D1B\u026A\u0274\u0262\uA731"));
        assertTrue(settings.contains("\u2605"));
        assertTrue(settings.contains("\u26A1"));
        String guide = new String(
                productionTemplate("guide.yml"), StandardCharsets.UTF_8);
        assertTrue(guide.contains(
                "\u1D1B\u1D07\u029F\u1D07\u1D18\u1D0F\u0280\u1D1B "
                        + "\u0280\u1D07\u01EB\u1D1C\u1D07\uA731\u1D1B\uA731"));
    }

    private static byte[] source(String name) throws Exception {
        return resource("config-design/c4/source/" + name + ".gz");
    }

    private static void normalizeNoLore(YamlConfiguration source) {
        for (String path : List.copyOf(source.getKeys(true))) {
            if (!path.endsWith("lore")
                    || !(source.get(path) instanceof List<?> raw)) {
                continue;
            }
            source.set(path, raw.stream()
                    .filter(String.class::isInstance)
                    .map(String.class::cast)
                    .filter(line -> !line.isEmpty())
                    .toList());
        }
    }

    /**
     * The guide button advertised XP and levelling, but the Level/Rebirth
     * product is retired and Challenges pay Keys. This is the one reviewed leaf
     * change to guide.yml since the C4 source fixture.
     */
    private static void canonicalizeChallengeRewardLore(
            YamlConfiguration expected) {
        expected.set("menu.buttons.challenges.lore", List.of(
                "&7View the server challenges",
                "&7These give you Keys to spend",
                "&7in the Key Shop!"));
    }

    private static void canonicalizePostC4Settings(YamlConfiguration expected) {
        expected.set("settings.shop-funding.label", "Shop Payments");
        expected.set("settings.shop-funding.material", "CHEST");
        expected.set("settings.auction-funding.label", "Auction Payments");
        expected.set("settings.auction-funding.material", "GOLD_INGOT");
        expected.set("funding-labels.bank", "Bank only");
        expected.set("funding-labels.cash", "Cash only");
        expected.set("funding-labels.both", "Cash, then bank");
        expected.set("main-menu.buttons.bank.label", "Bank");
        expected.set("main-menu.buttons.bank.command", "bank");
        expected.set("main-menu.buttons.bank.material", "GOLD_INGOT");
        expected.set("main-menu.buttons.bank.slot", 21);
        expected.set("messages.night-vision-enabled", "&aNight Vision enabled.");
        expected.set("messages.night-vision-disabled", "&cNight Vision disabled.");
        expected.set("main-menu.buttons.rtp.label", "Random Teleport");
        expected.set("main-menu.buttons.rtp.command", "rtp");
        expected.set("main-menu.buttons.rtp.material", "GRASS_BLOCK");
        expected.set("main-menu.buttons.rtp.slot", 28);
        expected.set("settings-categories.chat.settings", List.of(
                "public-chat", "private-messages", "advancement-messages",
                "death-messages"));
        expected.set("defaults.join-leave-messages", null);
        expected.set("settings.join-leave-messages", null);
        expected.set("settings-categories.notifications.settings", List.of(
                "advancementxp-feedback", "passive-key-notifications"));
        expected.set("settings-categories.general.settings", List.of(
                "mob-spawning", "mob-targeting", "phantom-targeting",
                "challenge-auto-claim"));
        expected.set("defaults.payment-chat-messages", true);
        expected.set("defaults.sell-cash-payout", true);
        expected.set("settings.sell-cash-payout.label", "Sell Earnings as Cash");
        expected.set("settings.payment-chat-messages.label",
                "Payment Chat Messages");
        expected.set("settings-categories.economy.settings", List.of(
                "receive-payments", "payment-chat-messages", "sell-cash-payout",
                "auction-purchase-confirmation", "auction-sounds",
                "auction-sold-notifications", "shop-funding", "auction-funding"));
        expected.set("messages.ignore-usage", "&cUsage: /ignore <player>");
        expected.set("messages.unignore-usage", "&cUsage: /unignore <player>");
        expected.set("messages.ignore-player-not-found",
                "&cThat player is not known to this server");
        expected.set("messages.ignore-player-ambiguous",
                "&cThat name matches multiple known accounts");
        expected.set("messages.ignore-self", "&cYou cannot ignore yourself");
        expected.set("messages.ignored", "&aYou now ignore %player%");
        expected.set("messages.unignored", "&aYou no longer ignore %player%");
        expected.set("messages.already-ignored",
                "&eYou already ignore %player%");
        expected.set("messages.not-ignored",
                "&eYou are not ignoring %player%");
        expected.set("messages.ignore-save-failed",
                "&cYour ignore list could not be saved; its previous value remains active");
    }

    /** Forward-port the additive /checkrank surface into the immutable C4 fixture. */
    private static void canonicalizeRankCheck(YamlConfiguration expected) {
        expected.set("check-rank.permission", "shotzokcore.ranks.check");
        expected.set("check-rank.ignored-groups", List.of("default"));
        expected.set("check-rank.display-names.survival-plus", "Survival+");
        expected.set("check-rank.display-names.creator", "Creator");
        expected.set("check-rank.time-format.maximum-parts", 2);
        expected.set("check-rank.time-format.separator", " ");
        expected.set("check-rank.time-format.days", "%value%d");
        expected.set("check-rank.time-format.hours", "%value%h");
        expected.set("check-rank.time-format.minutes", "%value%m");
        expected.set("check-rank.time-format.seconds", "%value%s");
        expected.set("messages.check-rank-player-only",
                "&cOnly players can use /checkrank");
        expected.set("messages.check-rank-usage", "&cUsage: /checkrank");
        expected.set("messages.check-rank-unavailable",
                "&cYour rank could not be checked right now");
        expected.set("messages.check-rank-none",
                "&7You do not currently have a timed or permanent rank");
        expected.set("messages.check-rank-permanent",
                "&aYour rank is &f%rank%&a and does not expire");
        expected.set("messages.check-rank-temporary",
                "&aYour &f%rank% &arank expires in &f%time%");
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
                differences.put(
                        entry.getKey(),
                        List.of(entry.getValue(), actualLeaves.get(entry.getKey())));
            }
        }
        assertEquals(expectedLeaves.keySet(), actualLeaves.keySet(), name);
        assertTrue(differences.isEmpty(), name + " changed leaves: " + differences);
    }
}
