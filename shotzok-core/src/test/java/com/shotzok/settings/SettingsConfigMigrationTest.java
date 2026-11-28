package com.shotzok.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.ArrayList;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

final class SettingsConfigMigrationTest {

    @Test
    void migratesLegacyTwoStateCategoryColors() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("dialog.category-format", "&7%label%:");
        config.set("dialog.expanded-category-format", "&e%label%:");

        assertTrue(ShotzokSettingsPlugin.migrateLegacyCategoryColors(config));
        assertEquals("&f%label%:", config.getString("dialog.category-format"));
        assertEquals("&a%label%:", config.getString("dialog.expanded-category-format"));
    }

    @Test
    void preservesOwnerColorsAfterThreeStateConfigExists() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("dialog.category-format", "&f%label%:");
        config.set("dialog.inactive-category-format", "&7%label%:");
        config.set("dialog.expanded-category-format", "&e%label%:");

        assertFalse(ShotzokSettingsPlugin.migrateLegacyCategoryColors(config));
        assertEquals("&f%label%:", config.getString("dialog.category-format"));
        assertEquals("&7%label%:", config.getString("dialog.inactive-category-format"));
        assertEquals("&e%label%:", config.getString("dialog.expanded-category-format"));
    }

    @Test
    void bundledConfigEnablesTheTpaMessageMasterSwitchByDefault() {
        InputStream input = getClass().getClassLoader().getResourceAsStream("settings.yml");
        assertTrue(input != null);
        YamlConfiguration config = YamlConfiguration.loadConfiguration(
                new InputStreamReader(input, StandardCharsets.UTF_8));

        assertTrue(config.getBoolean("defaults.tpa-chat-messages"));
        assertTrue(config.getBoolean("defaults.payment-chat-messages"));
        assertEquals("Payment Chat Messages",
                config.getString("settings.payment-chat-messages.label"));
        assertTrue(config.getStringList("settings-categories.economy.settings")
                .contains("payment-chat-messages"));
        assertEquals("TPA Chat Messages", config.getString("settings.tpa-chat-messages.label"));
        assertTrue(config.getStringList("settings-categories.tpa.settings")
                .contains("tpa-chat-messages"));
        assertTrue(config.getBoolean("defaults.scoreboard-kills"));
        assertTrue(config.getBoolean("defaults.scoreboard-deaths"));
        assertEquals("Kills Line",
                config.getString("settings.scoreboard-kills.label"));
        assertEquals("Deaths Line",
                config.getString("settings.scoreboard-deaths.label"));
        assertEquals(260, config.getInt("dialog.button-width"));
        assertFalse(config.contains("defaults.join-leave-messages"));
        assertFalse(config.contains("settings.join-leave-messages"));
        assertFalse(config.getStringList("settings-categories.chat.settings")
                .contains("join-leave-messages"));
    }

    @Test
    void combatScoreboardMigrationAddsTemplatesToExistingServersOnce() {
        YamlConfiguration defaults = bundled();
        YamlConfiguration current = new YamlConfiguration();
        current.set("settings-categories.scoreboard.settings", List.of(
                "scoreboard", "scoreboard-keys", "scoreboard-money",
                "scoreboard-playtime", "scoreboard-ping"));

        assertTrue(ShotzokSettingsPlugin.applyCombatScoreboardMigration(
                current, defaults));
        assertEquals("&#FF0000🗡 &fKills &#FF0000%value%",
                current.getString("settings.scoreboard-kills.line"));
        assertEquals("&#FF4800☠ &fDeaths &#FF4800%value%",
                current.getString("settings.scoreboard-deaths.line"));
        assertEquals(List.of(
                        "scoreboard", "scoreboard-keys", "scoreboard-money",
                        "scoreboard-kills", "scoreboard-deaths",
                        "scoreboard-playtime", "scoreboard-ping"),
                current.getStringList(
                        "settings-categories.scoreboard.settings"));
        assertFalse(ShotzokSettingsPlugin.applyCombatScoreboardMigration(
                current, defaults));
    }

    @Test
    void auctionSettingsMigrationMovesPreferencesIntoEconomyCategory() {
        YamlConfiguration defaults = bundled();
        YamlConfiguration current = bundled();
        current.set("settings.auction-purchase-confirmation", null);
        current.set("settings.auction-sounds", null);
        current.set("settings.auction-sold-notifications", null);
        current.set("settings-categories.economy.lore", List.of("&7Payment privacy."));
        current.set("settings-categories.economy.settings", List.of("receive-payments"));
        current.set("settings-categories.auction-house.label", "Auction House");
        current.set("settings-categories.auction-house.settings", List.of(
                "auction-purchase-confirmation",
                "auction-sounds",
                "auction-sold-notifications"));
        current.set(
                "fallback-gui.category-slots",
                List.of(10, 11, 12, 13, 14, 15, 16, 19));

        assertTrue(ShotzokSettingsPlugin.applyAuctionSettingsMigration(
                current, defaults));
        assertEquals(
                List.of(
                        "receive-payments",
                        "auction-purchase-confirmation",
                        "auction-sounds",
                        "auction-sold-notifications"),
                current.getStringList("settings-categories.economy.settings"));
        assertFalse(current.contains("settings-categories.auction-house"));
        assertEquals(
                List.of("&7Payments and auctions."),
                current.getStringList("settings-categories.economy.lore"));
        assertEquals(
                List.of(10, 11, 12, 13, 14, 15, 16),
                current.getIntegerList("fallback-gui.category-slots"));
        assertFalse(current.contains("settings.auction-shulker-preview"));
    }

    @Test
    void auctionSettingsMigrationPreservesCustomCategoryEntriesAndSlots() {
        YamlConfiguration defaults = bundled();
        YamlConfiguration current = bundled();
        current.set("settings-categories.economy.settings", List.of(
                "receive-payments", "auction-sounds"));
        current.set("settings-categories.auction-house.settings", List.of(
                "auction-purchase-confirmation", "owner-custom-setting"));
        current.set("settings-categories.chat.settings", List.of(
                "public-chat", "auction-sold-notifications"));
        current.set("fallback-gui.category-slots", List.of(2, 3, 4));

        assertTrue(ShotzokSettingsPlugin.applyAuctionSettingsMigration(
                current, defaults));
        assertEquals(
                List.of(
                        "receive-payments",
                        "auction-sounds",
                        "auction-purchase-confirmation",
                        "auction-sold-notifications",
                        "owner-custom-setting"),
                current.getStringList("settings-categories.economy.settings"));
        assertEquals(
                List.of("public-chat"),
                current.getStringList("settings-categories.chat.settings"));
        assertFalse(current.contains("settings-categories.auction-house"));
        assertEquals(
                List.of(2, 3, 4),
                current.getIntegerList("fallback-gui.category-slots"));
        assertFalse(ShotzokSettingsPlugin.applyAuctionSettingsMigration(
                current, defaults));
    }

    @Test
    void removesOnlyArchivedQuestSettingsAndRoutes() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("defaults.quest-auto-claim", false);
        config.set("settings.quest-auto-claim.label", "Quest Auto Claim");
        config.set(
                "settings-categories.general.settings",
                List.of("mob-targeting", "quest-auto-claim", "challenge-auto-claim"));
        config.set("main-menu.buttons.quests.command", "/quests __menu");
        config.set("main-menu.buttons.challenges.command", "challenges");

        assertTrue(ShotzokSettingsPlugin.removeArchivedQuestConfig(config));
        assertFalse(config.contains("defaults.quest-auto-claim"));
        assertFalse(config.contains("settings.quest-auto-claim"));
        assertEquals(
                List.of("mob-targeting", "challenge-auto-claim"),
                config.getStringList("settings-categories.general.settings"));
        assertFalse(config.contains("main-menu.buttons.quests"));
        assertEquals(
                "challenges",
                config.getString("main-menu.buttons.challenges.command"));
    }

    @Test
    void staleQuestCommandsAreDefensivelyRejected() {
        assertTrue(MainMenuService.isArchivedQuestCommand("quest"));
        assertTrue(MainMenuService.isArchivedQuestCommand("/QuEsTs admin"));
        assertFalse(MainMenuService.isArchivedQuestCommand("challenges"));
        assertFalse(MainMenuService.isArchivedQuestCommand("request"));
    }

    @Test
    void economyUiMigrationReordersOnlyGeneratedScoreboardOrder() {
        YamlConfiguration defaults = bundled();
        assertEquals(List.of(
                        "scoreboard", "scoreboard-money", "scoreboard-keys",
                        "scoreboard-kills", "scoreboard-deaths",
                        "scoreboard-playtime", "scoreboard-ping"),
                defaults.getStringList("settings-categories.scoreboard.settings"));
        YamlConfiguration generated = new YamlConfiguration();
        generated.set("main-menu.fallback-gui.size", 36);
        generated.set("settings-categories.scoreboard.settings", List.of(
                "scoreboard", "scoreboard-money", "scoreboard-keys",
                "scoreboard-rebirth", "scoreboard-level",
                "scoreboard-playtime", "scoreboard-ping"));

        assertTrue(ShotzokSettingsPlugin.applyEconomyUiMigration(
                generated, defaults, ignored -> { }));
        assertEquals(List.of(
                        "scoreboard", "scoreboard-money", "scoreboard-keys",
                        "scoreboard-kills", "scoreboard-deaths",
                        "scoreboard-playtime", "scoreboard-ping"),
                generated.getStringList("settings-categories.scoreboard.settings"));

        YamlConfiguration custom = new YamlConfiguration();
        custom.set("main-menu.fallback-gui.size", 36);
        List<String> ownerOrder = List.of(
                "scoreboard", "scoreboard-ping", "scoreboard-money", "scoreboard-keys");
        custom.set("settings-categories.scoreboard.settings", ownerOrder);
        ShotzokSettingsPlugin.applyEconomyUiMigration(custom, defaults, ignored -> { });
        assertEquals(ownerOrder,
                custom.getStringList("settings-categories.scoreboard.settings"));
    }

    @Test
    void economyUiMigrationAddsMenuButtonsWithoutOverwritingOccupiedSlots() {
        YamlConfiguration defaults = bundled();
        YamlConfiguration current = new YamlConfiguration();
        current.set("main-menu.fallback-gui.size", 36);
        current.set("main-menu.buttons.owner.command", "owner");
        current.set("main-menu.buttons.owner.slot", 15);
        List<String> warnings = new ArrayList<>();

        assertTrue(ShotzokSettingsPlugin.applyEconomyUiMigration(
                current, defaults, warnings::add));
        assertEquals(15, current.getInt("main-menu.buttons.owner.slot"));
        assertTrue(current.contains("main-menu.buttons.auction"));
        assertTrue(current.contains("main-menu.buttons.sell"));
        assertFalse(current.getInt("main-menu.buttons.auction.slot") == 15);
        assertEquals(25, current.getInt("main-menu.buttons.sell.slot"));
        assertFalse(warnings.isEmpty());

        current.set("main-menu.buttons.auction", null);
        current.set("config-migrations.economy-ui", 1);
        assertFalse(current.contains("main-menu.buttons.auction"));
    }

    @Test
    void reviewedMenuMigrationCanAddRtpWithoutOverwritingOwnerSlots() {
        YamlConfiguration defaults = bundled();
        YamlConfiguration current = new YamlConfiguration();
        current.set("main-menu.fallback-gui.size", 36);
        current.set("main-menu.buttons.owner.command", "owner");
        current.set("main-menu.buttons.owner.slot", 28);

        assertTrue(ShotzokSettingsPlugin.addMainMenuButton(
                current, defaults, "rtp", ignored -> { }));
        assertEquals(28, current.getInt("main-menu.buttons.owner.slot"));
        assertTrue(current.contains("main-menu.buttons.rtp"));
        assertFalse(current.getInt("main-menu.buttons.rtp.slot") == 28);
    }

    @Test
    void everyMenuAwareRouteUsesOneCanonicalContextMarker() {
        assertEquals("ah __menu", MainMenuService.menuAwareCommand("ah"));
        assertEquals("ah __menu pearls", MainMenuService.menuAwareCommand("ah pearls"));
        assertEquals("sell __menu", MainMenuService.menuAwareCommand("sell"));
        assertEquals("challenges __menu",
                MainMenuService.menuAwareCommand("challenges"));
        assertEquals("keyshop __menu", MainMenuService.menuAwareCommand("keyshop"));
        assertEquals("ah __menu", MainMenuService.menuAwareCommand("ah __menu"));
        assertEquals("sell __menu", MainMenuService.menuAwareCommand("sell __menu"));
        assertEquals("unknown", MainMenuService.menuAwareCommand("unknown"));
    }

    private static YamlConfiguration bundled() {
        InputStream input = SettingsConfigMigrationTest.class.getClassLoader()
                .getResourceAsStream("settings.yml");
        assertTrue(input != null);
        return YamlConfiguration.loadConfiguration(
                new InputStreamReader(input, StandardCharsets.UTF_8));
    }
}
