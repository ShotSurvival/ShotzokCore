package com.shotzok.economy.worth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import com.shotzok.economy.sell.SellPriceSnapshot;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class WorthDomainTest {
    @BeforeAll
    static void bootstrap() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void catalogueIsImmutableAlphabeticalAndFingerprintCached() {
        WorthCatalogue catalogue = new WorthCatalogue();
        SellPriceSnapshot first = snapshot("one", Material.STONE, 100L,
                Material.DIAMOND, 500L);

        List<WorthEntry> entries = catalogue.entries(first);

        assertEquals(List.of(Material.DIAMOND, Material.STONE),
                entries.stream().map(WorthEntry::material).toList());
        assertSame(entries, catalogue.entries(snapshot("one", Material.DIRT, 1L)));
        assertEquals("Diamond", entries.getFirst().displayName());
        assertThrows(UnsupportedOperationException.class, entries::clear);
        assertThrows(UnsupportedOperationException.class,
                entries.getFirst().categories()::clear);

        List<WorthEntry> rebuilt = catalogue.entries(
                snapshot("two", Material.EMERALD, 900L));
        assertEquals(List.of(Material.EMERALD),
                rebuilt.stream().map(WorthEntry::material).toList());
    }

    @Test
    void classifierAllowsUsefulMultiCategoryMembership() {
        var goldenApple = WorthMaterialClassifier.categories(Material.GOLDEN_APPLE);
        assertTrue(goldenApple.contains(WorthCategory.FOOD));
        assertTrue(goldenApple.contains(WorthCategory.COMBAT));
        assertTrue(goldenApple.contains(WorthCategory.ALL));

        var sword = WorthMaterialClassifier.categories(Material.DIAMOND_SWORD);
        assertTrue(sword.contains(WorthCategory.COMBAT));
        assertFalse(sword.contains(WorthCategory.BLOCKS));

        var hopper = WorthMaterialClassifier.categories(Material.HOPPER);
        assertTrue(hopper.contains(WorthCategory.UTILITIES));
    }

    @Test
    void browseContextResetsPageWhenSelectionChanges() {
        WorthBrowseContext context = new WorthBrowseContext(
                "diamond", WorthCategory.ALL, WorthSort.BY_NAME, 4);

        assertEquals(0, context.withQuery("stone").page());
        assertEquals(0, context.withCategory(WorthCategory.BLOCKS).page());
        assertEquals(0, context.withSort(WorthSort.HIGHEST_PRICE).page());
        assertEquals(2, context.withPage(2).page());
        assertEquals(0, context.withPage(-1).page());
        assertThrows(IllegalArgumentException.class, () -> new WorthBrowseContext(
                "", WorthCategory.ALL, WorthSort.BY_NAME, -1));
    }

    @Test
    void defaultConfigShipsExactLayoutAndAdaptiveSearchContract() throws Exception {
        try (var stream = getClass().getClassLoader().getResourceAsStream("worth.yml")) {
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(
                    new InputStreamReader(stream, StandardCharsets.UTF_8));
            assertEquals(2, yaml.getInt("config-version"));
            assertEquals(46, yaml.getInt("gui.slots.search"));
            assertEquals(47, yaml.getInt("gui.slots.filter"));
            assertEquals(48, yaml.getInt("gui.slots.previous"));
            assertEquals(49, yaml.getInt("gui.slots.refresh"));
            assertEquals(50, yaml.getInt("gui.slots.next"));
            assertEquals(51, yaml.getInt("gui.slots.sort"));
            assertFalse(yaml.getBoolean("gui.items.filler.enabled"));
            assertFalse(yaml.getString("gui.items.filler.name").isBlank());
            assertEquals("DIALOG", yaml.getString("search-input.modern-java"));
            assertEquals("FORM", yaml.getString("search-input.bedrock"));
            assertEquals("SIGN", yaml.getString("search-input.legacy-java"));
            assertEquals("ANVIL", yaml.getString("search-input.fallback"));
            assertTrue(yaml.getStringList("gui.items.search.lore")
                    .stream().anyMatch(line -> line.contains("%query%")));
            assertTrue(yaml.getStringList("gui.items.search.lore")
                    .stream().anyMatch(line -> line.contains("%query-clear%")));
            assertFalse(yaml.getBoolean("sounds.open.enabled"));
            for (String cue : List.of(
                    "open", "navigate", "page-next", "page-previous",
                    "filter", "sort", "refresh", "back", "search", "success",
                    "failure")) {
                String root = "sounds." + cue;
                assertTrue(yaml.isBoolean(root + ".enabled"));
                assertFalse(yaml.getString(root + ".sound").isBlank());
                assertTrue(yaml.isDouble(root + ".volume"));
                assertTrue(yaml.isDouble(root + ".pitch"));
            }
        }
    }

    @Test
    void splitControlCuesFallBackToLegacyNavigate() throws Exception {
        YamlConfiguration yaml;
        try (var stream = getClass().getClassLoader()
                .getResourceAsStream("worth.yml")) {
            yaml = YamlConfiguration.loadConfiguration(new InputStreamReader(
                    stream, StandardCharsets.UTF_8));
        }
        for (String cue : List.of(
                "page-next", "page-previous", "filter", "sort", "refresh",
                "back")) {
            yaml.set("sounds." + cue, null);
        }

        WorthSounds sounds = WorthConfigLoader.sounds(yaml);

        assertSame(sounds.navigate(), sounds.pageNext());
        assertSame(sounds.navigate(), sounds.pagePrevious());
        assertSame(sounds.navigate(), sounds.filter());
        assertSame(sounds.navigate(), sounds.sort());
        assertSame(sounds.navigate(), sounds.refresh());
        assertSame(sounds.navigate(), sounds.back());
    }

    @Test
    void unshippedPresentationLeavesKeepTodaysTextAndCanBeOverridden() throws Exception {
        YamlConfiguration yaml;
        try (var stream = getClass().getClassLoader()
                .getResourceAsStream("worth.yml")) {
            yaml = YamlConfiguration.loadConfiguration(new InputStreamReader(
                    stream, StandardCharsets.UTF_8));
        }
        WorthGuiConfig defaults = WorthConfigLoader.gui(yaml);
        assertEquals("Type a search", defaults.searchPlaceholder());
        assertEquals("<green>●", defaults.selectedMark());
        assertEquals("<dark_gray>○", defaults.unselectedMark());

        yaml.set("gui.search-placeholder", "Zoek een item");
        yaml.set("gui.marks.selected", "&a*");
        yaml.set("gui.marks.unselected", "");
        WorthGuiConfig owned = WorthConfigLoader.gui(yaml);
        assertEquals("Zoek een item", owned.searchPlaceholder());
        assertEquals("&a*", owned.selectedMark());
        assertEquals("", owned.unselectedMark());

        yaml.set("gui.marks.selected", 5);
        assertThrows(java.io.IOException.class, () -> WorthConfigLoader.gui(yaml));
    }

    @Test
    void normalizationIsBoundedToPlainLookupVocabulary() {
        assertEquals("xp bottles", WorthConfigLoader.normalize("  XP__Bottles  "));
        assertEquals("golden apple", WorthConfigLoader.normalize("golden-apple"));
        assertEquals("", WorthConfigLoader.normalize(null));
    }

    private static SellPriceSnapshot snapshot(
            String fingerprint,
            Object... values
    ) {
        EnumMap<Material, MoneyAmount> prices = new EnumMap<>(Material.class);
        for (int index = 0; index < values.length; index += 2) {
            prices.put((Material) values[index],
                    MoneyAmount.ofCents((Long) values[index + 1]));
        }
        SellPriceSnapshot snapshot = mock(SellPriceSnapshot.class);
        when(snapshot.fingerprint()).thenReturn(fingerprint);
        when(snapshot.unitPrices()).thenReturn(prices);
        return snapshot;
    }
}
