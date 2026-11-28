package com.shotzok.bounty;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.core.text.ConfigText;
import com.shotzok.economy.auction.AuctionButtonConfig;
import com.shotzok.economy.auction.AuctionSearchInputMode;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import com.shotzok.settings.ClientSupport;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Read model, layout validation, adaptive routing and injection safety. */
class BountyDomainTest {
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();
    private static final UUID ALICE = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID BOB = UUID.fromString("00000000-0000-0000-0000-00000000000b");
    private static final UUID CARA = UUID.fromString("00000000-0000-0000-0000-00000000000c");

    @org.junit.jupiter.api.BeforeAll
    static void bootstrap() {
        PaperRegistryTestBootstrap.install();
    }

    // -------------------------------------------------------------------------------------
    // Read model
    // -------------------------------------------------------------------------------------

    @Test
    @DisplayName("the default sort orders by highest bounty")
    void sortsByHighestBounty() {
        BountyIndex index = sample();

        List<BountyIndexEntry> view = index.view("", BountySort.HIGHEST_BOUNTY);

        assertEquals(List.of("Cara", "Alice", "Bob"), names(view));
    }

    @Test
    @DisplayName("every sort order is exact")
    void sortsEveryOrder() {
        BountyIndex index = sample();

        assertEquals(List.of("Bob", "Alice", "Cara"), names(index.view("", BountySort.LOWEST_BOUNTY)));
        assertEquals(List.of("Bob", "Cara", "Alice"),
                names(index.view("", BountySort.RECENTLY_ADDED)));
        assertEquals(List.of("Alice", "Bob", "Cara"), names(index.view("", BountySort.BY_NAME)));
    }

    @Test
    @DisplayName("search matches player names case-insensitively")
    void searchesCaseInsensitively() {
        BountyIndex index = sample();

        assertEquals(List.of("Alice"), names(index.view("ALICE", BountySort.BY_NAME)));
        assertEquals(List.of("Alice"), names(index.view("ali", BountySort.BY_NAME)));
        assertEquals(List.of("Cara"), names(index.view("  cArA  ", BountySort.BY_NAME)));
        assertTrue(index.view("nobody", BountySort.BY_NAME).isEmpty());
    }

    @Test
    @DisplayName("clearing the query restores every entry on page one")
    void clearingTheQueryRestoresEveryEntry() {
        BountyIndex index = sample();
        BountyBrowseContext context = BountyBrowseContext.initial(BountySort.HIGHEST_BOUNTY)
                .withQuery("alice")
                .withPage(3);

        BountyBrowseContext cleared = context.withQuery("");

        assertEquals("", cleared.query());
        assertEquals(0, cleared.page());
        assertEquals(3, index.view(cleared.query(), cleared.sort()).size());
    }

    @Test
    @DisplayName("pagination splits at forty-five entries per page")
    void paginates() {
        BountyIndex index = BountyIndex.rebuild(entries(100), 500);

        List<BountyIndexEntry> view = index.view("", BountySort.HIGHEST_BOUNTY);
        int pages = Math.max(1, (view.size() + BountyGuiConfig.PAGE_SIZE - 1)
                / BountyGuiConfig.PAGE_SIZE);

        assertEquals(100, view.size());
        assertEquals(3, pages);
        assertEquals(45, BountyGuiConfig.PAGE_SIZE);
    }

    @Test
    @DisplayName("one page still reports a single page so the arrows render inert")
    void singlePageStillReportsOnePage() {
        BountyIndex index = BountyIndex.rebuild(entries(3), 500);

        int size = index.view("", BountySort.HIGHEST_BOUNTY).size();
        int pages = Math.max(1, (size + BountyGuiConfig.PAGE_SIZE - 1) / BountyGuiConfig.PAGE_SIZE);

        assertEquals(1, pages);
        assertEquals(0, BountyBrowseContext.initial(BountySort.HIGHEST_BOUNTY).page());
    }

    @Test
    @DisplayName("the index is bounded and keeps the largest bounties")
    void indexIsBounded() {
        BountyIndex index = BountyIndex.rebuild(entries(200), 50);

        assertEquals(50, index.size());
        List<BountyIndexEntry> view = index.view("", BountySort.HIGHEST_BOUNTY);
        assertEquals(MoneyAmount.ofCents(200 * 100L), view.getFirst().total());
    }

