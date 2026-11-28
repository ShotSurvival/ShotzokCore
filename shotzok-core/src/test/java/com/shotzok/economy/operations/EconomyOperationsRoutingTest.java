package com.shotzok.economy.operations;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.auction.ShotzokAuctionModule;
import com.shotzok.economy.money.ShotzokMoneyModule;
import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

final class EconomyOperationsRoutingTest {
    private static final String MONEY_INSPECT = "shotzokcore.money.admin.inspect";
    private static final String MONEY_ADJUST = "shotzokcore.money.admin.adjust";
    private static final String MONEY_RECONCILE = "shotzokcore.money.admin.reconcile";
    private static final String AUCTION_INSPECT = "shotzokcore.auction.admin.inspect";
    private static final String AUCTION_CANCEL = "shotzokcore.auction.admin.cancel";
    private static final String AUCTION_INTEGRITY = "shotzokcore.auction.admin.integrity";

    @Test
    void ordinaryMoneyAndAuctionRoutesAreNotIntercepted() throws Exception {
        EconomyOperationsModule module = module();
        CommandSender sender = sender();
        assertFalse(module.handlesMoney(sender, new String[0]));
        assertFalse(module.handlesMoney(sender, new String[]{"KnownPlayer"}));
        assertFalse(module.handlesAuction(sender, new String[0]));
        assertFalse(module.handlesAuction(sender, new String[]{"pearls"}));
        verify(sender, never()).sendMessage(any(Component.class));
    }

    @Test
    void adminHelpIsPermissionFilteredWithoutLeakingActions() throws Exception {
        EconomyOperationsModule module = module();
        CommandSender money = sender(MONEY_INSPECT);
        assertTrue(module.handlesMoney(money, new String[]{"admin"}));
        List<String> moneyLines = sent(money);
        assertEquals(List.of(
                "Money Admin Available commands:",
                "/money admin inspect <player> - inspect",
                "/money admin history <player> [page] - history",
                "/money admin status - status"), moneyLines);
        assertFalse(String.join(" ", moneyLines).contains(" add "));
        assertFalse(String.join(" ", moneyLines).contains("reconcile"));

        CommandSender auction = sender(AUCTION_CANCEL);
        assertTrue(module.handlesAuction(auction, new String[]{"admin", "help"}));
        assertEquals(List.of(
                "Auction Admin Available commands:",
                "/ah admin cancel <listing-id> <reason> - cancel",
                "/ah admin confirm - confirm",
                "/ah admin abort - abort"), sent(auction));
    }

    @Test
    void helpTopicsUnknownCommandsAndTabsRemainPermissionAware() throws Exception {
        EconomyOperationsModule module = module();
        CommandSender sender = sender(MONEY_ADJUST);
        module.handlesMoney(sender, new String[]{"admin", "help", "add"});
        assertEquals(List.of("/money admin add <player> <amount> <reason> - add"),
                sent(sender));

        CommandSender unknown = sender(AUCTION_INSPECT);
        module.handlesAuction(unknown, new String[]{"admin", "wat"});
        assertEquals(List.of(
                "Unknown Auction admin subcommand.",
                "Auction Admin Available commands:",
                "/ah admin inspect <listing-id> - inspect",
                "/ah admin history <player> [page] - history"), sent(unknown));

        assertEquals(List.of("help"),
                module.tabCompleteMoney(sender, new String[]{"admin", "h"}));
        assertEquals(List.of("add"),
                module.tabCompleteMoney(sender, new String[]{"admin", "help", "a"}));
        assertEquals(List.of("history", "inspect"),
                module.tabCompleteAuction(
                        unknown, new String[]{"admin", "help", ""}));

        remember(module, "KnownPlayer");
        assertEquals(List.of("KnownPlayer"),
                module.tabCompleteMoney(
                        sender, new String[]{"admin", "add", "Known"}));

        CommandSender denied = sender();
        assertTrue(module.tabCompleteMoney(denied, new String[]{"admin", ""}).isEmpty());
        assertTrue(module.tabCompleteAuction(
                denied, new String[]{"admin", "help", ""}).isEmpty());
    }

