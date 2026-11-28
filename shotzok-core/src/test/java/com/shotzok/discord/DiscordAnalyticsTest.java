package com.shotzok.discord;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.shotzok.analytics.AnalyticsPeriod;
import com.shotzok.analytics.AnalyticsReport;
import com.shotzok.analytics.AnalyticsInsights;
import com.shotzok.analytics.AnalyticsSettings;
import com.shotzok.analytics.AnalyticsTestReports;
import com.shotzok.analytics.ReportSchedule;
import com.shotzok.analytics.ShotzokAnalyticsModule;
import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.StrictYamlConfigLoader;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.*;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.*;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;
import net.dv8tion.jda.api.requests.restaction.MessageCreateAction;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.util.Tristate;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicesManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The staff analytics embed, the /analytics command and the scheduled report delivery. */
class DiscordAnalyticsTest {
    private static final ZoneId ZONE = ZoneId.of("Europe/Brussels");
    @TempDir Path directory;

    // ------------------------------------------------------------------ embed

    @Test void theDailyEmbedEscapesValuesShowsDeltasAndTheHourlyChart() throws Exception {
        AnalyticsSettings settings = AnalyticsTestReports.shippedSettings();
        MessageEmbed embed = DiscordAnalyticsRenderer.embed(
                AnalyticsTestReports.report(true, "@everyone **boss**"), settings, "daily");
        assertEquals("Daily report: Thu 24 Sep 2026", embed.getTitle());
        assertEquals(0x5865F2, embed.getColorRaw());
        List<String> names = embed.getFields().stream().map(MessageEmbed.Field::getName).toList();
        assertEquals(7, names.size(), names.toString());
        String players = embed.getFields().getFirst().getValue();
        assertTrue(players.contains("**Unique:** 12 ▲ 20%"), players);
        assertTrue(players.contains("D1 50% (2/4)"), players);
        String chart = embed.getFields().get(2).getValue();
        String sessions = embed.getFields().get(1).getValue();
        assertTrue(sessions.contains("**Bounce rate:** 30%") && sessions.contains("50% bounced (2/4)"), sessions);
        assertTrue(chart.startsWith("`·") && chart.endsWith("█`"), chart);
        String sellers = embed.getFields().get(4).getValue();
        assertTrue(sellers.contains("@​everyone \\*\\*boss\\*\\*"), sellers);
        assertTrue(sellers.contains("Seller\\_1"), "underscores are escaped too: " + sellers);
        assertTrue(embed.getFields().get(6).getName().contains("‹red›edition"));
        assertTrue(embed.isSendable());
    }

    @Test void aWeeklyEmbedLeavesOutTheChartAndMissingMoneyShowsAsUnavailable() throws Exception {
        AnalyticsSettings settings = AnalyticsTestReports.shippedSettings();
        AnalyticsReport daily = AnalyticsTestReports.report(false);
        AnalyticsReport weekly = new AnalyticsReport(AnalyticsPeriod.weekly(LocalDate.of(2026, 9, 21), ZONE),
                daily.generatedAt(), daily.players(), daily.previousPlayers(), daily.online(), daily.previousOnline(), daily.sessions(), daily.previousSessions(),
                List.of(), null, null, null, null, List.of(), daily.features(), null);
        MessageEmbed embed = DiscordAnalyticsRenderer.embed(weekly, settings, "weekly");
        List<String> names = embed.getFields().stream().map(MessageEmbed.Field::getName).toList();
        assertEquals(List.of("Players", "Session length", "Economy", "Top sellers", "Most used features"), names);
        assertEquals("Weekly report: Mon 21 Sep 2026 to Sun 27 Sep 2026", embed.getTitle());
        assertTrue(embed.getFields().get(2).getValue().contains("**Sell payouts:** n/a"));
        assertEquals(0x9B59B6, embed.getColorRaw());
    }