    @Test
    @DisplayName("an overflowing index reports itself incomplete so misses reach storage")
    void overflowingIndexIsIncomplete() {
        // The module reads one row beyond the bound precisely so overflow is visible here.
        BountyIndex overflowing = BountyIndex.rebuild(entries(51), 50);
        BountyIndex exact = BountyIndex.rebuild(entries(50), 50);

        assertFalse(overflowing.complete(),
                "an index missing bounties must never claim to be complete");
        assertTrue(exact.complete());
        assertEquals(50, overflowing.size());
    }

    @Test
    @DisplayName("a fresh or failed index is incomplete, so no death is silently skipped")
    void freshIndexIsIncomplete() {
        assertFalse(BountyIndex.empty(500).complete());
        assertTrue(BountyIndex.rebuild(List.of(), 500).complete());
    }

    @Test
    @DisplayName("filling the index to its bound drops completeness")
    void fillingTheIndexDropsCompleteness() {
        BountyIndex full = BountyIndex.rebuild(entries(4), 4);
        assertTrue(full.complete());

        BountyIndex overflowed = full.with(new BountyIndexEntry(
                ALICE, "Alice", MoneyAmount.ofCents(1L), 1L));

        assertFalse(overflowed.complete());
        assertEquals(4, overflowed.size());
    }

    @Test
    @DisplayName("a committed contribution updates the index and a payout removes it")
    void indexFollowsCommittedOperations() {
        BountyIndex index = sample();

        BountyIndex raised = index.with(
                new BountyIndexEntry(BOB, "Bob", MoneyAmount.ofCents(999_000L), 90L));
        assertEquals(MoneyAmount.ofCents(999_000L), raised.find(BOB).total());
        assertEquals("Bob", names(raised.view("", BountySort.HIGHEST_BOUNTY)).getFirst());

        BountyIndex settled = raised.without(BOB);
        assertNull(settled.find(BOB));
        assertEquals(2, settled.size());
    }

    @Test
    @DisplayName("a full index still accepts updates to targets it already holds")
    void fullIndexStillUpdatesKnownTargets() {
        BountyIndex index = BountyIndex.rebuild(entries(10), 10);
        BountyIndexEntry existing = index.view("", BountySort.BY_NAME).getFirst();

        BountyIndex updated = index.with(new BountyIndexEntry(
                existing.targetId(), existing.name(), MoneyAmount.ofCents(5_000_000L), 500L));

        assertEquals(10, updated.size());
        assertEquals(MoneyAmount.ofCents(5_000_000L), updated.find(existing.targetId()).total());
    }

    @Test
    @DisplayName("an indexed bounty is always positive")
    void indexedBountiesArePositive() {
        assertThrows(IllegalArgumentException.class,
                () -> new BountyIndexEntry(ALICE, "Alice", MoneyAmount.ZERO, 1L));
    }

    // -------------------------------------------------------------------------------------
    // Layout validation
    // -------------------------------------------------------------------------------------

    @Test
    @DisplayName("the shipped control slots are accepted")
    void shippedSlotsAreValid() {
        assertNotNull(gui(46, 47, 48, 49, 50, 52));
    }

