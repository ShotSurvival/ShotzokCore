package com.shotzok.economy.presentation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.MoneyBalanceResult;
import com.shotzok.economy.money.MoneyBalanceStatus;
import com.shotzok.economy.money.MoneyLeaderboardResult;
import com.shotzok.economy.money.MoneyPlayerBalance;
import com.shotzok.economy.money.MoneyService;
import com.shotzok.economy.money.MoneyServiceState;
import com.shotzok.economy.money.ShotzokMoneyModule;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MoneyPresentationServiceTest {
    private ShotzokCorePlugin plugin;
    private ShotzokMoneyModule module;
    private MoneyService money;
    private MutableClock clock;

    @BeforeEach
    void setUp() {
        plugin = mock(ShotzokCorePlugin.class);
        module = mock(ShotzokMoneyModule.class);
        money = mock(MoneyService.class);
        clock = new MutableClock();
        when(module.service()).thenReturn(Optional.of(money));
        when(money.state()).thenReturn(MoneyServiceState.READY);
    }

    @Test
    void balanceRefreshIsSingleFlightAndExpiresFailClosed() {
        UUID playerId = UUID.randomUUID();
        CompletableFuture<MoneyBalanceResult> authoritative = new CompletableFuture<>();
        when(money.balance(playerId)).thenReturn(authoritative);
        MoneyPresentationService projection = projection();

        CompletableFuture<Optional<MoneyAmount>> first =
                projection.refreshBalance(playerId);
        CompletableFuture<Optional<MoneyAmount>> duplicate =
                projection.refreshBalance(playerId);
        assertSame(first, duplicate);
        verify(money, times(1)).balance(playerId);

        MoneyAmount amount = MoneyAmount.ofCents(12_345);
        authoritative.complete(available(playerId, amount));
        assertEquals(Optional.of(amount), first.join());
        assertEquals(Optional.of(amount), projection.cachedBalance(playerId));

        clock.advanceMillis(1_001);
        when(money.balance(playerId)).thenReturn(
                CompletableFuture.completedFuture(available(playerId, amount)));
        assertTrue(projection.cachedBalance(playerId).isEmpty());
        assertEquals(Optional.of(amount), projection.cachedBalance(playerId));
        verify(money, times(2)).balance(playerId);
    }

    @Test
    void topRefreshIsBoundedSingleFlightAndKeepsAuthoritativeOrder() {
        UUID firstId = new UUID(0L, 1L);
        UUID secondId = new UUID(0L, 2L);
        CompletableFuture<MoneyLeaderboardResult> authoritative =
                new CompletableFuture<>();
        when(money.topPlayerBalances(5)).thenReturn(authoritative);
        MoneyPresentationService projection = projection();

        projection.refreshTop();
        projection.refreshTop();
        verify(money, times(1)).topPlayerBalances(5);
        authoritative.complete(new MoneyLeaderboardResult(
                MoneyBalanceStatus.AVAILABLE,
                List.of(
                        new MoneyPlayerBalance(firstId, MoneyAmount.ofCents(500)),
                        new MoneyPlayerBalance(secondId, MoneyAmount.ofCents(500))),
                ""));

        MoneyPresentationService.TopSnapshot snapshot = projection.topSnapshot();
        assertTrue(snapshot.available());
        assertEquals(List.of(firstId, secondId), snapshot.entries().stream()
                .map(MoneyPresentationService.Entry::playerId)
                .toList());
        assertEquals("00000000", snapshot.entries().getFirst().name());
    }

    @Test
    void unavailableAuthorityNeverProjectsFalseZeroOrQueries() {
        UUID playerId = UUID.randomUUID();
        when(money.state()).thenReturn(MoneyServiceState.FAILED);
        MoneyPresentationService projection = projection();

        assertTrue(projection.cachedBalance(playerId).isEmpty());
        assertFalse(projection.topSnapshot().available());
        verify(money, never()).balance(playerId);
        verify(money, never()).topPlayerBalances(5);
    }

    @Test
    void closingPreventsLateAuthorityCallbackFromRepopulatingCache() {
        UUID playerId = UUID.randomUUID();
        CompletableFuture<MoneyBalanceResult> authoritative = new CompletableFuture<>();
        when(money.balance(playerId)).thenReturn(authoritative);
        MoneyPresentationService projection = projection();

        CompletableFuture<Optional<MoneyAmount>> refresh =
                projection.refreshBalance(playerId);
        projection.close();
        authoritative.complete(available(playerId, MoneyAmount.ofCents(100)));

        assertTrue(refresh.join().isEmpty());
        assertTrue(projection.cachedBalance(playerId).isEmpty());
    }

    @Test
    void confirmedMutationForcesFreshReadAfterOlderReadCompletes() {
        UUID playerId = UUID.randomUUID();
        CompletableFuture<MoneyBalanceResult> beforeMutation =
                new CompletableFuture<>();
        CompletableFuture<MoneyBalanceResult> afterMutation =
                new CompletableFuture<>();
        when(money.balance(playerId)).thenReturn(beforeMutation, afterMutation);
        MoneyPresentationService projection = projection();

        projection.refreshBalance(playerId);
        CompletableFuture<Optional<MoneyAmount>> refreshed =
                projection.refreshBalanceAfterMutation(playerId);
        verify(money, times(1)).balance(playerId);

        beforeMutation.complete(available(playerId, MoneyAmount.ofCents(100)));
        verify(money, times(2)).balance(playerId);
        assertFalse(refreshed.isDone());

        MoneyAmount committed = MoneyAmount.ofCents(250);
        afterMutation.complete(available(playerId, committed));
        assertEquals(Optional.of(committed), refreshed.join());
        assertEquals(Optional.of(committed), projection.cachedBalance(playerId));
    }

    @Test
    void confirmedMutationForcesLeaderboardFollowUpAfterOlderRead() {
        UUID playerId = UUID.randomUUID();
        CompletableFuture<MoneyLeaderboardResult> beforeMutation =
                new CompletableFuture<>();
        CompletableFuture<MoneyLeaderboardResult> afterMutation =
                new CompletableFuture<>();
        when(money.topPlayerBalances(5)).thenReturn(beforeMutation, afterMutation);
        MoneyPresentationService projection = projection();

        projection.refreshTop();
        projection.refreshTopAfterMutation();
        verify(money, times(1)).topPlayerBalances(5);

        beforeMutation.complete(leaderboard(playerId, MoneyAmount.ofCents(100)));
        verify(money, times(2)).topPlayerBalances(5);
        MoneyAmount committed = MoneyAmount.ofCents(250);
        afterMutation.complete(leaderboard(playerId, committed));

        assertEquals(committed, projection.topSnapshot().entries().getFirst().balance());
    }

    private MoneyPresentationService projection() {
        return new MoneyPresentationService(plugin, module, clock, 1_000L, 5);
    }

    private static MoneyBalanceResult available(
            UUID playerId,
            MoneyAmount amount
    ) {
        return new MoneyBalanceResult(
                playerId,
                MoneyBalanceStatus.AVAILABLE,
                Optional.of(amount),
                "");
    }

    private static MoneyLeaderboardResult leaderboard(
            UUID playerId,
            MoneyAmount amount
    ) {
        return new MoneyLeaderboardResult(
                MoneyBalanceStatus.AVAILABLE,
                List.of(new MoneyPlayerBalance(playerId, amount)),
                "");
    }

    private static final class MutableClock extends Clock {
        private Instant instant = Instant.parse("2026-07-31T00:00:00Z");

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }

        void advanceMillis(long millis) {
            instant = instant.plusMillis(millis);
        }
    }
}