    @Test void scheduledEmbedShowsDetailedActivityHealthAndExistingTopFeatures() throws Exception {
        var settings = AnalyticsTestReports.shippedSettings();
        var base = AnalyticsTestReports.reportWithPing(160, 110);
        var original = base.insights();
        var insights = new AnalyticsInsights(original.collectingSince(), original.detailsSince(), 2,
                original.population(), List.of(
                        new AnalyticsInsights.Action("sell-completed", 5, 3, 1),
                        new AnalyticsInsights.Action("sell-opened", 9, 4, 2),
                        new AnalyticsInsights.Action("sell-command", 12, 5, 3)),
                List.of(), List.of(), List.of(), null, null, original.ping(), original.previousPing());
        var report = new AnalyticsReport(base.period(), base.generatedAt(), base.players(), base.previousPlayers(),
                base.online(), base.previousOnline(), base.sessions(), base.previousSessions(), base.chart(),
                base.economy(), base.previousEconomy(), base.supplyNow(), base.supplyChange(),
                base.topSellers(), base.features(), base.reviews(), insights);
        var embed = DiscordAnalyticsRenderer.embed(report, settings, "daily");
        var fields = embed.getFields().stream().collect(java.util.stream.Collectors.toMap(
                MessageEmbed.Field::getName, MessageEmbed.Field::getValue));
        assertTrue(fields.get("Most used features").contains("Sell: 30"));
        assertTrue(fields.get("Completed gameplay").contains("5"));
        assertTrue(fields.get("Browsing and command interest").contains("12"));
        assertTrue(fields.get("Server health and data coverage").contains("160.0 ms"));
        assertTrue(fields.get("Server health and data coverage").contains("Dropped events:** 2"));
        assertTrue(embed.isSendable());
        assertTrue(embed.getLength() <= 6000);
    }

    @Test void oversizedTemplatesStayInsideDiscordLimits() throws Exception {
        YamlConfiguration yaml = AnalyticsTestReports.shippedYaml();
        yaml.set("discord.fields", null);
        for (int i = 0; i < 25; i++) {
            yaml.set("discord.fields.f" + i + ".name", "N".repeat(240) + " %unique%");
            yaml.set("discord.fields.f" + i + ".value", "V".repeat(1000) + " %top_sellers%");
            yaml.set("discord.fields.f" + i + ".inline", false);
        }
        yaml.set("discord.titles.daily", "T".repeat(256));
        yaml.set("discord.description", "D".repeat(2048));
        AnalyticsSettings settings = AnalyticsSettings.decode(yaml);
        MessageEmbed embed = DiscordAnalyticsRenderer.embed(AnalyticsTestReports.report(true), settings, "daily");
        assertTrue(embed.getLength() <= 6000, "total " + embed.getLength());
        assertTrue(embed.getFields().size() <= 25);
        assertTrue(embed.getTitle().length() <= 256);
        embed.getFields().forEach(field -> {
            assertTrue(field.getName().length() <= 256);
            assertTrue(field.getValue().length() <= 1024);
        });
        assertTrue(embed.isSendable());
    }

    // ---------------------------------------------------------------- command

    @Test void theSlashCommandIsDefinedOnlyWithAnalyticsEnabledAndHasTheFourPeriods() throws Exception {
        var config = discordConfig(Map.of());
        assertFalse(names(DiscordCommands.commandDefinitions(config)).contains("analytics"));
        var definitions = DiscordCommands.commandDefinitions(config, AnalyticsTestReports.shippedSettings());
        var analytics = (SlashCommandData) definitions.stream().filter(command -> command.getName().equals("analytics")).findFirst().orElseThrow();
        assertEquals(List.of("today", "yesterday", "7d", "30d"),
                analytics.getOptions().getFirst().getChoices().stream().map(choice -> choice.getAsString()).toList());
        assertFalse(analytics.getOptions().getFirst().isRequired());
        assertEquals("player", analytics.getOptions().get(1).getName());
        assertFalse(analytics.getOptions().get(1).isRequired());
        YamlConfiguration off = AnalyticsTestReports.shippedYaml(); off.set("enabled", false);
        assertFalse(names(DiscordCommands.commandDefinitions(config, AnalyticsSettings.decode(off))).contains("analytics"));
    }

