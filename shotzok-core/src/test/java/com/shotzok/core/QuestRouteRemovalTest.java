package com.shotzok.core;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import com.shotzok.economy.sell.CompletedSellReceiptService;
import com.shotzok.economy.sell.ReadOnlyCompletedSellReceiptService;
import com.shotzok.economy.sell.SellPersistenceService;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

final class QuestRouteRemovalTest {

    @Test
    void coreRouterDoesNotClaimArchivedQuestCommands() throws ReflectiveOperationException {
        Field routesField = ShotzokCorePlugin.class.getDeclaredField("ROUTED_COMMANDS");
        routesField.setAccessible(true);
        Set<?> routes = (Set<?>) routesField.get(null);

        assertFalse(routes.contains("quest"));
        assertFalse(routes.contains("quests"));
        assertFalse(routes.contains("level"));
        assertFalse(routes.contains("rebirth"));
        assertTrue(routes.contains("challenges"));
        assertTrue(routes.contains("checkrank"));
        assertTrue(routes.contains("nightvision"));
        assertTrue(routes.contains("nv"));
    }

    @Test
    void guideMigrationAndGuardRejectStaleQuestCommands() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("menu.buttons.daily.command", "/quests");
        config.set("menu.buttons.challenges.command", "challenges");

        assertTrue(ShotzokGuidePlugin.removeArchivedQuestConfig(config));
        assertFalse(config.contains("menu.buttons.daily"));
        assertTrue(config.contains("menu.buttons.challenges"));
        assertTrue(ShotzokGuidePlugin.isArchivedQuestCommand("quest admin"));
        assertTrue(ShotzokGuidePlugin.isArchivedQuestCommand("/QUESTS"));
        assertFalse(ShotzokGuidePlugin.isArchivedQuestCommand("challenges"));
    }

    @Test
    void bundledPermissionsGuideAndRanksExposeNoQuestSurface() {
        YamlConfiguration paper = resource("paper-plugin.yml");
        YamlConfiguration guide = resource("guide.yml");
        YamlConfiguration ranks = resource("ranks.yml");

        assertFalse(paper.contains("permissions.advancementxp.quests"));
        assertFalse(paper.contains("permissions.advancementxp.admin.quests"));
        assertFalse(paper.contains("permissions.shotzokcore.quests.autoclaim"));
        assertTrue(paper.getBoolean(
                "permissions.shotzokcore.ranks.check.default"));
        assertTrue(ranks.getString("check-rank.permission", "")
                .equals("shotzokcore.ranks.check"));
        assertFalse(guide.getConfigurationSection("menu.buttons").getKeys(false).stream()
                .map(key -> guide.getString("menu.buttons." + key + ".command", ""))
                .anyMatch(ShotzokGuidePlugin::isArchivedQuestCommand));
        assertFalse(guide.contains("menu.buttons.levels"));
        assertFalse(ranks.getStringList("menu.ranks.survival-plus.lore").stream()
                .anyMatch(line -> line.toLowerCase(java.util.Locale.ROOT)
                        .contains("quest auto claim")));
    }

    @Test
    void publicCoreSurfaceCannotExposeMoneyOrChallengeMutationCapabilities() {
        java.util.Set<String> publicMethods = java.util.Arrays.stream(
                        ShotzokCorePlugin.class.getMethods())
                .map(java.lang.reflect.Method::getName)
                .collect(java.util.stream.Collectors.toSet());

        assertFalse(publicMethods.contains("moneyService"));
        assertFalse(publicMethods.contains("grantChallengeXp"));
        assertFalse(publicMethods.contains("applyChallengeXpAward"));
        assertFalse(publicMethods.contains("sendChallengeAwardFeedback"));

        CompletedSellReceiptService view =
                new ReadOnlyCompletedSellReceiptService(
                        mock(CompletedSellReceiptService.class));
        assertFalse(view instanceof SellPersistenceService);
        assertTrue(java.util.Arrays.stream(view.getClass().getInterfaces())
                .allMatch(type -> type == CompletedSellReceiptService.class));
    }

    private YamlConfiguration resource(String name) {
        InputStream input = getClass().getClassLoader().getResourceAsStream(name);
        assertTrue(input != null);
        return YamlConfiguration.loadConfiguration(
                new InputStreamReader(input, StandardCharsets.UTF_8));
    }
}
