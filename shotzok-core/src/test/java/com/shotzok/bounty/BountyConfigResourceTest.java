package com.shotzok.bounty;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.shotzok.economy.auction.AuctionMessageDelivery;
import com.shotzok.economy.money.CompactMoneyParser;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** The shipped bounties.yml stays complete, valid and owner-safe to migrate. */
class BountyConfigResourceTest {
    @BeforeAll
    static void bootstrap() {
        PaperRegistryTestBootstrap.install();
    }

    private static YamlConfiguration shipped() throws Exception {
        try (InputStream stream =
                     BountyConfigResourceTest.class.getResourceAsStream("/bounties.yml")) {
            assertNotNull(stream, "bounties.yml must ship inside the plugin jar");
            return YamlConfiguration.loadConfiguration(
                    new InputStreamReader(stream, StandardCharsets.UTF_8));
        }
    }

    @Test
    @DisplayName("the shipped resource declares the current config version")
    void declaresTheCurrentVersion() throws Exception {
        assertEquals(BountyConfigLoader.LATEST_CONFIG_VERSION,
                shipped().getInt("config-version"));
    }

    @Test
    @DisplayName("every required infrastructure section is present")
    void everyRequiredSectionIsPresent() throws Exception {
        YamlConfiguration yaml = shipped();

        for (String section : BountyConfigLoader.requiredSections()) {
            assertTrue(yaml.isConfigurationSection(section),
                    "missing required bounties.yml section: " + section);
        }
    }

    @Test
    @DisplayName("every player-facing message is configured with a valid delivery")
    void everyMessageIsConfigured() throws Exception {
        YamlConfiguration yaml = shipped();

        for (BountyMessageKey key : BountyMessageKey.values()) {
            String root = "messages." + key.path();
            assertTrue(yaml.isString(root + ".text"),
                    "missing bounties.yml message text: " + root);
            assertFalse(yaml.getString(root + ".text").isBlank(),
                    "blank bounties.yml message text: " + root);
            String delivery = yaml.getString(root + ".delivery");
            assertNotNull(delivery, "missing delivery for " + root);
            assertNotNull(
                    AuctionMessageDelivery.valueOf(delivery.trim().toUpperCase(Locale.ROOT)),
                    "invalid delivery for " + root);
        }
    }

    @Test
    @DisplayName("no player-facing string is hardcoded away from the owner")
    void messagesCoverTheShippedExamples() throws Exception {
        YamlConfiguration yaml = shipped();

        assertTrue(yaml.getString("messages.added.text").contains("%bounty%"));
        assertTrue(yaml.getString("messages.added.text").contains("%player%"));
        assertTrue(yaml.getString("messages.claimed.text").contains("%bounty%"));
        assertTrue(yaml.getString("messages.claimed-own.text").contains("%bounty%"));
        assertEquals("&cInsufficient funds",
                yaml.getString("messages.insufficient-funds.text"));
        assertEquals("&f%player%", yaml.getString("gui.head.name"));
        assertEquals(List.of("&fBounty: &#80FF00%bounty%"),
                yaml.getStringList("gui.head.lore"));
        assertEquals(List.of("&7Click to place a bounty"),
                yaml.getStringList("gui.add.lore"));
    }

    @Test
    @DisplayName("the shipped layout matches the DonutSMP-style default and is unique")
    void shippedLayoutIsTheDocumentedDefault() throws Exception {
        YamlConfiguration yaml = shipped();

        assertEquals(46, yaml.getInt("gui.slots.filter"));
        assertEquals(47, yaml.getInt("gui.slots.search"));
        assertEquals(48, yaml.getInt("gui.slots.previous"));
        assertEquals(49, yaml.getInt("gui.slots.refresh"));
        assertEquals(50, yaml.getInt("gui.slots.next"));
        assertEquals(52, yaml.getInt("gui.slots.add"));
        assertFalse(yaml.getBoolean("gui.filler.enabled"));
        assertFalse(yaml.getString("gui.filler.name").isBlank());

        Set<Integer> unique = new HashSet<>();
        for (String slot : List.of("filter", "search", "previous", "refresh", "next", "add")) {
            int value = yaml.getInt("gui.slots." + slot);
            assertTrue(value >= 45 && value <= 53, slot + " must live in the bottom row");
            assertTrue(unique.add(value), slot + " collides with another control");
        }
    }

