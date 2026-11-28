package com.shotzok.keyshop;

import static com.shotzok.configdesign.C1ConfigTestSupport.canonicalizeLore;
import static com.shotzok.configdesign.C1ConfigTestSupport.canonicalizeMessages;
import static com.shotzok.configdesign.C1ConfigTestSupport.leaves;
import static com.shotzok.configdesign.C1ConfigTestSupport.parse;
import static com.shotzok.configdesign.C1ConfigTestSupport.productionTemplate;
import static com.shotzok.configdesign.C1ConfigTestSupport.resource;
import static com.shotzok.configdesign.C1ConfigTestSupport.sha256;
import static com.shotzok.configdesign.C1ConfigTestSupport.subtree;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.core.ConfigMergePolicy;
import com.shotzok.core.OwnerConfigProfile;
import com.shotzok.core.StrictYamlConfigLoader;
import com.shotzok.core.message.ConfiguredMessageAdapter;
import com.shotzok.core.message.MessageDelivery;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class KeyShopCanonicalConfigTest {
    private static final String SOURCE = "config-design/c1/source/keyshop.yml.gz";

    @BeforeAll
    static void bootstrap() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void reviewedProductionSnapshotAndCanonicalOutputsAreExact() throws Exception {
        byte[] source = resource(SOURCE);
        byte[] bundled = resource("keyshop.yml");
        byte[] production = productionTemplate("keyshop.yml");

        assertEquals(
                "2D769AFA5AFE8C3070A605D68501FAFB69E87E9FB9F8E2835F8E5F1D41BEE6DC",
                sha256(source));
        assertArrayEquals(bundled, production);

        YamlConfiguration expected = parse("production source keyshop", source);
        YamlConfiguration canonical = parse("canonical keyshop", production);
        canonicalizeMessages(expected, false);
        canonicalizeLore(expected, false);
        canonicalizeVanillaStacking(expected);
        assertEquals(leaves(expected), leaves(canonical));
    }

    @Test
    void everyProductIdAndNestedCatalogueValueIsPreserved() throws Exception {
        YamlConfiguration source = parse("production source keyshop", resource(SOURCE));
        YamlConfiguration canonical = parse(
                "canonical keyshop", productionTemplate("keyshop.yml"));
        canonicalizeVanillaStacking(source);

        for (String root : List.of("colors", "suffixes", "gear")) {
            assertEquals(
                    new LinkedHashSet<>(source.getConfigurationSection(root).getKeys(false)),
                    new LinkedHashSet<>(canonical.getConfigurationSection(root).getKeys(false)));
            assertEquals(subtree(source, root), subtree(canonical, root));
        }
        assertTrue(canonical.contains("gear.TNT"));
        assertEquals(11, canonical.getInt("colors.pink.slot"));
        assertEquals(11, canonical.getInt("colors.purple.slot"));
        assertEquals(100, canonical.getInt("colors.launch_blue.slot"));
        assertEquals(200, canonical.getInt("suffixes.star1.slot"));
        for (String id : List.of("TNT", "end_crystal", "obsidian", "goldenapple")) {
            assertTrue(canonical.getBoolean("gear." + id + ".stack-with-vanilla"));
        }
    }

    @Test
    void everyTimedProductIsDisclosedBeforeThePlayerPays() throws Exception {
        YamlConfiguration canonical = parse(
                "canonical keyshop", productionTemplate("keyshop.yml"));
        List<String> timed = canonical.getConfigurationSection("gear")
                .getKeys(false).stream()
                .filter(id -> canonical.getInt(
                        "gear." + id + ".expires-after-hours", 0) > 0)
                .toList();

        /*
         * The shipped catalogue does sell timed gear, so the notice that warns
         * about it has to be on. A 900-Key product whose only lore says
         * "never dulls" and which silently deletes itself a day later is a
         * refund ticket, not a feature - and the countdown appears only after
         * the Keys are already spent.
         */
        assertFalse(timed.isEmpty());
        assertTrue(canonical.getBoolean("timed-gear.shop-notice.enabled"));
        assertTrue(canonical.getString("timed-gear.shop-notice.format")
                .contains("%hours%"));
    }

    @Test
    void theShopNoticeIsNeverPartOfTheSignedItem() throws Exception {
        YamlConfiguration canonical = parse(
                "canonical keyshop", productionTemplate("keyshop.yml"));
        String notice = canonical.getString("timed-gear.shop-notice.format");

        /*
         * item-lore is hashed into the provenance template fingerprint. If the
         * notice ever leaks into it, every mythic tool already in a player's
         * hands starts failing verifyCurrent and becomes permanently
         * unsellable and unlistable. It belongs to the shop icon only.
         */
        for (String id : canonical.getConfigurationSection("gear").getKeys(false)) {
            assertFalse(
                    canonical.getStringList("gear." + id + ".item-lore")
                            .contains(notice),
                    "gear." + id + ".item-lore must not carry the shop notice");
        }
    }

    @Test
    void legacyCurrentAndCanonicalShapesValidateWithoutMutation() throws Exception {
        YamlConfiguration legacy = parse("legacy keyshop", resource(SOURCE));
        String legacyBefore = legacy.saveToString();
        ShotzokKeyShopPlugin.validateConfig(legacy);
        assertEquals(legacyBefore, legacy.saveToString());
        assertEquals(List.of(), new KeyShopConfig(legacy).stringList("back-item.lore"));

        YamlConfiguration current = parse("current keyshop", resource(SOURCE));
        String purchased = current.getString("messages.purchased");
        current.set("messages.purchased", null);
        current.set("messages.purchased.text", purchased);
        current.set("sounds.click", "UI_BUTTON_CLICK");
        ShotzokKeyShopPlugin.validateConfig(current);

        YamlConfiguration canonical = parse(
                "canonical keyshop", productionTemplate("keyshop.yml"));
        String canonicalBefore = canonical.saveToString();
        ShotzokKeyShopPlugin.validateConfig(canonical);
        assertEquals(canonicalBefore, canonical.saveToString());
        assertEquals(
                MessageDelivery.CHAT,
                ConfiguredMessageAdapter.read(
                        canonical,
                        "messages.purchased",
                        MessageDelivery.ACTION_BAR).delivery());
    }

    @Test
    void invalidTypedPresentationAndStrictYamlCandidatesFailClosed() throws Exception {
        assertInvalid("messages.purchased.delivery", "TITLE");
        assertInvalid("sounds.click.sound", "NOT_A_SOUND");
        assertInvalid("main-menu.colors-item.material", "NOT_A_MATERIAL");
        assertInvalid("main-menu.colors-slot", 27);
        assertInvalid("main-menu.colors-item.lore", List.of(7));

        String canonical = new String(
                productionTemplate("keyshop.yml"), StandardCharsets.UTF_8);
        assertThrows(
                IOException.class,
                () -> StrictYamlConfigLoader.parse(
                        "duplicate keyshop",
                        canonical + "\ncurrency: \"other\"\n"));
    }

    @Test
    void unicodeOwnerDataAndProtectedDeletionRemainExact() throws Exception {
        YamlConfiguration source = parse("production source keyshop", resource(SOURCE));
        YamlConfiguration canonical = parse(
                "canonical keyshop", productionTemplate("keyshop.yml"));
        assertEquals(source.getString("main-menu.title"), canonical.getString("main-menu.title"));
        assertTrue(canonical.getString("main-menu.title").contains("ᴋᴇʏ"));
        assertEquals(source.getString("colors.launch_blue.name"),
                canonical.getString("colors.launch_blue.name"));
        assertFalse(ConfigMergePolicy.mayRestoreMissingChild(
                "gear", "gear.owner-removed",
                OwnerConfigProfile.KEYSHOP.ownerManagedSections()));
    }

    @Test
    void canonicalHeaderIsSemanticAcrossLfAndCrLf() throws Exception {
        String lf = new String(productionTemplate("keyshop.yml"), StandardCharsets.UTF_8)
                .replace("\r\n", "\n");
        String crlf = lf.replace("\n", "\r\n");
        assertEquals(
                StrictYamlConfigLoader.parse("keyshop LF", lf).yaml().saveToString(),
                StrictYamlConfigLoader.parse("keyshop CRLF", crlf).yaml().saveToString());
    }

    private static void assertInvalid(String path, Object value) throws Exception {
        YamlConfiguration invalid = parse(
                "invalid keyshop", productionTemplate("keyshop.yml"));
        invalid.set(path, value);
        assertThrows(IOException.class, () -> ShotzokKeyShopPlugin.validateConfig(invalid));
    }

    /**
     * These leaves opt plain commodities into exact vanilla delivery. Keeping
     * the immutable reviewed fixture unchanged protects its historical hash;
     * the additive surface is forward-ported here instead.
     */
    private static void canonicalizeVanillaStacking(YamlConfiguration expected) {
        expected.set("config-version", 2);
        for (String id : List.of("TNT", "end_crystal", "obsidian", "goldenapple")) {
            expected.set("gear." + id + ".stack-with-vanilla", true);
        }
        // Forward-port the new product without changing the historical source fixture.
        String axe = "gear.sell_axe.";
        expected.set(axe + "name", "&6Sell Axe");
        expected.set(axe + "material", "GOLDEN_AXE");
        expected.set(axe + "price", 1200);
        expected.set(axe + "amount", 1);
        expected.set(axe + "slot", 34);
        expected.set(axe + "still-buyable", true);
        expected.set(axe + "commands", List.of());
        expected.set(axe + "hide-enchantments", true);
        expected.set(axe + "expires-after-hours", 15);
        expected.set(axe + "item-lore", List.of("&7Mine a chest to sell its contents without breaking it.",
                "&7Filled shulkers keep their box and unsellable items."));
        expected.set(axe + "enchantments.unbreaking", 3);
    }
}
