package com.shotzok.keyshop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class KeyShopConfigMigrationTest {
    @Test
    void versionOneReceivesTimedGearExactlyOnce() throws Exception {
        YamlConfiguration defaults = defaults();
        YamlConfiguration owner = defaults();
        owner.set("config-version", null);
        owner.set("timed-gear", null);

        ShotzokKeyShopPlugin.migrate(owner, defaults);

        assertEquals(ShotzokKeyShopPlugin.LATEST_CONFIG_VERSION,
                owner.getInt("config-version"));
        assertTrue(owner.getBoolean("timed-gear.expiry-line.enabled"));
        assertTrue(owner.contains("timed-gear.shop-notice.block-format"));

        owner.set("timed-gear.expiry-line.format", null);
        ShotzokKeyShopPlugin.migrate(owner, defaults);
        assertFalse(owner.contains("timed-gear.expiry-line.format"),
                "an owner deletion after migration must stay deleted");
    }

    private static YamlConfiguration defaults() throws Exception {
        try (var input = KeyShopConfigMigrationTest.class.getClassLoader()
                .getResourceAsStream("keyshop.yml")) {
            if (input == null) {
                throw new IllegalStateException("Missing keyshop.yml test resource.");
            }
            return YamlConfiguration.loadConfiguration(
                    new InputStreamReader(input, StandardCharsets.UTF_8));
        }
    }
}
