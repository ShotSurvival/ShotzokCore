package com.shotzok.configdesign;

import com.shotzok.economy.sell.Minecraft26Items;
import static com.shotzok.configdesign.C1ConfigTestSupport.leaves;
import static com.shotzok.configdesign.C1ConfigTestSupport.parse;
import static com.shotzok.configdesign.C1ConfigTestSupport.productionTemplate;
import static com.shotzok.configdesign.C1ConfigTestSupport.resource;
import static com.shotzok.configdesign.C1ConfigTestSupport.sha256;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.core.ConfigMergePolicy;
import com.shotzok.core.OwnerConfigProfile;
import com.shotzok.core.StrictYamlConfigLoader;
import com.shotzok.core.message.ConfiguredMessage;
import com.shotzok.core.message.ConfiguredMessageAdapter;
import com.shotzok.core.message.MessageDelivery;
import com.shotzok.core.sound.ConfiguredSoundAdapter;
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
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class C2EconomyCanonicalConfigTest {
    private static final Map<String, String> SOURCES = Map.ofEntries(
            Map.entry("economy.yml", "2708C33A7C0D09F0684B0EA0EA7B6CD5D725C32F5AC66912B9EE0F90AE9AD361"),
            Map.entry("money-commands.yml", "3AADCB4680CE9EF512912391D6C0243F8FE356F2BD26371177DB74013682806F"),
            Map.entry("economy-operations.yml", "4E21684BC18B0BF23F8CAFB3B9AAD0E743C3FB20641A62AA2A2723B81D271B1A"),
            Map.entry("sell.yml", "27612FA7ECFFF4256DD2AEA3EB50EB23B82CD94E0FDE96317E36AA0B5DF30EFD"),
            Map.entry("worth.yml", "C10CD1C5D1F3C021832D7C6492FDED45B627E87EC3EB0983D6BE9459CB3C99D1"),
            Map.entry("auction-house.yml", "4FA87A2D876E3140FFA23E79DF8CDEA0CB85AF875E925F575D45E5D7615AD042"),
            Map.entry("bounties.yml", "B39486F2CAFC595AE768D3D33C0E367083CAF503F172A09D36F240CDFEDA4505"));

    @BeforeAll
    static void bootstrap() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void immutableProductionSourcesAndCanonicalOutputsAreExact() throws Exception {
        for (Map.Entry<String, String> entry : SOURCES.entrySet()) {
            String name = entry.getKey();
            byte[] source = source(name);
            byte[] bundled = resource(name);
            byte[] production = productionTemplate(name);

            assertEquals(entry.getValue(), sha256(source), name);
            assertArrayEquals(bundled, production, name);
            assertTrue(new String(production, StandardCharsets.UTF_8).startsWith(
                    "# ============================================================\n# SHOTZOKCORE - "));

            YamlConfiguration expected = parse("C2 source " + name, source);
            YamlConfiguration canonical = parse("C2 canonical " + name, production);
            normalizeLore(expected);
            if (name.equals("money-commands.yml") || name.equals("sell.yml")) {
                canonicalizeLegacySounds(expected);
            }
            if (name.equals("sell.yml")) {
                // Version 3 adds prices for the items Minecraft 26.x
                // introduced; every older price stays fixture-exact.
                expected.set("config-version", 3);
                Minecraft26Items.ADDED.forEach(item -> canonical.set("prices." + item, null));
                // Sell History and the worth-projection controls are deliberate
                // post-C2 additive surfaces. Keep the immutable production
                // fixture authoritative for every older leaf.
                canonical.set("history-gui", null);
                canonical.set("worth-projection", null);
                // sounds.opening is the same kind of addition: an optional cue
                // acknowledging /sell before the durable baseline is written.
                // Absent means silent, so an older file behaves as it always
                // did and the C2 fixture stays authoritative.
                canonical.set("sounds.opening", null);
                for (String cue : List.of(
                        "history-open", "history-navigate", "history-page-next",
                        "history-page-previous", "history-refresh", "history-back")) {
                    canonical.set("sounds." + cue, null);
                }
            }
            if (name.equals("auction-house.yml")) {
                canonicalizeAuctionVersionThirteen(expected);
                canonical.set("rank-benefits", null);
            }
            if (name.equals("worth.yml") || name.equals("bounties.yml")) {
                canonicalizeSplitEconomyNavigation(expected, name);
            }
            assertEquals(leaves(expected), leaves(canonical), name);
        }
    }

    @Test
    void sellCatalogueMembershipAndExactPricesArePreserved() throws Exception {
        YamlConfiguration source = parse("C2 source sell", source("sell.yml"));
        YamlConfiguration canonical = parse("C2 canonical sell", productionTemplate("sell.yml"));
        ConfigurationSection sourcePrices = source.getConfigurationSection("prices");
        // The shipped catalogue is the fixture's catalogue plus exactly the
        // items Minecraft 26.x added; none of those existed in the fixture.
        java.util.Set<String> expectedKeys = new java.util.TreeSet<>(sourcePrices.getKeys(false));
        assertTrue(java.util.Collections.disjoint(expectedKeys, Minecraft26Items.ADDED));
        expectedKeys.addAll(Minecraft26Items.ADDED);
        assertEquals(expectedKeys,
                new java.util.TreeSet<>(canonical.getConfigurationSection("prices").getKeys(false)));
        Minecraft26Items.ADDED.forEach(item -> {
            assertTrue(canonical.isString("prices." + item), item);
            canonical.set("prices." + item, null);
        });
        assertEquals(subtree(source, "prices"), subtree(canonical, "prices"));
        assertEquals("250000.00", canonical.getString("prices.DRAGON_EGG"));
        assertEquals("10000.00", canonical.getString("prices.ELYTRA"));
        assertEquals("70", canonical.getString("prices.DRIED_KELP_BLOCK"));

        assertEquals("&8Sell History &7(Page %page%)",
                canonical.getString("history-gui.title"));
        assertEquals("&cUsage: /sell [history]",
                canonical.getString("history-gui.usage"));
        assertEquals(48, canonical.getInt("history-gui.previous.slot"));
        assertEquals(49, canonical.getInt("history-gui.refresh.slot"));
        assertEquals(50, canonical.getInt("history-gui.next.slot"));
        assertEquals(53, canonical.getInt("history-gui.back.slot"));
        assertEquals(1.2D, canonical.getDouble(
                "sounds.history-page-next.pitch"));
        assertEquals(0.8D, canonical.getDouble(
                "sounds.history-page-previous.pitch"));
    }

    @Test
    void auctionAndBountyAuthorityLeavesRemainExact() throws Exception {
        YamlConfiguration auction = parse("C2 auction", productionTemplate("auction-house.yml"));
        assertEquals(47, auction.getInt("browse.slots.search"));
        assertEquals(8, auction.getInt("search.maximum-tokens"));
        assertEquals(15, auction.getInt(
                "limits.permission-overrides.rank.maximum-active-listings"));
        assertEquals("shotzokcore.auction.limit.rank", auction.getString(
                "limits.permission-overrides.rank.permission"));
        assertEquals("0.01", auction.getString("limits.minimum-price"));
        assertEquals("1000000000.00", auction.getString("limits.maximum-price"));

        YamlConfiguration bounty = parse("C2 bounties", productionTemplate("bounties.yml"));
        assertEquals("1", bounty.getString("limits.minimum-contribution"));
        assertFalse(bounty.getBoolean("policy.allow-self-claim"));
        assertTrue(bounty.getBoolean("policy.no-killer-pays-victim"));
        assertEquals(46, bounty.getInt("gui.slots.filter"));
        assertEquals(52, bounty.getInt("gui.slots.add"));
        assertEquals(1.1D, bounty.getDouble("sounds.select.pitch"));
    }

    @Test
    void scalarTypesPrecisionMessagesSoundsAndLoreAreCanonical() throws Exception {
        YamlConfiguration money = parse("C2 money commands", productionTemplate("money-commands.yml"));
        assertInstanceOf(Integer.class, money.get("cooldown-millis"));
        assertEquals("1000000000000.00", money.getString("limits.maximum-payment"));
        assertEquals(MessageDelivery.ACTION_BAR, ConfiguredMessageAdapter.read(
                money, "messages.payment-sent", MessageDelivery.CHAT).delivery());
        assertEquals(1.0F, ConfiguredSoundAdapter.read(money, "sounds.success").volume());

        YamlConfiguration worth = parse("C2 worth", productionTemplate("worth.yml"));
        assertEquals(List.of(), worth.getStringList("gui.items.previous.lore"));
        assertEquals(1.3D, worth.getDouble("sounds.sort.pitch"));
        YamlConfiguration auction = parse("C2 auction", productionTemplate("auction-house.yml"));
        assertEquals(List.of(" "), List.of(
                auction.getString("browse.listing-display.lines.worth")));
    }

    @Test
    void invalidTypedPresentationAndUnsafeYamlFailClosed() throws Exception {
        YamlConfiguration money = parse("invalid money", productionTemplate("money-commands.yml"));
        money.set("messages.payment-sent.delivery", "TITLE");
        assertThrows(IOException.class, () -> ConfiguredMessageAdapter.read(
                money, "messages.payment-sent", MessageDelivery.CHAT));

        YamlConfiguration worth = parse("invalid worth", productionTemplate("worth.yml"));
        worth.set("sounds.open.sound", "NOT_A_SOUND");
        YamlConfiguration invalidSound = worth;
        assertThrows(IOException.class, () -> ConfiguredSoundAdapter.read(
                invalidSound, "sounds.open"));
        worth = parse("invalid sound range", productionTemplate("worth.yml"));
        worth.set("sounds.open.volume", Double.POSITIVE_INFINITY);
        YamlConfiguration invalidRange = worth;
        assertThrows(IOException.class, () -> ConfiguredSoundAdapter.read(invalidRange, "sounds.open"));

        String auction = new String(productionTemplate("auction-house.yml"), StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> StrictYamlConfigLoader.parse(
                "duplicate auction", auction + "\nenabled: false\n"));
        assertThrows(IOException.class, () -> StrictYamlConfigLoader.parse(
                "aliased auction", "root: &root\n  value: 1\ncopy: *root\n"));
    }

    @Test
    void blankMessagesLoreAndLiteralPlaceholdersKeepTheirContract() throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("messages.blank.text", "");
        yaml.set("messages.blank.delivery", "CHAT");
        yaml.set("messages.disabled.text", "&aVisible text");
        yaml.set("messages.disabled.delivery", "DISABLED");
        ConfiguredMessage blank = ConfiguredMessageAdapter.read(
                yaml, "messages.blank", MessageDelivery.ACTION_BAR);
        ConfiguredMessage disabled = ConfiguredMessageAdapter.read(
                yaml, "messages.disabled", MessageDelivery.CHAT);
        assertFalse(blank.sendsPacket());
        assertFalse(disabled.sendsPacket());

        YamlConfiguration worth = parse("C2 worth", productionTemplate("worth.yml"));
        assertEquals(List.of(), worth.getStringList("gui.items.previous.lore"));
        assertEquals("%query-clear%&#FFF000Right-click to clear",
                worth.getStringList("gui.items.search.lore").get(1));
    }

    @Test
    void ownerManagedDeletionAndSecondStrictReadRemainStable(@TempDir Path temporary)
            throws Exception {
        assertFalse(ConfigMergePolicy.mayRestoreMissingChild(
                "messages", "messages.owner-removed",
                OwnerConfigProfile.ECONOMY_OPERATIONS.ownerManagedSections()));
        assertFalse(ConfigMergePolicy.mayRestoreMissingChild(
                "search.aliases", "search.aliases.owner-removed",
                OwnerConfigProfile.AUCTION.ownerManagedSections()));
        assertFalse(ConfigMergePolicy.mayRestoreMissingChild(
                "policy", "policy.owner-removed",
                OwnerConfigProfile.BOUNTIES.ownerManagedSections()));

        for (String name : SOURCES.keySet()) {
            Path copy = temporary.resolve(name);
            byte[] canonical = productionTemplate(name);
            Files.write(copy, canonical);
            StrictYamlConfigLoader.load(copy);
            StrictYamlConfigLoader.load(copy);
            assertArrayEquals(canonical, Files.readAllBytes(copy), name);
        }
    }

    @Test
    void headersAndUnicodeAreSemanticAcrossLfAndCrlf() throws Exception {
        for (String name : SOURCES.keySet()) {
            String lf = new String(productionTemplate(name), StandardCharsets.UTF_8)
                    .replace("\r\n", "\n");
            String crlf = lf.replace("\n", "\r\n");
            assertEquals(
                    StrictYamlConfigLoader.parse(name + " LF", lf).yaml().saveToString(),
                    StrictYamlConfigLoader.parse(name + " CRLF", crlf).yaml().saveToString(),
                    name);
        }
        String auction = new String(productionTemplate("auction-house.yml"), StandardCharsets.UTF_8);
        assertTrue(auction.contains("ᴀᴜᴄᴛɪᴏɴ ʜᴏᴜꜱᴇ"));
        String bounty = new String(productionTemplate("bounties.yml"), StandardCharsets.UTF_8);
        assertTrue(bounty.contains("ʙᴏᴜɴᴛɪᴇꜱ"));
    }

    private static byte[] source(String name) throws Exception {
        return resource("config-design/c2/source/" + name + ".gz");
    }

    private static void normalizeLore(YamlConfiguration source) {
        for (String path : List.copyOf(source.getKeys(true))) {
            if (!path.endsWith(".lore") || !(source.get(path) instanceof List<?> raw)) {
                continue;
            }
            source.set(path, raw.stream()
                    .filter(String.class::isInstance)
                    .map(String.class::cast)
                    .toList());
        }
    }

    private static void canonicalizeLegacySounds(YamlConfiguration source) {
        ConfigurationSection sounds = source.getConfigurationSection("sounds");
        for (String event : List.copyOf(sounds.getKeys(false))) {
            String root = "sounds." + event;
            if (!source.isString(root)) {
                continue;
            }
            String sound = source.getString(root);
            source.set(root, null);
            source.set(root + ".enabled", true);
            source.set(root + ".sound", sound);
            source.set(root + ".volume", 1.0D);
            source.set(root + ".pitch", 1.0D);
        }
    }

    private static void canonicalizeAuctionVersionThirteen(YamlConfiguration source) {
        source.set("config-version", 14);
        // Version 14 adds only the separate out-of-slots message shown to
        // players who already hold a permission-based listing limit.
        source.set("messages.limit-reached-upgraded.text",
                "&cYou have used all of your auction slots");
        source.set("messages.limit-reached-upgraded.delivery", "ACTION_BAR");
        // Version 14 also splits Refresh, purchase and claim off the shared
        // navigate/success cues so each can be configured independently.
        source.set("sounds.refresh.enabled", true);
        source.set("sounds.refresh.sound", "UI_BUTTON_CLICK");
        source.set("sounds.refresh.volume", 0.9D);
        source.set("sounds.refresh.pitch", 1.4D);
        source.set("sounds.purchase.enabled", true);
        source.set("sounds.purchase.sound", "ENTITY_EXPERIENCE_ORB_PICKUP");
        source.set("sounds.purchase.volume", 0.8D);
        source.set("sounds.purchase.pitch", 1.2D);
        source.set("sounds.claim.enabled", true);
        source.set("sounds.claim.sound", "ENTITY_ITEM_PICKUP");
        source.set("sounds.claim.volume", 0.8D);
        source.set("sounds.claim.pitch", 1.0D);
        source.set("yours.slots.back", null);
        source.set("yours.items.back", null);
        source.set("yours.slots.filter", 47);
        source.set("yours.items.filter.material", "HOPPER");
        source.set("yours.items.filter.name", "&fFilter");
        source.set("yours.items.filter.lore", List.of(
                "%active% &7Active",
                "%history% &7History",
                "%claimable% &7Claimable"));
        // The remaining navigate split uses runtime fallbacks, so these
        // additive leaves do not require another config-version bump.
        source.set("sounds.page-next.enabled", true);
        source.set("sounds.page-next.sound", "UI_BUTTON_CLICK");
        source.set("sounds.page-next.volume", 0.9D);
        source.set("sounds.page-next.pitch", 1.2D);
        source.set("sounds.page-previous.enabled", true);
        source.set("sounds.page-previous.sound", "UI_BUTTON_CLICK");
        source.set("sounds.page-previous.volume", 0.9D);
        source.set("sounds.page-previous.pitch", 0.8D);
        source.set("sounds.back.enabled", true);
        source.set("sounds.back.sound", "UI_BUTTON_CLICK");
        source.set("sounds.back.volume", 0.8D);
        source.set("sounds.back.pitch", 0.7D);
        source.set("sounds.select.enabled", true);
        source.set("sounds.select.sound", "UI_BUTTON_CLICK");
        source.set("sounds.select.volume", 0.9D);
        source.set("sounds.select.pitch", 1.1D);
        source.set("sounds.filter.enabled", true);
        source.set("sounds.filter.sound", "BLOCK_NOTE_BLOCK_HAT");
        source.set("sounds.filter.volume", 0.7D);
        source.set("sounds.filter.pitch", 1.1D);
    }

    private static void canonicalizeSplitEconomyNavigation(
            YamlConfiguration source,
            String name
    ) {
        setSound(source, "page-next", "UI_BUTTON_CLICK", 0.9D, 1.2D);
        setSound(source, "page-previous", "UI_BUTTON_CLICK", 0.9D, 0.8D);
        setSound(source, "filter", "BLOCK_NOTE_BLOCK_HAT", 0.7D, 1.1D);
        setSound(source, "refresh", "UI_BUTTON_CLICK", 0.9D, 1.4D);
        if (name.equals("worth.yml")) {
            setSound(source, "sort", "BLOCK_NOTE_BLOCK_HAT", 0.7D, 1.3D);
            setSound(source, "back", "UI_BUTTON_CLICK", 0.8D, 0.7D);
        } else {
            setSound(source, "select", "UI_BUTTON_CLICK", 0.9D, 1.1D);
        }
    }

    private static void setSound(
            YamlConfiguration source,
            String cue,
            String sound,
            double volume,
            double pitch
    ) {
        String root = "sounds." + cue;
        source.set(root + ".enabled", true);
        source.set(root + ".sound", sound);
        source.set(root + ".volume", volume);
        source.set(root + ".pitch", pitch);
    }

    private static Map<String, Object> subtree(
            YamlConfiguration yaml, String root) {
        Map<String, Object> result = new LinkedHashMap<>();
        String prefix = root + ".";
        for (Map.Entry<String, Object> entry : leaves(yaml).entrySet()) {
            if (entry.getKey().startsWith(prefix)) {
                result.put(entry.getKey(), entry.getValue());
            }
        }
        return result;
    }
}