    @Test void theCommandRepliesPrivatelyAndShowsTheSharedErrorOnDenial() throws Exception {
        try (var f = new DiscordFeatureCommandsTest.Fixture()) {
            var settings = AnalyticsTestReports.shippedSettings();
            var analytics = mock(ShotzokAnalyticsModule.class);
            when(f.plugin.discordAnalytics()).thenReturn(analytics); when(analytics.available()).thenReturn(true);
            when(analytics.settings()).thenReturn(settings);
            var view = new ShotzokDiscordModule.AnalyticsView(AnalyticsTestReports.report(true), settings);
            doReturn(CompletableFuture.completedFuture(view)).when(f.bot).analyticsDashboard(f.actor, "7d");
            f.commands.onSlashCommandInteraction(f.slash("analytics"));
            assertTrue(f.privateReply, "analytics is ephemeral");
            assertTrue(f.embed.getTitle().contains("Overview"));
            assertEquals(3, f.rows.size());
            String economy = f.button(":page-economy");
            doReturn(CompletableFuture.completedFuture(new ShotzokDiscordModule.Actor(UUID.randomUUID(), f.actor, "Staff")))
                    .when(f.bot).authorizePermission(f.actor, ShotzokAnalyticsModule.VIEW_PERMISSION);
            f.commands.onButtonInteraction(f.click(economy, f.actor));
            assertTrue(f.embed.getTitle().contains("Economy"));
            verify(f.bot).authorizePermission(f.actor, ShotzokAnalyticsModule.VIEW_PERMISSION);
            var attacker = f.click(economy, "123456789012345679");
            f.commands.onButtonInteraction(attacker); verify(attacker, never()).deferEdit();
            String refresh = f.button(":refresh");

            f.clock.millis += 5000;
            doReturn(CompletableFuture.failedFuture(new IllegalStateException("no-permission")))
                    .when(f.bot).analyticsDashboard(f.actor, "7d");
            f.commands.onButtonInteraction(f.click(refresh, f.actor));
            verify(f.hook).editOriginal(f.bot.renderer.message("no-permission"));

            f.clock.millis += 5000;
            MessageEmbed player = mock(MessageEmbed.class);
            doReturn(CompletableFuture.completedFuture(player)).when(f.bot).analyticsPlayerView(f.actor, "Alpha");
            var event = f.slash("analytics");
            var option = mock(net.dv8tion.jda.api.interactions.commands.OptionMapping.class);
            when(option.getAsString()).thenReturn("Alpha");
            when(event.getOption("player")).thenReturn(option);
            f.commands.onSlashCommandInteraction(event);
            assertSame(player, f.embed, "a player option shows the player lookup");
            assertTrue(f.privateReply);
        }
    }

    @Test void dashboardPagesRemainSendableAndEscapeDynamicLabels() throws Exception {
        var settings = AnalyticsTestReports.shippedSettings();
        for (String page : com.shotzok.analytics.AnalyticsDashboardSettings.PAGES) {
            var embed = DiscordAnalyticsRenderer.page(AnalyticsTestReports.report(true, "@everyone **boss**"), settings, page, "command");
            assertTrue(embed.isSendable(), page); assertTrue(embed.getLength() <= 6000, page);
            for (var field : embed.getFields()) {
                assertTrue(field.getValue().length() <= 1024);
                assertFalse(field.getValue().contains("@everyone"));
                assertFalse(field.getValue().contains("%details_since%"));
            }
        }
    }