    @Test
    @DisplayName("the shipped owner policy defaults are the approved decisions")
    void shippedPolicyDefaults() throws Exception {
        YamlConfiguration yaml = shipped();

        assertFalse(yaml.getBoolean("policy.allow-self-claim"));
        assertTrue(yaml.getBoolean("policy.allow-alt-claims"));
        assertTrue(yaml.getBoolean("policy.no-killer-pays-victim"));
        assertEquals(60, yaml.getInt("policy.last-attacker-window-seconds"));
        assertTrue(yaml.getBoolean("policy.attribution.direct"));
        assertTrue(yaml.getBoolean("policy.attribution.projectiles"));
        assertTrue(yaml.getBoolean("policy.attribution.indirect"));
        assertEquals("HIGHEST_BOUNTY", yaml.getString("gui.default-sort"));
        assertEquals("shotzokcore.bounty.use", yaml.getString("permissions.use"));
        assertEquals("shotzokcore.bounty.add", yaml.getString("permissions.add"));
        // Opening the browser is silent by default.
        assertFalse(yaml.getBoolean("sounds.open.enabled"));
        for (String cue : List.of(
                "open", "navigate", "page-next", "page-previous", "select",
                "filter", "refresh", "search", "confirm",
                "cancel", "success", "failure", "payout")) {
            String root = "sounds." + cue;
            assertTrue(yaml.isBoolean(root + ".enabled"));
            assertFalse(yaml.getString(root + ".sound").isBlank());
            assertTrue(yaml.get(root + ".volume") instanceof Number);
            assertTrue(yaml.get(root + ".pitch") instanceof Number);
        }
    }

    @Test
    void splitControlCuesFallBackToLegacyNavigate() throws Exception {
        YamlConfiguration yaml = shipped();
        for (String cue : List.of(
                "page-next", "page-previous", "select", "filter", "refresh")) {
            yaml.set("sounds." + cue, null);
        }

        BountySounds sounds = BountyConfigLoader.sounds(yaml);

        assertSame(sounds.navigate(), sounds.pageNext());
        assertSame(sounds.navigate(), sounds.pagePrevious());
        assertSame(sounds.navigate(), sounds.select());
        assertSame(sounds.navigate(), sounds.filter());
        assertSame(sounds.navigate(), sounds.refresh());
    }

    @Test
    @DisplayName("the shipped limits parse exactly and are internally coherent")
    void shippedLimitsAreCoherent() throws Exception {
        YamlConfiguration yaml = shipped();

        MoneyAmount minimum = CompactMoneyParser.parsePositive(
                yaml.getString("limits.minimum-contribution"));
        MoneyAmount maximum = CompactMoneyParser.parsePositive(
                yaml.getString("limits.maximum-contribution"));
        MoneyAmount aggregate = CompactMoneyParser.parsePositive(
                yaml.getString("limits.maximum-aggregate"));

        assertNotNull(new BountyLimits(
                minimum,
                maximum,
                aggregate,
                yaml.getInt("limits.maximum-indexed-bounties"),
                yaml.getInt("limits.maximum-query-length")));
        assertEquals(MoneyAmount.parse("1"), minimum);
    }

    @Test
    @DisplayName("the shipped adaptive routing is safe for every client family")
    void shippedRoutingIsSafe() throws Exception {
        YamlConfiguration yaml = shipped();

        assertEquals("DIALOG", yaml.getString("add-input.modern-java"));
        assertEquals("FORM", yaml.getString("add-input.bedrock"));
        assertEquals("SIGN", yaml.getString("add-input.legacy-java"));
        assertEquals("ANVIL", yaml.getString("add-input.fallback"));
        assertEquals("ANVIL", yaml.getString("search-input.fallback"));
    }

    // -------------------------------------------------------------------------------------
    // Migration safety
    // -------------------------------------------------------------------------------------

