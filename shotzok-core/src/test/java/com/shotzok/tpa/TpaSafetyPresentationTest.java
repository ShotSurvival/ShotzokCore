package com.shotzok.tpa;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class TpaSafetyPresentationTest {
    @Test
    void safeDestinationAddsNoAcceptLore() {
        assertEquals("", TpaSafetyPresentation.acceptWarning(true, "Clear destination", "UNSAFE: %reason%"));
    }

    @Test
    void unsafeDestinationAddsReasonToAcceptLore() {
        assertEquals("UNSAFE: Lava", TpaSafetyPresentation.acceptWarning(false, "Lava", "UNSAFE: %reason%"));
    }

    @Test
    void exactLegacyDestinationLoreMovesToSafetyWarningPlaceholder() {
        YamlConfiguration config = new YamlConfiguration();
        config.set(
                "incoming-confirm-gui.confirm-item.lore",
                List.of("&7Destination: %safety%", "", "&eClick to accept."));

        assertTrue(ShotzokTpaPlugin.migrateSafetyToAcceptLore(config));
        assertEquals(
                List.of("%safety_warning%", "", "&eClick to accept."),
                config.getStringList(
                        "incoming-confirm-gui.confirm-item.lore"));
    }

    @Test
    void deliberatelyRemovedSafetyWarningIsNotRestored() {
        YamlConfiguration config = new YamlConfiguration();
        config.set(
                "incoming-confirm-gui.confirm-item.lore",
                List.of("&7Owner intentionally removed warning copy"));

        assertFalse(ShotzokTpaPlugin.migrateSafetyToAcceptLore(config));
        assertEquals(
                List.of("&7Owner intentionally removed warning copy"),
                config.getStringList(
                        "incoming-confirm-gui.confirm-item.lore"));
    }

    @Test
    void absentSafetyLoreRemainsAbsent() {
        YamlConfiguration config = new YamlConfiguration();

        assertFalse(ShotzokTpaPlugin.migrateSafetyToAcceptLore(config));
        assertFalse(config.contains(
                "incoming-confirm-gui.confirm-item.lore"));
    }
}