    @Test void viewingNeedsTheStaffRoleALinkedAccountAndTheLuckPermsPermission() throws Exception {
        var plugin = mock(ShotzokCorePlugin.class); var module = new ShotzokDiscordModule(plugin);
        module.config = discordConfig(Map.of("staff-role-ids", List.of("123456789012345671")));
        module.available = true;
        module.jda = mock(JDA.class); when(module.jda.getStatus()).thenReturn(JDA.Status.CONNECTED);
        var guild = mock(Guild.class, RETURNS_DEEP_STUBS); when(module.jda.getGuildById(module.config.guild())).thenReturn(guild);
        var member = mock(Member.class); var role = mock(Role.class); when(role.getId()).thenReturn("123456789012345671");
        when(guild.retrieveMemberById(DiscordStoreTest.USER).useCache(false).submit()).thenReturn(CompletableFuture.completedFuture(member));
        var storage = mock(DiscordStore.class);
        var field = ShotzokDiscordModule.class.getDeclaredField("store"); field.setAccessible(true); field.set(module, storage);
        var analytics = mock(ShotzokAnalyticsModule.class);
        when(plugin.discordAnalytics()).thenReturn(analytics);
        when(analytics.available()).thenReturn(true);
        when(analytics.settings()).thenReturn(AnalyticsTestReports.shippedSettings());
        when(analytics.commandPeriod(eq("7d"), any())).thenReturn(Optional.of(AnalyticsPeriod.daily(LocalDate.of(2026, 9, 24), ZONE)));
        when(analytics.report(any())).thenReturn(CompletableFuture.completedFuture(AnalyticsTestReports.report(true)));
        UUID staff = UUID.randomUUID(); var offline = mock(OfflinePlayer.class); when(offline.getName()).thenReturn("StaffName");
        var manager = mock(ServicesManager.class);
        @SuppressWarnings("unchecked") RegisteredServiceProvider<LuckPerms> registration = mock(RegisteredServiceProvider.class);
        var luck = mock(LuckPerms.class, RETURNS_DEEP_STUBS); var user = mock(net.luckperms.api.model.user.User.class, RETURNS_DEEP_STUBS);
        when(manager.getRegistration(LuckPerms.class)).thenReturn(registration); when(registration.getProvider()).thenReturn(luck);
        when(luck.getUserManager().loadUser(staff)).thenReturn(CompletableFuture.completedFuture(user));
        var permissions = user.getCachedData().getPermissionData(luck.getContextManager().getStaticQueryOptions());
        when(permissions.checkPermission(anyString())).thenReturn(Tristate.FALSE);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true); bukkit.when(Bukkit::getServicesManager).thenReturn(manager);
            bukkit.when(() -> Bukkit.getOfflinePlayer(staff)).thenReturn(offline);
            when(member.getRoles()).thenReturn(List.of());
            assertDenied(module); verifyNoInteractions(storage);
            assertThrows(ExecutionException.class, () -> module.analyticsPlayerView(DiscordStoreTest.USER, "Alpha_1").get());
            when(member.getRoles()).thenReturn(List.of(role));
            when(storage.minecraft(DiscordStoreTest.USER)).thenReturn(CompletableFuture.completedFuture(null)); assertDenied(module);
            when(storage.minecraft(DiscordStoreTest.USER)).thenReturn(CompletableFuture.completedFuture(staff)); assertDenied(module);
            verify(analytics, never()).report(any());
            when(permissions.checkPermission(ShotzokAnalyticsModule.VIEW_PERMISSION)).thenReturn(Tristate.TRUE);
            MessageEmbed embed = module.analyticsView(DiscordStoreTest.USER, "7d").get();
            assertEquals("Server analytics: Thu 24 Sep 2026", embed.getTitle());
            var summary = new com.shotzok.analytics.PlayerSummary(UUID.randomUUID(), "Alpha_1", Instant.parse("2026-09-01T08:00:00Z"),
                    null, false, 2, 5_400_000L, 2_700_000L, 3_600_000L, 1);
            when(analytics.playerLookup("Alpha_1", false)).thenReturn(CompletableFuture.completedFuture(Optional.of(summary)));
            MessageEmbed player = module.analyticsPlayerView(DiscordStoreTest.USER, "Alpha_1").get();
            assertEquals("Player analytics: Alpha\\_1", player.getTitle());
            assertTrue(player.getDescription().contains("**Last seen:** Never"), player.getDescription());
            verify(analytics, never()).playerLookup(anyString(), eq(true));
            when(analytics.playerLookup("Nobody", false)).thenReturn(CompletableFuture.completedFuture(Optional.empty()));
            var missing = assertThrows(ExecutionException.class, () -> module.analyticsPlayerView(DiscordStoreTest.USER, "Nobody").get());
            assertEquals("player-not-found", ShotzokDiscordModule.errorKey(missing));
            assertEquals(staff, module.authorizePermission(DiscordStoreTest.USER, ShotzokAnalyticsModule.VIEW_PERMISSION).get().minecraft());
            when(analytics.available()).thenReturn(false);
            var unavailable = assertThrows(ExecutionException.class, () -> module.analyticsView(DiscordStoreTest.USER, "7d").get());
            assertEquals("unavailable", ShotzokDiscordModule.errorKey(unavailable));
        } finally { module.onDisable(); }
    }

    // --------------------------------------------------------------- delivery

    @Test void aScheduledReportIsMarkedSentOnlyAfterDiscordConfirmedItAndNeverPostedTwice() throws Exception {
        try (var f = new DeliveryFixture(directory)) {
            f.module.publishAnalytics().get();
            verify(f.send, times(1)).submit();
            verify(f.analytics, times(1)).markSent(f.due);
            assertEquals("123456789012345672", f.module.store.delivery("analytics:daily:2026-09-24").get().message());
            verify(f.send, atLeastOnce()).setAllowedMentions(List.of());

            // The mark failed last time, so the report is still due: no second post, only the mark.
            f.module.publishAnalytics().get();
            verify(f.send, times(1)).submit();
            verify(f.analytics, times(2)).markSent(f.due);
        }
    }

    @Test void aFailedPostOrAPublicChannelLeavesTheReportDue() throws Exception {
        try (var f = new DeliveryFixture(directory)) {
            when(f.send.submit()).thenReturn(CompletableFuture.failedFuture(new RuntimeException("offline")));
            assertThrows(ExecutionException.class, () -> f.module.publishAnalytics().get());
            verify(f.analytics, never()).markSent(any());

            when(f.send.submit()).thenReturn(CompletableFuture.completedFuture(f.message));
            when(f.publicRole.hasPermission(f.channel, Permission.VIEW_CHANNEL)).thenReturn(true);
            assertThrows(ExecutionException.class, () -> f.module.publishAnalytics().get());
            verify(f.send, times(1)).submit();
            verify(f.analytics, never()).markSent(any());
        }
    }

    // ---------------------------------------------------------------- helpers

    private static void assertDenied(ShotzokDiscordModule module) {
        assertThrows(ExecutionException.class, () -> module.analyticsView(DiscordStoreTest.USER, "7d").get());
    }

    private static List<String> names(List<net.dv8tion.jda.api.interactions.commands.build.CommandData> commands) {
        return commands.stream().map(net.dv8tion.jda.api.interactions.commands.build.CommandData::getName).toList();
    }

    static DiscordConfig discordConfig(Map<String, Object> changes) throws Exception {
        var yaml = StrictYamlConfigLoader.load(Path.of("src/main/resources/discord.yml")).yaml();
        yaml.set("guild-id", "123456789012345670");
        changes.forEach(yaml::set);
        return DiscordConfig.read(yaml);
    }

    static final class DeliveryFixture implements AutoCloseable {
        final ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        final ShotzokDiscordModule module = new ShotzokDiscordModule(plugin);
        final ShotzokAnalyticsModule analytics = mock(ShotzokAnalyticsModule.class);
        final TextChannel channel = mock(TextChannel.class);
        final Guild guild = mock(Guild.class);
        final Role publicRole = mock(Role.class);
        final SelfMember self = mock(SelfMember.class);
        final Message message = mock(Message.class);
        final MessageCreateAction send = mock(MessageCreateAction.class, RETURNS_SELF);
        final ReportSchedule.Due due = new ReportSchedule.Due(ReportSchedule.DAILY,
                AnalyticsPeriod.daily(LocalDate.of(2026, 9, 24), ZONE), Instant.parse("2026-09-25T07:00:00Z"));

        DeliveryFixture(Path directory) throws Exception {
            module.config = discordConfig(Map.of("channels.analytics", "123456789012345671"));
            module.renderer = new DiscordRenderer(module.config);
            module.jda = mock(JDA.class); module.available = true;
            when(module.jda.getStatus()).thenReturn(JDA.Status.CONNECTED);
            when(module.jda.getTextChannelById("123456789012345671")).thenReturn(channel);
            when(channel.getId()).thenReturn("123456789012345671"); when(channel.getGuild()).thenReturn(guild);
            when(guild.getId()).thenReturn("123456789012345670"); when(guild.getPublicRole()).thenReturn(publicRole); when(guild.getSelfMember()).thenReturn(self);
            when(self.hasPermission(channel, Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND, Permission.MESSAGE_EMBED_LINKS)).thenReturn(true);
            when(message.getId()).thenReturn("123456789012345672");
            when(channel.sendMessageEmbeds(any(MessageEmbed.class))).thenReturn(send);
            when(send.submit()).thenReturn(CompletableFuture.completedFuture(message));
            when(plugin.discordAnalytics()).thenReturn(analytics);
            when(analytics.available()).thenReturn(true);
            when(analytics.settings()).thenReturn(AnalyticsTestReports.shippedSettings());
            when(analytics.dueReports(any())).thenReturn(List.of(due));
            when(analytics.report(due.period())).thenReturn(CompletableFuture.completedFuture(AnalyticsTestReports.report(true)));
            when(analytics.markSent(due)).thenReturn(CompletableFuture.completedFuture(null));
            module.store.open(directory).get();
        }

        @Override public void close() { module.onDisable(); }
    }
}
