package com.shotzok.updatebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.updatebook.UpdateBookPolicy.Decision;
import com.shotzok.updatebook.UpdateBookPolicy.JoinFacts;
import com.shotzok.updatebook.UpdateBookPolicy.Presentation;
import com.shotzok.updatebook.UpdateBookSettings.BedrockFallback;
import com.shotzok.updatebook.UpdateBookSettings.ShowMode;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class UpdateBookPolicyTest {
    private static final Instant NOW = Instant.parse("2026-09-27T12:00:00Z");
    private static final JoinFacts RETURNING = new JoinFacts(false, null, false);

    @Test
    void aReturningPlayerWhoHasNotSeenThisEditionGetsTheBook() {
        assertEquals(Decision.SHOW, UpdateBookPolicy.onJoin(settings(), NOW, RETURNING));
        assertEquals(Decision.SHOW, UpdateBookPolicy.onJoin(
                settings(), NOW, new JoinFacts(false, "2026-09-20", false)));
    }

    @Test
    void disabledOrEmptyBooksNeverShow() {
        assertEquals(Decision.SKIP_DISABLED, UpdateBookPolicy.onJoin(
                settings(false, ShowMode.ONCE_PER_EDITION, false, null, null,
                        BedrockFallback.CHAT, List.of(List.of("page"))),
                NOW, RETURNING));
        assertEquals(Decision.SKIP_NO_PAGES, UpdateBookPolicy.onJoin(
                settings(true, ShowMode.ONCE_PER_EDITION, false, null, null,
                        BedrockFallback.CHAT, List.of()),
                NOW, RETURNING));
    }

    @Test
    void theSameEditionIsShownOnlyOnceUnlessEveryJoinIsConfigured() {
        JoinFacts seen = new JoinFacts(false, "2026-09-27", false);
        assertEquals(Decision.SKIP_ALREADY_SEEN,
                UpdateBookPolicy.onJoin(settings(), NOW, seen));
        assertEquals(Decision.SHOW, UpdateBookPolicy.onJoin(
                settings(true, ShowMode.EVERY_JOIN, false, null, null,
                        BedrockFallback.CHAT, List.of(List.of("page"))),
                NOW, seen));
    }

    @Test
    void theWindowStartIsInclusiveAndItsEndExclusive() {
        Instant from = Instant.parse("2026-09-27T00:00:00Z");
        Instant until = Instant.parse("2026-09-28T00:00:00Z");
        UpdateBookSettings windowed = settings(true, ShowMode.ONCE_PER_EDITION, false,
                from, until, BedrockFallback.CHAT, List.of(List.of("page")));

        assertEquals(Decision.SHOW, UpdateBookPolicy.onJoin(windowed, from, RETURNING));
        assertEquals(Decision.SHOW, UpdateBookPolicy.onJoin(
                windowed, until.minusMillis(1), RETURNING));
        assertEquals(Decision.SKIP_OUTSIDE_WINDOW, UpdateBookPolicy.onJoin(
                windowed, from.minusMillis(1), RETURNING));
        assertEquals(Decision.SKIP_OUTSIDE_WINDOW, UpdateBookPolicy.onJoin(
                windowed, until, RETURNING));
    }

    @Test
    void openEndedWindowsOnlyCheckTheEdgeThatIsSet() {
        UpdateBookSettings fromOnly = settings(true, ShowMode.ONCE_PER_EDITION, false,
                NOW, null, BedrockFallback.CHAT, List.of(List.of("page")));
        UpdateBookSettings untilOnly = settings(true, ShowMode.ONCE_PER_EDITION, false,
                null, NOW, BedrockFallback.CHAT, List.of(List.of("page")));

        assertTrue(UpdateBookPolicy.withinWindow(fromOnly, NOW.plusSeconds(86_400L * 365)));
        assertFalse(UpdateBookPolicy.withinWindow(fromOnly, NOW.minusSeconds(1)));
        assertTrue(UpdateBookPolicy.withinWindow(untilOnly, Instant.EPOCH));
        assertFalse(UpdateBookPolicy.withinWindow(untilOnly, NOW));
    }

    @Test
    void firstJoinersSkipAndCountAsReadUnlessConfiguredOtherwise() {
        JoinFacts firstJoin = new JoinFacts(true, null, false);
        UpdateBookSettings once = settings();

        Decision decision = UpdateBookPolicy.onJoin(once, NOW, firstJoin);
        assertEquals(Decision.SKIP_FIRST_JOIN, decision);
        assertTrue(UpdateBookPolicy.recordsSeenWithoutShowing(once, decision));

        UpdateBookSettings everyJoin = settings(true, ShowMode.EVERY_JOIN, false, null, null,
                BedrockFallback.CHAT, List.of(List.of("page")));
        Decision everyJoinDecision = UpdateBookPolicy.onJoin(everyJoin, NOW, firstJoin);
        assertEquals(Decision.SKIP_FIRST_JOIN, everyJoinDecision);
        assertFalse(UpdateBookPolicy.recordsSeenWithoutShowing(everyJoin, everyJoinDecision));

        UpdateBookSettings welcoming = settings(true, ShowMode.ONCE_PER_EDITION, true,
                null, null, BedrockFallback.CHAT, List.of(List.of("page")));
        assertEquals(Decision.SHOW, UpdateBookPolicy.onJoin(welcoming, NOW, firstJoin));
    }

    @Test
    void eventPlayersAreSkippedWithoutBeingMarkedRead() {
        Decision decision = UpdateBookPolicy.onJoin(
                settings(), NOW, new JoinFacts(false, null, true));

        assertEquals(Decision.SKIP_IN_EVENT, decision);
        assertFalse(UpdateBookPolicy.recordsSeenWithoutShowing(settings(), decision));
        assertFalse(UpdateBookPolicy.recordsSeenWithoutShowing(settings(), Decision.SHOW));
    }

    @Test
    void outsideTheWindowNothingIsRecordedEvenForFirstJoiners() {
        UpdateBookSettings expired = settings(true, ShowMode.ONCE_PER_EDITION, false,
                null, NOW.minusSeconds(1), BedrockFallback.CHAT, List.of(List.of("page")));

        Decision decision = UpdateBookPolicy.onJoin(expired, NOW, new JoinFacts(true, null, false));

        assertEquals(Decision.SKIP_OUTSIDE_WINDOW, decision);
        assertFalse(UpdateBookPolicy.recordsSeenWithoutShowing(expired, decision));
    }

    @Test
    void bedrockClientsGetChatUnlessTheOwnerChoseTheBook() {
        UpdateBookSettings chat = settings();
        UpdateBookSettings book = settings(true, ShowMode.ONCE_PER_EDITION, false, null, null,
                BedrockFallback.BOOK, List.of(List.of("page")));

        assertEquals(Presentation.CHAT, UpdateBookPolicy.presentation(chat, true));
        assertEquals(Presentation.BOOK, UpdateBookPolicy.presentation(chat, false));
        assertEquals(Presentation.BOOK, UpdateBookPolicy.presentation(book, true));
        assertEquals(Presentation.BOOK, UpdateBookPolicy.presentation(book, false));
    }

    static UpdateBookSettings settings() {
        return settings(true, ShowMode.ONCE_PER_EDITION, false, null, null,
                BedrockFallback.CHAT, List.of(List.of("page")));
    }

    static UpdateBookSettings settings(
            boolean enabled,
            ShowMode mode,
            boolean showToFirstJoin,
            Instant from,
            Instant until,
            BedrockFallback fallback,
            List<List<String>> pages
    ) {
        return new UpdateBookSettings(
                enabled,
                "2026-09-27",
                mode,
                showToFirstJoin,
                40L,
                ZoneId.of("Europe/Brussels"),
                from,
                until,
                fallback,
                "",
                "",
                "",
                List.of(),
                Map.of(),
                null,
                "What's New",
                "ShotSurvival",
                pages);
    }
}