    @Test
    void malformedKnownCommandsEmitOnlyTheirOwnSyntaxLine() throws Exception {
        assertSingleMoneySyntax(new String[]{"admin", "inspect"}, MONEY_INSPECT, "inspect");
        assertSingleMoneySyntax(new String[]{"admin", "history"}, MONEY_INSPECT, "history");
        assertSingleMoneySyntax(new String[]{"admin", "add"}, MONEY_ADJUST, "add");
        assertSingleMoneySyntax(new String[]{"admin", "remove"}, MONEY_ADJUST, "remove");
        assertSingleMoneySyntax(new String[]{"admin", "set"}, MONEY_ADJUST, "set");
        assertSingleMoneySyntax(
                new String[]{"admin", "status", "extra"}, MONEY_INSPECT, "status");
        assertSingleMoneySyntax(
                new String[]{"admin", "reconcile", "extra"},
                MONEY_RECONCILE,
                "reconcile");
        assertSingleMoneySyntax(
                new String[]{"admin", "confirm", "extra"}, MONEY_ADJUST, "confirm");
        assertSingleMoneySyntax(
                new String[]{"admin", "cancel", "extra"}, MONEY_ADJUST, "cancel");

        assertSingleAuctionSyntax(
                new String[]{"admin", "inspect"}, AUCTION_INSPECT, "inspect");
        assertSingleAuctionSyntax(
                new String[]{"admin", "history"}, AUCTION_INSPECT, "history");
        assertSingleAuctionSyntax(
                new String[]{"admin", "integrity", "extra"},
                AUCTION_INTEGRITY,
                "integrity");
        assertSingleAuctionSyntax(
                new String[]{"admin", "holds", "1", "extra"},
                AUCTION_INTEGRITY,
                "holds");
        assertSingleAuctionSyntax(
                new String[]{"admin", "cancel"}, AUCTION_CANCEL, "cancel");
        assertSingleAuctionSyntax(
                new String[]{"admin", "confirm", "extra"}, AUCTION_CANCEL, "confirm");
        assertSingleAuctionSyntax(
                new String[]{"admin", "abort", "extra"}, AUCTION_CANCEL, "abort");
    }

    @Test
    void invalidValuesDoNotAppendAnOverview() throws Exception {
        EconomyOperationsModule module = module();

        CommandSender target = sender(MONEY_INSPECT);
        module.handlesMoney(
                target, new String[]{"admin", "inspect", "NeverSeen"});
        assertEquals(List.of("unknown player"), sent(target));

        CommandSender amount = sender(MONEY_ADJUST);
        remember(module, "KnownPlayer");
        module.handlesMoney(
                amount, new String[]{"admin", "add", "KnownPlayer", "1e3", "reason"});
        assertEquals(List.of("invalid amount"), sent(amount));

        CommandSender uuid = sender(AUCTION_INSPECT);
        module.handlesAuction(uuid, new String[]{"admin", "inspect", "not-a-uuid"});
        assertEquals(List.of("invalid uuid"), sent(uuid));

        CommandSender page = sender(AUCTION_INTEGRITY);
        module.handlesAuction(page, new String[]{"admin", "holds", "zero"});
        assertEquals(List.of("invalid page"), sent(page));

        CommandSender reason = sender(AUCTION_CANCEL);
        module.handlesAuction(reason, new String[]{
                "admin", "cancel", "00000000-0000-0000-0000-000000000001", ""});
        assertEquals(List.of("invalid reason"), sent(reason));
    }

    @Test
    void confirmationCommandsNeedNoVisibleTokenAndRemainTypeSpecific()
            throws Exception {
        EconomyOperationsModule module = module();
        CommandSender money = sender(MONEY_ADJUST);
        CommandSender auction = sender(AUCTION_CANCEL);

        module.handlesMoney(money, new String[]{"admin", "confirm"});
        module.handlesMoney(money, new String[]{"admin", "cancel"});
        module.handlesAuction(auction, new String[]{"admin", "confirm"});
        module.handlesAuction(auction, new String[]{"admin", "abort"});

        assertEquals(List.of("no pending action", "no pending action"), sent(money));
        assertEquals(List.of("no pending action", "no pending action"), sent(auction));
    }

    @Test
    void adminNamespaceIsPermissionClosedAndSuggestionsDoNotLeak() throws Exception {
        EconomyOperationsModule module = module();
        CommandSender sender = sender();
        assertTrue(module.handlesMoney(sender, new String[]{"admin"}));
        assertTrue(module.handlesAuction(sender, new String[]{"admin", "holds"}));
        assertEquals(List.of("denied", "denied"), sent(sender));
        assertTrue(module.tabCompleteMoney(sender, new String[]{"a"}).isEmpty());
        assertTrue(module.tabCompleteAuction(sender, new String[]{"a"}).isEmpty());
    }

    @Test
    void helpAndMalformedSyntaxNeverReachMoneyOrAuctionAuthority() throws Exception {
        ShotzokMoneyModule money = mock(ShotzokMoneyModule.class);
        ShotzokAuctionModule auction = mock(ShotzokAuctionModule.class);
        EconomyOperationsModule module = module(money, auction);
        CommandSender sender = sender(
                MONEY_INSPECT,
                MONEY_ADJUST,
                MONEY_RECONCILE,
                AUCTION_INSPECT,
                AUCTION_CANCEL,
                AUCTION_INTEGRITY);

        module.handlesMoney(sender, new String[]{"admin"});
        module.handlesMoney(sender, new String[]{"admin", "help"});
        module.handlesMoney(sender, new String[]{"admin", "add"});
        module.handlesAuction(sender, new String[]{"admin"});
        module.handlesAuction(sender, new String[]{"admin", "cancel"});

        verifyNoInteractions(money, auction);
    }

