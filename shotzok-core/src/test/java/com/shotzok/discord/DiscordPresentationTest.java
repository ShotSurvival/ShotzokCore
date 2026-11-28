package com.shotzok.discord;

import java.nio.file.*;
import java.util.*;
import com.shotzok.core.StrictYamlConfigLoader;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DiscordPresentationTest {
    static DiscordConfig config() throws Exception { return DiscordConfig.load(Path.of("src/main/resources/discord.yml")); }
    @Test void auctionFieldsBudgetLongPlayerTextAndPreserveLegacyOwnerLayout() throws Exception {
        var yaml = StrictYamlConfigLoader.load(Path.of("src/main/resources/discord.yml")).yaml();
        var values = Map.of("id", "Page 1 of 3", "query", "@everyone **query**", "entries", "Owner's legacy list");
        var row = Map.of("item", "@everyone **fake**".repeat(1000), "quantity", "64", "price", "$1k", "seller", "bad_name".repeat(2000), "time_left", "5m");
        var embed = new DiscordRenderer(DiscordConfig.read(yaml)).auctionEmbed(values, Collections.nCopies(15, row));
        assertEquals(15, embed.getFields().size());
        assertTrue(embed.getLength() <= 6000);
        assertTrue(embed.getDescription().contains("@\u200beveryone"));
        for (var field : embed.getFields()) {
            assertTrue(field.getName().length() <= 256); assertTrue(field.getValue().length() <= 1024);
            assertTrue(field.getValue().startsWith("**$1k**"));
            assertTrue(field.getName().contains("\\*\\*fake\\*\\*"));
        }
        yaml.set("embeds.auction.listing", null);
        yaml.set("embeds.auction.description", "%entries%");
        yaml.set("auction-page-size", null);
        var legacy = DiscordConfig.read(yaml);
        assertEquals(10, legacy.auctionPageSize());
        embed = new DiscordRenderer(legacy).auctionEmbed(values, List.of(row));
        assertTrue(embed.getFields().isEmpty()); assertEquals("Owner's legacy list", embed.getDescription());
        yaml.set("auction-page-size", 16);
        assertThrows(IllegalArgumentException.class, () -> DiscordConfig.read(yaml));
    }
    @Test void roleMappingsAreOptInAndRejectAmbiguousOrInvalidAuthority() throws Exception {
        var yaml = StrictYamlConfigLoader.load(Path.of("src/main/resources/discord.yml")).yaml();
        assertFalse(DiscordConfig.read(yaml).bool("role-sync.enabled"));
        assertTrue(DiscordConfig.read(yaml).roleMappings().isEmpty());
        yaml.set("role-sync.mappings.survival-plus.role-id", "123456789012345678");
        assertEquals("group.survival-plus", DiscordConfig.read(yaml).roleMappings().getFirst().permission());
        yaml.set("role-sync.mappings.duplicate.role-id", "123456789012345678");
        yaml.set("role-sync.mappings.duplicate.permission", "group.staff");
        assertThrows(IllegalArgumentException.class, () -> DiscordConfig.read(yaml));
        yaml.set("role-sync.mappings.duplicate", null);
        yaml.set("role-sync.mappings.survival-plus.permission", "");
        assertThrows(IllegalArgumentException.class, () -> DiscordConfig.read(yaml));
        yaml.set("role-sync", null);
        assertFalse(DiscordConfig.read(yaml).bool("role-sync.enabled"));
        assertEquals(60, DiscordConfig.read(yaml).roleSyncInterval());
    }
    @Test void commandsIncludePublicBalancesAndStaffCasesButNoChallenges() throws Exception {
        var definitions = DiscordCommands.commandDefinitions(config());
        assertEquals(Set.of("profile", "balance", "keys", "server", "online", "top", "events", "myreports", "help", "link", "unlink", "case", "auction", "staff", "watch", "notifications", "Report message"),
                definitions.stream().map(command -> command.getName()).collect(java.util.stream.Collectors.toSet()));
        definitions.forEach(command -> assertDoesNotThrow(command::toData));
        var link = (net.dv8tion.jda.api.interactions.commands.build.SlashCommandData) definitions.stream().filter(command -> command.getName().equals("link")).findFirst().orElseThrow();
        assertEquals(5, link.getOptions().get(0).getMinLength());
        assertEquals(5, link.getOptions().get(0).getMaxLength());
    }
    @Test void olderOwnerConfigGetsSafeFeatureDefaultsWithoutRestoringItsFile() throws Exception {
        var yaml = StrictYamlConfigLoader.load(Path.of("src/main/resources/discord.yml")).yaml();
        yaml.set("features", null);
        yaml.set("commands.watch", null);
        yaml.set("commands.notifications", null);
        yaml.set("commands.report-message", null);
        var old = DiscordConfig.read(yaml);
        assertTrue(old.feature("auction-watchlists"));
        assertTrue(old.feature("message-reports"));
        assertTrue(DiscordCommands.commandDefinitions(old).stream().anyMatch(command -> command.getName().equals("Report message")));
        yaml.set("features.message-reports", false);
        assertFalse(DiscordCommands.commandDefinitions(DiscordConfig.read(yaml)).stream().anyMatch(command -> command.getName().equals("Report message")));
    }
    @Test void minecraftCodeIsVisibleAndCopiesOnlyItsFiveLetters() throws Exception {
        var message = ShotzokDiscordModule.linkCodeMessage(config(), "ABCDE");
        assertEquals(net.kyori.adventure.text.event.ClickEvent.copyToClipboard("ABCDE"), message.clickEvent());
        assertNotNull(message.hoverEvent());
        String visible = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(message);
        assertTrue(visible.contains("ABCDE")); assertTrue(visible.contains("/link"));
        assertFalse(visible.contains("confirm"));
    }
    @Test void profileExposesMoneyAndKeysAndEscapesUserControlledMarkdown() throws Exception {
        var renderer = new DiscordRenderer(config());
        var embed = renderer.embed("profile", Map.of("player", "@everyone **fake**", "money", "$1,000", "keys", "53", "id", "test"));
        assertTrue(embed.getTitle().contains("@\u200beveryone")); assertTrue(embed.getTitle().contains("\\*\\*"));
        assertEquals("$1,000", embed.getFields().get(0).getValue()); assertEquals("53", embed.getFields().get(1).getValue());
    }
    @Test void unlinkIsAShortClickableConfirmationWithItsTokenHidden() throws Exception {
        String token = UUID.randomUUID().toString();
        var message = ShotzokDiscordModule.unlinkConfirmationMessage(config(), token);
        assertEquals(net.kyori.adventure.text.event.ClickEvent.runCommand("/discord unlink " + token), message.clickEvent());
        assertNotNull(message.hoverEvent());
        String visible = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(message);
        assertEquals("[Unlink Discord account]", visible);
        assertFalse(visible.contains(token));
    }
    @Test void longCaseInputStaysWithinDiscordEmbedLimits() throws Exception {
        var values = new HashMap<String, String>();
        for (String key : List.of("summary", "players", "evidence", "location", "category", "assigned", "value", "hold")) values.put(key, "x".repeat(12_000));
        var embed = new DiscordRenderer(config()).caseEmbed(new DiscordCase("dupe", "123", 5, "OPEN", values, List.of()));
        assertTrue(embed.getLength() <= 6000); assertTrue(embed.getDescription().length() <= 4096);
        assertTrue(embed.getFields().stream().allMatch(field -> field.getValue().length() <= 1024));
    }
    @Test void statusColoursAndCopyAreConfigurableAndOldConfigsKeepTheirServerTemplate() throws Exception {
        var yaml = StrictYamlConfigLoader.load(Path.of("src/main/resources/discord.yml")).yaml();
        yaml.set("status.maintenance.colour", "#112233");
        yaml.set("status.maintenance.title", "Custom maintenance");
        var embed = new DiscordRenderer(DiscordConfig.read(yaml)).statusEmbed(Map.of("state_key", "maintenance"));
        assertEquals(0x112233, embed.getColorRaw()); assertEquals("Custom maintenance", embed.getTitle());
        yaml.set("status.maintenance.colour", "invalid");
        assertThrows(IllegalArgumentException.class, () -> DiscordConfig.read(yaml));
        yaml.set("status", null); yaml.set("embeds.status", null);
        yaml.set("embeds.server.title", "Owner's server");
        embed = new DiscordRenderer(DiscordConfig.read(yaml)).statusEmbed(Map.of("state_key", "stopping", "state", "Stopping"));
        assertEquals(0xFF5555, embed.getColorRaw()); assertEquals("Owner's server", embed.getTitle());
        assertEquals("Stopping", embed.getDescription());
    }
    @Test void caseButtonsAreVersionBoundAndClosedCasesDisableConflictingActions() throws Exception {
        var renderer = new DiscordRenderer(config());
        var entry = new DiscordCase("dupe", "123", 567, "RESOLVED", Map.of(), List.of());
        var buttons = renderer.caseButtons(entry).stream().flatMap(row -> row.getButtons().stream()).toList();
        assertTrue(buttons.stream().allMatch(button -> button.getCustomId().startsWith("sc:case:dupe:123:567:")));
        assertTrue(buttons.stream().filter(button -> button.getCustomId().endsWith(":claim")).allMatch(button -> button.isDisabled()));
        assertFalse(renderer.caseButtons(new DiscordCase("report", "RPT-1", 1, "OPEN", Map.of(), List.of()))
                .stream().flatMap(row -> row.getButtons().stream()).anyMatch(button -> button.getCustomId().endsWith(":release")));
    }
    @Test void emptyOwnerFieldStaysRemovedAndInvalidConfigIsRejected() throws Exception {
        String raw = Files.readString(Path.of("src/main/resources/discord.yml"));
        var yaml = StrictYamlConfigLoader.parse("discord", raw).yaml(); yaml.set("embeds.profile.fields.keys", null);
        assertEquals(1, new DiscordRenderer(DiscordConfig.read(yaml)).embed("profile", Map.of("player", "Test", "money", "$1", "keys", "5")).getFields().size());
        yaml.set("token", List.of("invalid")); assertThrows(IllegalArgumentException.class, () -> DiscordConfig.read(yaml));
        yaml.set("token", null); yaml.set("sync-seconds", 0); assertThrows(IllegalArgumentException.class, () -> DiscordConfig.read(yaml));
    }
    @Test void yamlTokenTakesPriorityWithoutReadingEnvironment() throws Exception {
        var yaml = StrictYamlConfigLoader.load(Path.of("src/main/resources/discord.yml")).yaml();
        yaml.set("token", "  test-yaml-token  ");
        assertEquals("test-yaml-token", DiscordConfig.read(yaml).token(key -> { throw new AssertionError("Environment must not override the YAML token"); }));
        yaml.set("token-environment-variable", "");
        assertEquals("test-yaml-token", DiscordConfig.read(yaml).token(key -> null));
    }
    @Test void oldConfigsAndBlankYamlTokensRetainOptionalEnvironmentFallback() throws Exception {
        var yaml = StrictYamlConfigLoader.load(Path.of("src/main/resources/discord.yml")).yaml();
        yaml.set("token", null);
        assertEquals("test-env-token", DiscordConfig.read(yaml).token(key -> {
            assertEquals("SHOTSURVIVAL_DISCORD_TOKEN", key); return " test-env-token ";
        }));
        yaml.set("token", "  "); yaml.set("token-environment-variable", "CUSTOM_BOT_TOKEN");
        assertEquals("custom-token", DiscordConfig.read(yaml).token(key -> {
            assertEquals("CUSTOM_BOT_TOKEN", key); return "custom-token";
        }));
        assertEquals("", DiscordConfig.read(yaml).token(key -> null));
        assertEquals("", DiscordConfig.read(yaml).token(key -> "  "));
        yaml.set("token-environment-variable", "");
        assertEquals("", DiscordConfig.read(yaml).token(key -> { throw new AssertionError("Fallback is disabled"); }));
        yaml.set("token-environment-variable", null);
        assertEquals("default-token", DiscordConfig.read(yaml).token(key -> {
            assertEquals("SHOTSURVIVAL_DISCORD_TOKEN", key); return "default-token";
        }));
    }
    @Test void confirmationsAreBoundToOwnerExpireAndCanOnlyBeConsumedOnce() {
        var clock = new DiscordStoreTest.MutableClock(); var sessions = new DiscordInteractions(clock);
        String token = sessions.put("staff", "release", 60);
        assertThrows(IllegalStateException.class, () -> sessions.get(token, "attacker", String.class, true));
        assertEquals("release", sessions.get(token, "staff", String.class, true));
        assertThrows(IllegalStateException.class, () -> sessions.get(token, "staff", String.class, true));
        String expired = sessions.put("staff", "release", 60); clock.millis += 60_000;
        assertThrows(IllegalStateException.class, () -> sessions.get(expired, "staff", String.class, true));
        assertTrue(sessions.allow("staff", 2000)); assertFalse(sessions.allow("staff", 2000));
        clock.millis += 2000; assertTrue(sessions.allow("staff", 2000));
    }
}
