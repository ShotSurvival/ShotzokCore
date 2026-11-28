package com.shotzok.freekeys;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class FreeKeysConfigMigrationTest {
    @Test void changesOnlyRecognizedGroupCopyAndStabilizes() {
        var config = new YamlConfiguration();
        config.set("messages.already-claimed", "&cYou or one of your linked accounts already claimed Free Keys.");
        config.set("menus.claims.claim-item.lore", List.of("owner text", "&7Protected accounts: &f%alt_accounts%"));
        config.set("menus.wizard.lore", List.of("&7Claim and alt protections still apply."));
        FreeKeysConfigMigration.migrate(config, new YamlConfiguration());
        assertEquals("&cYou already claimed Free Keys.", config.getString("messages.already-claimed"));
        assertEquals(List.of("owner text"), config.getStringList("menus.claims.claim-item.lore"));
        assertEquals(List.of("&7Duplicate-claim protections still apply."), config.getStringList("menus.wizard.lore"));
        String once = config.saveToString();
        FreeKeysConfigMigration.migrate(config, new YamlConfiguration());
        assertEquals(once, config.saveToString());
    }

    @Test void customAndDeletedValuesSurvive() {
        var config = new YamlConfiguration();
        config.set("messages.already-claimed", "owner message");
        config.set("menus.claims.claim-item.lore", List.of("owner text"));
        String before = config.saveToString();
        FreeKeysConfigMigration.migrate(config, new YamlConfiguration());
        assertEquals(before, config.saveToString());
        var empty = new YamlConfiguration();
        FreeKeysConfigMigration.migrate(empty, config);
        assertTrue(empty.getKeys(true).isEmpty());
    }
}
