package com.shotzok.settings;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class RetiredAltMenuTest {
    @Test void oldOwnerButtonsDisappearWithoutEditingTheirConfiguration() {
        var config = new YamlConfiguration();
        config.set("main-menu.buttons.custom-alt.command", "/shotzokcore:alts __menu");
        config.set("main-menu.buttons.kept.command", "spawn");
        var plugin = mock(ShotzokSettingsPlugin.class);
        when(plugin.getConfig()).thenReturn(config);
        String before = config.saveToString();
        assertEquals(List.of("spawn"), new MainMenuService(plugin).buttons().stream().map(MainMenuButton::command).toList());
        assertEquals(before, config.saveToString());
    }

    @Test void retiredCommandsCoverAliasesAndNamespacedRoutesOnly() {
        for (String command : List.of("alt", "alts", "/ALT status", "shotzokcore:alt", "/shotzokcore:alts __menu")) {
            assertTrue(MainMenuService.isRetiredAltCommand(command));
        }
        assertFalse(MainMenuService.isRetiredAltCommand("salt"));
        assertFalse(MainMenuService.isRetiredAltCommand("another:alt"));
        assertFalse(MainMenuService.isRetiredAltCommand(null));
    }

    /** The pause-screen bootstrapper filters with this same predicate. */
    @Test void theSharedMenuFilterCoversEveryRetiredFamily() {
        for (String command : List.of("alt", "/shotzokcore:alts __menu", "quests", "level", "rebirth")) {
            assertTrue(MainMenuService.isRetiredMenuCommand(command), command);
        }
        for (String command : List.of("spawn", "tpa", "home __menu", "")) {
            assertFalse(MainMenuService.isRetiredMenuCommand(command), command);
        }
    }
}
