package com.shotzok.adminpanel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.permissions.Permissible;
import org.junit.jupiter.api.Test;

final class AdminPanelQuestRemovalTest {

    @Test
    void removesQuestToolsAndWipeScopeButPreservesOtherAdminControls() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("messages.helper-quest", List.of("/quest admin"));
        config.set("menus.main.quests.enabled", true);
        config.set("menus.actions.quests.enabled", true);
        config.set("menus.quest-actions.title", "Quest Actions");
        config.set("menus.quest-items.title", "Quest Items");
        config.set("menus.wipe.scopes.quests.scope", "quests");
        config.set(
                "menus.wipe.scopes.all.lore",
                List.of("&7Homes, levels, quests, and settings."));
        config.set("menus.reload.buttons.levels.name", "&aLevels / Quests");
        config.set("menus.actions.levels.enabled", true);

        assertTrue(ShotzokAdminPanelPlugin.removeArchivedQuestConfig(config));
        assertFalse(config.contains("messages.helper-quest"));
        assertFalse(config.contains("menus.main.quests"));
        assertFalse(config.contains("menus.actions.quests"));
        assertFalse(config.contains("menus.quest-actions"));
        assertFalse(config.contains("menus.quest-items"));
        assertFalse(config.contains("menus.wipe.scopes.quests"));
        assertTrue(config.getBoolean("menus.actions.levels.enabled"));
        assertEquals("&aLevels", config.getString("menus.reload.buttons.levels.name"));
        assertEquals(
                List.of("&7Homes, levels, Challenges, and settings."),
                config.getStringList("menus.wipe.scopes.all.lore"));
    }

    @Test
    void removesRetiredDailyQuestDataButtonButKeepsWorkingDataButtons() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("menus.data-actions.buttons.quests.scope", "quests");
        config.set("menus.data-actions.buttons.homes.scope", "homes");
        config.set("menus.data-actions.buttons.full.scope", "full");

        assertTrue(ShotzokAdminPanelPlugin.removeArchivedQuestConfig(config));
        assertFalse(config.contains("menus.data-actions.buttons.quests"));
        assertEquals("homes", config.getString("menus.data-actions.buttons.homes.scope"));
        assertEquals("full", config.getString("menus.data-actions.buttons.full.scope"));
        assertFalse(ShotzokAdminPanelPlugin.removeArchivedQuestConfig(config));
    }

    @Test
    void wipeScopesRequireTheWipePermissionAndUnknownScopesAreNeverOffered() {
        Permissible staff = mock(Permissible.class);
        Permissible wiper = mock(Permissible.class);
        when(wiper.hasPermission("shotzokcore.adminpanel.wipe")).thenReturn(true);

        assertTrue(ShotzokAdminPanelPlugin.mayResetScope(staff, "homes"));
        assertTrue(ShotzokAdminPanelPlugin.mayResetScope(staff, "Settings"));
        assertFalse(ShotzokAdminPanelPlugin.mayResetScope(staff, "all"));
        assertFalse(ShotzokAdminPanelPlugin.mayResetScope(staff, "full"));
        assertTrue(ShotzokAdminPanelPlugin.mayResetScope(wiper, "all"));
        assertTrue(ShotzokAdminPanelPlugin.mayResetScope(wiper, " FULL "));
        assertFalse(ShotzokAdminPanelPlugin.mayResetScope(wiper, "quests"));
        assertFalse(ShotzokAdminPanelPlugin.mayResetScope(wiper, null));
    }

    @Test
    void bundledAdminPanelHasNoQuestControls() {
        InputStream input = getClass().getClassLoader().getResourceAsStream("admin-panel.yml");
        assertTrue(input != null);
        YamlConfiguration config = YamlConfiguration.loadConfiguration(
                new InputStreamReader(input, StandardCharsets.UTF_8));

        assertFalse(config.contains("messages.helper-quest"));
        assertFalse(config.contains("menus.main.quests"));
        assertFalse(config.contains("menus.actions.quests"));
        assertFalse(config.contains("menus.quest-actions"));
        assertFalse(config.contains("menus.quest-items"));
        assertFalse(config.contains("menus.wipe.scopes.quests"));
    }

    @Test
    void publicMigrationCannotModifyLegacyAuthenticationAuthority() {
        YamlConfiguration config = new YamlConfiguration();
        config.set(
                "security.allowed-staff-uuids",
                List.of("00000000-0000-0000-0000-000000000001"));
        config.set("security.allowed-staff", List.of("OwnerName"));
        config.set(
                "security.reset-keys.00000000-0000-0000-0000-000000000001",
                "private-reset-token");
        config.set(
                "staff.00000000-0000-0000-0000-000000000001.salt",
                "private-salt");
        config.set(
                "staff.00000000-0000-0000-0000-000000000001.hash",
                "private-hash");
        config.set("messages.helper-quest", List.of("remove-public-copy"));

        ShotzokAdminPanelPlugin.migratePublicConfig(
                config,
                new YamlConfiguration());

        assertEquals(
                List.of("00000000-0000-0000-0000-000000000001"),
                config.getStringList("security.allowed-staff-uuids"));
        assertEquals(
                List.of("OwnerName"),
                config.getStringList("security.allowed-staff"));
        assertEquals(
                "private-reset-token",
                config.getString(
                        "security.reset-keys.00000000-0000-0000-0000-000000000001"));
        assertEquals(
                "private-salt",
                config.getString(
                        "staff.00000000-0000-0000-0000-000000000001.salt"));
        assertEquals(
                "private-hash",
                config.getString(
                        "staff.00000000-0000-0000-0000-000000000001.hash"));
        assertFalse(config.contains("messages.helper-quest"));
    }
}