    private static void assertSingleMoneySyntax(
            String[] args,
            String permission,
            String topic
    ) throws Exception {
        EconomyOperationsModule module = module();
        CommandSender sender = sender(permission);
        module.handlesMoney(sender, args);
        List<String> lines = sent(sender);
        assertEquals(1, lines.size());
        assertTrue(lines.getFirst().contains(" " + topic));
    }

    private static void assertSingleAuctionSyntax(
            String[] args,
            String permission,
            String topic
    ) throws Exception {
        EconomyOperationsModule module = module();
        CommandSender sender = sender(permission);
        module.handlesAuction(sender, args);
        List<String> lines = sent(sender);
        assertEquals(1, lines.size());
        assertTrue(lines.getFirst().contains(" " + topic));
    }

    private static CommandSender sender(String... permissions) {
        CommandSender sender = mock(CommandSender.class);
        Set<String> granted = Set.of(permissions);
        when(sender.hasPermission(anyString()))
                .thenAnswer(invocation -> granted.contains(invocation.getArgument(0)));
        return sender;
    }

    private static List<String> sent(CommandSender sender) {
        ArgumentCaptor<Component> messages = ArgumentCaptor.forClass(Component.class);
        verify(sender, atLeastOnce()).sendMessage(messages.capture());
        return messages.getAllValues().stream()
                .map(PlainTextComponentSerializer.plainText()::serialize)
                .toList();
    }

    private static void remember(
            EconomyOperationsModule module,
            String name
    ) throws Exception {
        Field field = EconomyOperationsModule.class.getDeclaredField("knownPlayers");
        field.setAccessible(true);
        ((com.shotzok.economy.player.KnownPlayerRegistry) field.get(module))
                .remember(java.util.UUID.randomUUID(), name);
    }

    private static EconomyOperationsModule module() throws Exception {
        return module(
                mock(ShotzokMoneyModule.class),
                mock(ShotzokAuctionModule.class));
    }

    private static EconomyOperationsModule module(
            ShotzokMoneyModule money,
            ShotzokAuctionModule auction
    ) throws Exception {
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        Server server = mock(Server.class);
        when(plugin.getServer()).thenReturn(server);
        EconomyOperationsModule module = new EconomyOperationsModule(
                plugin,
                money,
                auction);
        Field field = EconomyOperationsModule.class.getDeclaredField("config");
        field.setAccessible(true);
        field.set(module, config());
        return module;
    }

    private static EconomyOperationsConfig config() {
        Map<String, String> messages = new HashMap<>();
        messages.put("no-permission", "denied");
        messages.put("unavailable", "unavailable");
        messages.put("rate-limited", "rate limited");
        messages.put("unknown-player", "unknown player");
        messages.put("ambiguous-player", "ambiguous player");
        messages.put("invalid-uuid", "invalid uuid");
        messages.put("invalid-page", "invalid page");
        messages.put("invalid-amount", "invalid amount");
        messages.put("invalid-reason", "invalid reason");
        messages.put("confirmation-none", "no pending action");
        messages.put("money-help-header", "Money Admin Available commands:");
        messages.put("money-help-unknown", "Unknown Money admin subcommand.");
        messages.put(
                "auction-help-header", "Auction Admin Available commands:");
        messages.put(
                "auction-help-unknown", "Unknown Auction admin subcommand.");
        for (String topic : List.of(
                "inspect", "history", "add", "remove", "set",
                "status", "reconcile", "confirm", "cancel")) {
            messages.put(
                    "money-help-" + topic,
                    "/money admin " + topic + moneyArguments(topic) + " - " + topic);
        }
        for (String topic : List.of(
                "inspect", "history", "integrity", "holds", "cancel", "confirm", "abort")) {
            messages.put(
                    "auction-help-" + topic,
                    "/ah admin " + topic + auctionArguments(topic) + " - " + topic);
        }
        return new EconomyOperationsConfig(
                true,
                MONEY_INSPECT,
                MONEY_ADJUST,
                MONEY_RECONCILE,
                AUCTION_INSPECT,
                AUCTION_CANCEL,
                AUCTION_INTEGRITY,
                45,
                16,
                10,
                160,
                0,
                messages);
    }

    private static String moneyArguments(String topic) {
        return switch (topic) {
            case "inspect" -> " <player>";
            case "history" -> " <player> [page]";
            case "add", "remove", "set" -> " <player> <amount> <reason>";
            default -> "";
        };
    }

    private static String auctionArguments(String topic) {
        return switch (topic) {
            case "inspect" -> " <listing-id>";
            case "history" -> " <player> [page]";
            case "holds" -> " [page]";
            case "cancel" -> " <listing-id> <reason>";
            default -> "";
        };
    }
}
