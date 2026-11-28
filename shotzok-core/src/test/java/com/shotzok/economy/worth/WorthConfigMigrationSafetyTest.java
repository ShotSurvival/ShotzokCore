package com.shotzok.economy.worth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class WorthConfigMigrationSafetyTest {
    @Test
    void acceptsAccidentallyReleasedVersionThreeWithoutRewriting()
            throws Exception {
        YamlConfiguration defaults = bundled();
        YamlConfiguration current = clone(defaults);
        current.set("config-version", 3);
        current.set("sounds.filter", null);
        String before = current.saveToString();

        WorthConfigLoader.migrate(current, defaults);

        assertEquals(before, current.saveToString());
        current.set("config-version", 4);
        assertThrows(
                java.io.IOException.class,
                () -> WorthConfigLoader.migrate(current, defaults));
    }

    @Test
    void versionOneAddsOnlySoundDefaultsAndPreservesOwnerSearchData()
            throws Exception {
        YamlConfiguration defaults = bundled();
        YamlConfiguration current = clone(defaults);
        current.set("config-version", 1);
        current.set("sounds.navigate", null);
        current.set("search.aliases.owner", "STONE");
        current.set("gui.price-lore", "Owner price copy");

        WorthConfigLoader.migrate(current, defaults);

        assertEquals(2, current.getInt("config-version"));
        assertTrue(current.isConfigurationSection("sounds.navigate"));
        assertEquals("STONE", current.getString("search.aliases.owner"));
        assertEquals("Owner price copy", current.getString("gui.price-lore"));
    }

    @Test
    void currentVersionNeverRestoresOwnerDeletedSoundOrAlias() throws Exception {
        YamlConfiguration defaults = bundled();
        YamlConfiguration current = clone(defaults);
        current.set("sounds.navigate", null);
        String alias = current.getConfigurationSection("search.aliases")
                .getKeys(false).iterator().next();
        current.set("search.aliases." + alias, null);
        String before = current.saveToString();

        WorthConfigLoader.migrate(current, defaults);

        assertEquals(before, current.saveToString());
        assertFalse(current.contains("sounds.navigate"));
        assertFalse(current.contains("search.aliases." + alias));
    }


    private static YamlConfiguration clone(YamlConfiguration source)
            throws Exception {
        YamlConfiguration result = new YamlConfiguration();
        result.loadFromString(source.saveToString());
        return result;
    }

    private static YamlConfiguration bundled() throws Exception {
        try (InputStream stream = WorthConfigMigrationSafetyTest.class
                .getClassLoader().getResourceAsStream(
                        WorthConfigLoader.RESOURCE_NAME)) {
            if (stream == null) {
                throw new IllegalStateException("Bundled worth config is missing.");
            }
            return YamlConfiguration.loadConfiguration(
                    new InputStreamReader(stream, StandardCharsets.UTF_8));
        }
    }
}
