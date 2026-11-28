package com.shotzok.ranks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.core.StrictYamlConfigLoader;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

final class RanksQuestRemovalTest {
    private static final String LORE_PATH =
            "menu.ranks.survival-plus.lore";

    @Test
    void exactHistoricalPerkLoreMigratesOnceWithMarker() throws Exception {
        YamlConfiguration defaults = bundledDefaults();
        List<String> historical = new ArrayList<>(
                ShotzokRanksPlugin.LEGACY_SURVIVAL_PLUS_LORE);
        YamlConfiguration config = new YamlConfiguration();
        config.set(LORE_PATH, historical);

        assertTrue(ShotzokRanksPlugin.migrateSurvivalPlusPerks(
                config,
                defaults));
        assertEquals(defaults.getStringList(LORE_PATH),
                config.getStringList(LORE_PATH));
        assertEquals(
                1,
                config.getInt(ShotzokRanksPlugin.PERK_MIGRATION_MARKER));
        assertFalse(ShotzokRanksPlugin.migrateSurvivalPlusPerks(
                config,
                defaults));
    }

    @Test
    void customPerkLoreIsNeverNormalizedOrMarked() throws Exception {
        YamlConfiguration defaults = bundledDefaults();
        List<String> custom = List.of(
                "&7Owner copy",
                "&f- &eQuest auto claim",
                "&f- &eCustom perk");
        YamlConfiguration config = new YamlConfiguration();
        config.set(LORE_PATH, custom);

        assertFalse(ShotzokRanksPlugin.migrateSurvivalPlusPerks(
                config,
                defaults));
        assertEquals(custom, config.getStringList(LORE_PATH));
        assertFalse(config.contains(
                ShotzokRanksPlugin.PERK_MIGRATION_MARKER));
    }

    @Test
    void deliberatelyDeletedPerkLoreIsNeverReintroduced()
            throws Exception {
        YamlConfiguration config = new YamlConfiguration();

        assertFalse(ShotzokRanksPlugin.migrateSurvivalPlusPerks(
                config,
                bundledDefaults()));
        assertFalse(config.contains(LORE_PATH));
        assertFalse(config.contains(
                ShotzokRanksPlugin.PERK_MIGRATION_MARKER));
    }

    @Test
    void exactOldLayoutMigratesOnceButCustomLayoutDoesNot()
            throws Exception {
        YamlConfiguration exactOld = new YamlConfiguration();
        exactOld.set("menu.ranks.survival-plus.slot", 13);
        exactOld.set("menu.ranks.creator.slot", 15);

        assertTrue(ShotzokRanksPlugin.migrateOldRankLayout(exactOld));
        assertEquals(12,
                exactOld.getInt("menu.ranks.survival-plus.slot"));
        assertEquals(14, exactOld.getInt("menu.ranks.creator.slot"));
        assertEquals(1, exactOld.getInt(
                ShotzokRanksPlugin.LAYOUT_MIGRATION_MARKER));
        assertFalse(ShotzokRanksPlugin.migrateOldRankLayout(exactOld));

        YamlConfiguration custom = new YamlConfiguration();
        custom.set("menu.ranks.survival-plus.slot", 13);
        custom.set("menu.ranks.creator.slot", 16);
        assertFalse(ShotzokRanksPlugin.migrateOldRankLayout(custom));
        assertEquals(13,
                custom.getInt("menu.ranks.survival-plus.slot"));
        assertEquals(16, custom.getInt("menu.ranks.creator.slot"));
        assertFalse(custom.contains(
                ShotzokRanksPlugin.LAYOUT_MIGRATION_MARKER));
    }

    @Test
    void invalidMigrationMarkerFailsClosed() throws Exception {
        YamlConfiguration config = new YamlConfiguration();
        config.set(ShotzokRanksPlugin.PERK_MIGRATION_MARKER, "invalid");

        assertThrows(
                IOException.class,
                () -> ShotzokRanksPlugin.migrateSurvivalPlusPerks(
                        config,
                        bundledDefaults()));
    }

    private YamlConfiguration bundledDefaults() throws Exception {
        try (InputStream input = getClass().getResourceAsStream(
                "/ranks.yml")) {
            if (input == null) {
                throw new IOException("Missing ranks.yml test resource.");
            }
            String raw = new String(
                    input.readAllBytes(),
                    StandardCharsets.UTF_8);
            return StrictYamlConfigLoader.parse(
                    "bundled ranks.yml",
                    raw).yaml();
        }
    }
}