    @Test
    @DisplayName("colliding control slots are refused")
    void collidingSlotsAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> gui(46, 46, 48, 49, 50, 52));
    }

    @Test
    @DisplayName("control slots outside the bottom row are refused")
    void slotsOutsideTheBottomRowAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> gui(44, 47, 48, 49, 50, 52));
        assertThrows(IllegalArgumentException.class, () -> gui(46, 47, 48, 49, 50, 54));
        // -2 rather than -1: a typo outside the row must still fail loudly.
        assertThrows(IllegalArgumentException.class, () -> gui(-2, 47, 48, 49, 50, 52));
    }

    @Test
    @DisplayName("a slot of -1 hides that control instead of failing")
    void minusOneDisablesAControl() {
        assertNotNull(gui(-1, 47, 48, 49, 50, 52));
        // Several controls may be hidden at once; they must not collide with
        // each other on the shared sentinel value.
        assertNotNull(gui(-1, -1, -1, 49, 50, 52));
        assertNotNull(gui(-1, -1, -1, -1, -1, -1));
        // Enabled controls are still validated normally.
        assertThrows(IllegalArgumentException.class, () -> gui(-1, 47, 47, 49, 50, 52));
    }

    @Test
    @DisplayName("bounty limits refuse an incoherent ordering")
    void limitsAreCoherent() {
        assertNotNull(new BountyLimits(
                MoneyAmount.ofCents(100L), MoneyAmount.ofCents(1_000L),
                MoneyAmount.ofCents(10_000L), 500, 16));

        assertThrows(IllegalArgumentException.class, () -> new BountyLimits(
                MoneyAmount.ZERO, MoneyAmount.ofCents(1_000L),
                MoneyAmount.ofCents(10_000L), 500, 16));
        assertThrows(IllegalArgumentException.class, () -> new BountyLimits(
                MoneyAmount.ofCents(1_000L), MoneyAmount.ofCents(100L),
                MoneyAmount.ofCents(10_000L), 500, 16));
        assertThrows(IllegalArgumentException.class, () -> new BountyLimits(
                MoneyAmount.ofCents(100L), MoneyAmount.ofCents(1_000L),
                MoneyAmount.ofCents(100L), 500, 16));
        assertThrows(IllegalArgumentException.class, () -> new BountyLimits(
                MoneyAmount.ofCents(100L), MoneyAmount.ofCents(1_000L),
                MoneyAmount.ofCents(10_000L), 44, 16));
    }

    @Test
    @DisplayName("an out-of-range attacker window is refused")
    void attackerWindowIsBounded() {
        assertThrows(IllegalArgumentException.class, () -> new BountyPolicy(
                true, true, true, Duration.ZERO, true, true, true));
        assertThrows(IllegalArgumentException.class, () -> new BountyPolicy(
                true, true, true, Duration.ofHours(1), true, true, true));
    }

    // -------------------------------------------------------------------------------------
    // Presentation
    // -------------------------------------------------------------------------------------

    @Test
    @DisplayName("bounty head lore stays deliberately simple")
    void headLoreIsSimple() {
        Map<String, String> tokens = Map.of("%player%", "Notch", "%bounty%", "$100K");

        Component name = ConfigText.item("<aqua>%player%", tokens);
        Component lore = ConfigText.item("<white>Bounty: <green>%bounty%", tokens);

        assertEquals("Notch", PLAIN.serialize(name));
        assertEquals("Bounty: $100K", PLAIN.serialize(lore));
    }

    @Test
    @DisplayName("a hostile player name cannot inject formatting or a click action")
    void dynamicValuesAreLiteral() {
        String hostile = "<red><click:run_command:'/op me'>Evil</click>";

        Component rendered = ConfigText.item("<aqua>%player%", Map.of("%player%", hostile));

        // The hostile text survives as visible characters, never as markup.
        assertEquals(hostile, PLAIN.serialize(rendered));
        assertNull(rendered.clickEvent());
        assertTrue(rendered.children().stream().noneMatch(child -> child.clickEvent() != null));
    }

    @Test
    @DisplayName("an inactive search shows the configured none text and hides the clear line")
    void searchLoreReflectsQueryState() {
        List<String> lore = List.of(
                "<gray>Query: <white>%query%",
                "<yellow>Click to search",
                "%query-clear%<yellow>Right-click to clear");

        List<String> inactive = lore.stream()
                .filter(line -> !line.contains("%query-clear%"))
                .map(line -> PLAIN.serialize(ConfigText.item(line, Map.of("%query%", "None"))))
                .toList();
        List<String> active = lore.stream()
                .map(line -> PLAIN.serialize(ConfigText.item(
                        line.replace("%query-clear%", ""), Map.of("%query%", "Notch"))))
                .toList();

        assertEquals(List.of("Query: None", "Click to search"), inactive);
        assertEquals(
                List.of("Query: Notch", "Click to search", "Right-click to clear"),
                active);
    }

    @Test
    @DisplayName("the selected sort is marked with the configured bullet")
    void sortMarkersFollowSelection() {
        Map<String, Component> marks = Map.of(
                "%highest_bounty%", ConfigText.parse("<green>● "),
                "%lowest_bounty%", ConfigText.parse("<dark_gray>○ "));

        String selected = PLAIN.serialize(ConfigText.item(
                "%highest_bounty%<gray>Highest Bounty", Map.of(), marks));
        String unselected = PLAIN.serialize(ConfigText.item(
                "%lowest_bounty%<gray>Lowest Bounty", Map.of(), marks));

        assertEquals("● Highest Bounty", selected);
        assertEquals("○ Lowest Bounty", unselected);
        assertEquals("%highest_bounty%", BountySort.HIGHEST_BOUNTY.token());
        assertEquals("%recently_added%", BountySort.RECENTLY_ADDED.token());
    }

    // -------------------------------------------------------------------------------------
    // Adaptive input routing
    // -------------------------------------------------------------------------------------

    @Test
    @DisplayName("a modern Java client is routed to the dialog")
    void modernJavaUsesTheDialog() {
        List<AuctionSearchInputMode> route = BountyInputRouter.route(
                new ClientSupport.ClientCapabilities(false, 773), true, addInput());

        assertEquals(
                List.of(AuctionSearchInputMode.DIALOG, AuctionSearchInputMode.ANVIL),
                route);
    }

    @Test
    @DisplayName("Bedrock is routed to a form and never to a Java dialog")
    void bedrockUsesAForm() {
        List<AuctionSearchInputMode> route = BountyInputRouter.route(
                new ClientSupport.ClientCapabilities(true, null), false, addInput());

        assertEquals(AuctionSearchInputMode.FORM, route.getFirst());
        assertFalse(route.contains(AuctionSearchInputMode.DIALOG));
        assertEquals(AuctionSearchInputMode.ANVIL, route.getLast());
    }

    @Test
    @DisplayName("a legacy Java client falls back to sign then anvil")
    void legacyJavaUsesSignThenAnvil() {
        List<AuctionSearchInputMode> route = BountyInputRouter.route(
                new ClientSupport.ClientCapabilities(false, 500), false, addInput());

        assertEquals(
                List.of(AuctionSearchInputMode.SIGN, AuctionSearchInputMode.ANVIL),
                route);
    }

    @Test
    @DisplayName("anvil is always the final provider")
    void anvilIsAlwaysAvailable() {
        for (boolean bedrock : new boolean[] {true, false}) {
            for (boolean dialog : new boolean[] {true, false}) {
                List<AuctionSearchInputMode> route = BountyInputRouter.route(
                        new ClientSupport.ClientCapabilities(bedrock, 773), dialog, addInput());
                assertEquals(AuctionSearchInputMode.ANVIL, route.getLast());
            }
        }
    }

    @Test
    @DisplayName("unsafe add-input routing is refused by configuration")
    void unsafeRoutingIsRefused() {
        // Bedrock must never be handed a Java dialog.
        assertThrows(IllegalArgumentException.class, () -> addInput(
                AuctionSearchInputMode.DIALOG, AuctionSearchInputMode.DIALOG,
                AuctionSearchInputMode.SIGN, AuctionSearchInputMode.ANVIL));
        // A legacy Java client must never be handed a dialog or a Bedrock form.
        assertThrows(IllegalArgumentException.class, () -> addInput(
                AuctionSearchInputMode.DIALOG, AuctionSearchInputMode.FORM,
                AuctionSearchInputMode.FORM, AuctionSearchInputMode.ANVIL));
        // The final fallback must remain anvil.
        assertThrows(IllegalArgumentException.class, () -> addInput(
                AuctionSearchInputMode.DIALOG, AuctionSearchInputMode.FORM,
                AuctionSearchInputMode.SIGN, AuctionSearchInputMode.SIGN));
    }

    @Test
    @DisplayName("confirmation slots must be unique inside the confirmation inventory")
    void confirmationSlotsAreValidated() {
        assertThrows(IllegalArgumentException.class, () -> addInput(11, 11, 13));
        assertThrows(IllegalArgumentException.class, () -> addInput(11, 15, 27));
        assertNotNull(addInput(11, 15, 13));
    }

    // -------------------------------------------------------------------------------------
    // Cancellation context
    // -------------------------------------------------------------------------------------

    @Test
    @DisplayName("cancelling an Add flow restores the exact query, sort and page")
    void cancelRestoresTheExactContext() {
        BountyBrowseContext back = new BountyBrowseContext("cara", BountySort.RECENTLY_ADDED, 4);
        BountyAddDraft draft = BountyAddDraft.forTarget(BOB, "Bob", back)
                .withAmountText("100k");

        assertEquals(back, draft.back());
        assertEquals("cara", draft.back().query());
        assertEquals(BountySort.RECENTLY_ADDED, draft.back().sort());
        assertEquals(4, draft.back().page());
        assertTrue(draft.complete());
        assertFalse(BountyAddDraft.empty(back).complete());
    }

    @Test
    @DisplayName("changing the query or sort returns to page one")
    void navigationResetsPaging() {
        BountyBrowseContext context = new BountyBrowseContext("x", BountySort.BY_NAME, 7);

        assertEquals(0, context.withQuery("y").page());
        assertEquals(0, context.withSort(BountySort.HIGHEST_BOUNTY).page());
        assertEquals(2, context.withPage(2).page());
        assertEquals(0, context.withPage(-5).page());
    }

    @Test
    @DisplayName("the sort control cycles through every option and returns to the default")
    void sortCycles() {
        assertEquals(BountySort.LOWEST_BOUNTY, BountySort.HIGHEST_BOUNTY.next());
        assertEquals(BountySort.RECENTLY_ADDED, BountySort.LOWEST_BOUNTY.next());
        assertEquals(BountySort.BY_NAME, BountySort.RECENTLY_ADDED.next());
        assertEquals(BountySort.HIGHEST_BOUNTY, BountySort.BY_NAME.next());
    }

    // -------------------------------------------------------------------------------------
    // Operation identity
    // -------------------------------------------------------------------------------------

    @Test
    @DisplayName("operation identifiers are stable and distinct")
    void operationIdentifiersAreStable() {
        UUID contribution = UUID.randomUUID();

        assertEquals(
                BountyOperationIds.placementMoneyId(contribution),
                BountyOperationIds.placementMoneyId(contribution));
        assertEquals(
                BountyOperationIds.payoutId(ALICE, 7L, BOB, "KILLER"),
                BountyOperationIds.payoutId(ALICE, 7L, BOB, "KILLER"));

        assertFalse(BountyOperationIds.payoutId(ALICE, 7L, BOB, "KILLER")
                .equals(BountyOperationIds.payoutId(ALICE, 8L, BOB, "KILLER")));
        assertFalse(BountyOperationIds.payoutId(ALICE, 7L, BOB, "KILLER")
                .equals(BountyOperationIds.payoutId(BOB, 7L, BOB, "KILLER")));
        assertFalse(BountyOperationIds.payoutId(ALICE, 7L, BOB, "KILLER")
                .equals(BountyOperationIds.payoutMoneyId(ALICE, 7L, BOB, "KILLER")));
        assertFalse(BountyOperationIds.placementMoneyId(contribution).equals(contribution));
    }

    @Test
    @DisplayName("a payout identity covers recipient and cause, not just the version")
    void payoutIdentityCoversRecipientAndCause() {
        // A settlement the ledger durably rejects spends that exact identity. A later death
        // with a different recipient or cause must be a distinct operation, otherwise the
        // aggregate could never be paid again.
        assertFalse(BountyOperationIds.payoutId(ALICE, 3L, BOB, "KILLER")
                .equals(BountyOperationIds.payoutId(ALICE, 3L, CARA, "KILLER")));
        assertFalse(BountyOperationIds.payoutId(ALICE, 3L, ALICE, "KILLER")
                .equals(BountyOperationIds.payoutId(ALICE, 3L, ALICE, "VICTIM_NO_KILLER")));
        assertFalse(BountyOperationIds.payoutMoneyId(ALICE, 3L, BOB, "KILLER")
                .equals(BountyOperationIds.payoutMoneyId(ALICE, 3L, CARA, "KILLER")));
    }

    @Test
    @DisplayName("a head click binds the target by UUID, not by a mutable display name")
    void headClickBindsTheExactPlayer() {
        BountyBrowseContext back = BountyBrowseContext.initial(BountySort.HIGHEST_BOUNTY);

        BountyAddDraft captured = BountyAddDraft.forTarget(BOB, "Bob", back);
        assertEquals(java.util.Optional.of(BOB), captured.capturedTargetId());

        // Re-confirming the same name keeps the binding.
        assertEquals(java.util.Optional.of(BOB),
                captured.withTargetName("Bob").capturedTargetId());
        assertEquals(java.util.Optional.of(BOB),
                captured.withAmountText("100k").capturedTargetId());

        // Typing a different name means the player meant that name, not the clicked head.
        assertTrue(captured.withTargetName("Cara").capturedTargetId().isEmpty());
        assertTrue(BountyAddDraft.empty(back).capturedTargetId().isEmpty());
    }

    // -------------------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------------------

    private static List<String> names(List<BountyIndexEntry> view) {
        return view.stream().map(BountyIndexEntry::name).toList();
    }

    private static BountyIndex sample() {
        return BountyIndex.rebuild(List.of(
                new BountyIndexEntry(ALICE, "Alice", MoneyAmount.ofCents(20_000L), 200L),
                new BountyIndexEntry(BOB, "Bob", MoneyAmount.ofCents(10_000L), 300L),
                new BountyIndexEntry(CARA, "Cara", MoneyAmount.ofCents(30_000L), 250L)), 500);
    }

    private static List<BountyIndexEntry> entries(int count) {
        return java.util.stream.IntStream.rangeClosed(1, count)
                .mapToObj(index -> new BountyIndexEntry(
                        UUID.nameUUIDFromBytes(("bounty-" + index).getBytes()),
                        String.format("Player%03d", index),
                        MoneyAmount.ofCents(index * 100L),
                        index))
                .toList();
    }

    private static BountyGuiConfig gui(
            int filter, int search, int previous, int refresh, int next, int add) {
        AuctionButtonConfig button = new AuctionButtonConfig(
                Material.PAPER, "<white>Button", List.of());
        return new BountyGuiConfig(
                "<dark_gray>Bounties [%page%/%pages%]",
                filter, search, previous, refresh, next, add,
                true, "None", "<green>● ", "<dark_gray>○ ",
                Material.PLAYER_HEAD, "<aqua>%player%",
                List.of("<white>Bounty: <green>%bounty%"),
                button, button, button, button, button, button, button);
    }

    private static BountyAddInputConfig addInput() {
        return addInput(11, 15, 13);
    }

    private static BountyAddInputConfig addInput(int confirm, int cancel, int summary) {
        return addInput(
                AuctionSearchInputMode.DIALOG,
                AuctionSearchInputMode.FORM,
                AuctionSearchInputMode.SIGN,
                AuctionSearchInputMode.ANVIL,
                confirm, cancel, summary);
    }

    private static BountyAddInputConfig addInput(
            AuctionSearchInputMode modernJava,
            AuctionSearchInputMode bedrock,
            AuctionSearchInputMode legacyJava,
            AuctionSearchInputMode fallback
    ) {
        return addInput(modernJava, bedrock, legacyJava, fallback, 11, 15, 13);
    }

    private static BountyAddInputConfig addInput(
            AuctionSearchInputMode modernJava,
            AuctionSearchInputMode bedrock,
            AuctionSearchInputMode legacyJava,
            AuctionSearchInputMode fallback,
            int confirm,
            int cancel,
            int summary
    ) {
        AuctionButtonConfig button = new AuctionButtonConfig(
                Material.PAPER, "<white>Button", List.of());
        return new BountyAddInputConfig(
                modernJava, bedrock, legacyJava, fallback,
                Duration.ofSeconds(60),
                "Add Bounty", "Player", "Player name", "Amount", "100k",
                "Confirm", "Cancel", 300,
                "Add Bounty", "Player", "Player name", "Amount", "100k",
                "Type a player name", "Type an amount",
                "Bounty Target", "Bounty Amount", "Confirm Bounty",
                confirm, cancel, button, button, button, summary);
    }
}