    @Test
    @DisplayName("migration adds only entirely missing leaves")
    void migrationAddsOnlyMissingLeaves() {
        YamlConfiguration defaults = new YamlConfiguration();
        defaults.set("notifications.broadcast-placements", false);
        defaults.set("notifications.notify-target", true);
        YamlConfiguration owner = new YamlConfiguration();
        owner.set("notifications.broadcast-placements", true);

        BountyConfigLoader.copyMissing(defaults, owner, "notifications");

        assertTrue(owner.getBoolean("notifications.broadcast-placements"),
                "a customised owner value must survive migration untouched");
        assertTrue(owner.getBoolean("notifications.notify-target"),
                "a genuinely missing safe default may be added");
    }

    @Test
    @DisplayName("migration never restores an owner-managed entry that was removed")
    void migrationNeverRestoresRemovedOwnerEntries() {
        YamlConfiguration defaults = new YamlConfiguration();
        defaults.set("messages.added.text", "<green>Added %bounty% to %player%'s bounty.");
        defaults.set("messages.added.delivery", "CHAT");
        defaults.set("messages.broadcast.text", "<yellow>%player% now has a %total% bounty.");
        defaults.set("messages.broadcast.delivery", "CHAT");

        YamlConfiguration owner = new YamlConfiguration();
        owner.set("messages.added.text", "Owner wrote this.");
        owner.set("messages.added.delivery", "ACTION_BAR");
        owner.set("messages.broadcast.text", "Owner wrote this too.");
        owner.set("messages.broadcast.delivery", "DISABLED");

        BountyConfigLoader.copyMissing(defaults, owner, "messages");

        assertEquals("Owner wrote this.", owner.getString("messages.added.text"));
        assertEquals("ACTION_BAR", owner.getString("messages.added.delivery"));
        assertEquals("DISABLED", owner.getString("messages.broadcast.delivery"));
    }

    @Test
    @DisplayName("migration never overwrites customised owner layout")
    void migrationPreservesCustomLayout() {
        YamlConfiguration defaults = new YamlConfiguration();
        defaults.set("gui.slots.filter", 46);
        defaults.set("gui.slots.search", 47);
        defaults.set("gui.slots.add", 52);
        YamlConfiguration owner = new YamlConfiguration();
        owner.set("gui.slots.filter", 45);
        owner.set("gui.slots.search", 53);

        BountyConfigLoader.copyMissing(defaults, owner, "gui");

        assertEquals(45, owner.getInt("gui.slots.filter"));
        assertEquals(53, owner.getInt("gui.slots.search"));
        assertEquals(52, owner.getInt("gui.slots.add"));
    }

    @Test
    void versionMigrationAddsOnlyNewSoundLeavesAndThenStabilizes()
            throws Exception {
        YamlConfiguration defaults = shipped();
        YamlConfiguration owner = new YamlConfiguration();
        owner.loadFromString(defaults.saveToString());
        owner.set("config-version", 1);
        owner.set("sounds.navigate", null);
        owner.set("messages.added.text", "Owner bounty copy");

        BountyConfigLoader.migrate(owner, defaults);

        assertEquals(2, owner.getInt("config-version"));
        assertTrue(owner.isConfigurationSection("sounds.navigate"));
        assertEquals("Owner bounty copy", owner.getString("messages.added.text"));
        String once = owner.saveToString();
        BountyConfigLoader.migrate(owner, defaults);
        assertEquals(once, owner.saveToString());
    }

    @Test
    void acceptsAccidentallyReleasedVersionThreeWithoutRewriting()
            throws Exception {
        YamlConfiguration defaults = shipped();
        YamlConfiguration owner = new YamlConfiguration();
        owner.loadFromString(defaults.saveToString());
        owner.set("config-version", 3);
        owner.set("sounds.filter", null);
        String before = owner.saveToString();

        BountyConfigLoader.migrate(owner, defaults);

        assertEquals(before, owner.saveToString());
        owner.set("config-version", 4);
        assertThrows(
                java.io.IOException.class,
                () -> BountyConfigLoader.migrate(owner, defaults));
    }

}
