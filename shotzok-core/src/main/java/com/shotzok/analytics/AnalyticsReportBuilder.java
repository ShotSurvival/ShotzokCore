package com.shotzok.analytics;

import com.shotzok.economy.money.MoneyActivity;
import com.shotzok.economy.money.MoneyAnalyticsService;
import com.shotzok.updatebook.UpdateReview;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Assembles one {@link AnalyticsReport} from the analytics database, the
 * read-only Money aggregates and the saved update reviews. Runs entirely off
 * the main thread. Money being unavailable leaves only the economy section
 * empty; the rest of the report is still built.
 */
final class AnalyticsReportBuilder {
    private static final long MONEY_TIMEOUT_SECONDS = 10L;

    private final AnalyticsStore store;
    private final Supplier<Optional<MoneyAnalyticsService>> money;
    private final Supplier<List<UpdateReview>> reviews;
    private final Supplier<String> currentEdition;
    private final Clock clock;

    AnalyticsReportBuilder(
            AnalyticsStore store,
            Supplier<Optional<MoneyAnalyticsService>> money,
            Supplier<List<UpdateReview>> reviews,
            Supplier<String> currentEdition,
            Clock clock
    ) {
        this.store = Objects.requireNonNull(store, "store");
        this.money = Objects.requireNonNull(money, "money");
        this.reviews = Objects.requireNonNull(reviews, "reviews");
        this.currentEdition = Objects.requireNonNull(currentEdition, "currentEdition");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    CompletableFuture<AnalyticsReport> build(AnalyticsPeriod period, AnalyticsSettings settings) {
        Instant now = clock.instant();
        Instant start = period.start().toInstant();
        Instant end = min(period.end().toInstant(), now);
        Instant previousStart = period.previousStart().toInstant();
        Instant previousEnd = min(period.previousEnd().toInstant(), now);

        CompletableFuture<AnalyticsStore.PeriodStats> stats =
                store.periodStats(period, now, settings.topFeatures(), settings.sessions(), settings.dashboard().excludeStaff());
        Optional<MoneyAnalyticsService> service = money.get();
        CompletableFuture<MoneyActivity> current = service
                .map(ledger -> guarded(ledger.activity(start, end, settings.topSellers())))
                .orElseGet(() -> CompletableFuture.completedFuture(null));
        CompletableFuture<MoneyActivity> previous = service
                .map(ledger -> guarded(ledger.activity(previousStart, previousEnd, 0)))
                .orElseGet(() -> CompletableFuture.completedFuture(null));
        CompletableFuture<Long> supply = service
                .map(ledger -> guarded(ledger.playerMoneySupplyCents()))
                .orElseGet(() -> CompletableFuture.completedFuture(null));
        var details = store.insights(period, now, settings.sessionsRetentionDays(), settings.dashboard().excludeStaff());
        var moneyDetails = service.map(ledger -> guarded(ledger.insights(start, end, previousStart, previousEnd)))
                .orElseGet(() -> CompletableFuture.completedFuture(null));
        var previousDetails = service.map(ledger -> guarded(ledger.insights(previousStart, previousEnd, previousStart, previousEnd)))
                .orElseGet(() -> CompletableFuture.completedFuture(null));
        return CompletableFuture.allOf(stats, current, previous, supply, details, moneyDetails, previousDetails)
                .thenCompose(ignored -> store.names(sellerIds(current.join())).thenApply(names ->
                        assemble(period, now, stats.join(), current.join(), previous.join(), supply.join(), names,
                                start, end, details.join().withMoney(moneyDetails.join(), previousDetails.join()))));
    }

    private static List<UUID> sellerIds(MoneyActivity activity) {
        return activity == null ? List.of()
                : activity.topSellers().stream().map(MoneyActivity.Seller::playerId).toList();
    }

    private AnalyticsReport assemble(
            AnalyticsPeriod period,
            Instant now,
            AnalyticsStore.PeriodStats stats,
            MoneyActivity activity,
            MoneyActivity previous,
            Long supplyNow,
            Map<UUID, String> names,
            Instant start,
            Instant end,
            AnalyticsInsights insights
    ) {
        Long endSupply = period.endsNow() ? supplyNow : stats.supplyAtEnd();
        Long change = endSupply == null || stats.supplyAtStart() == null
                ? null : endSupply - stats.supplyAtStart();
        List<AnalyticsReport.Seller> sellers = activity == null ? List.of()
                : activity.topSellers().stream().map(seller -> new AnalyticsReport.Seller(
                        seller.playerId(),
                        names.getOrDefault(seller.playerId(), seller.playerId().toString().substring(0, 8)),
                        seller.cents())).toList();
        AnalyticsReport.Reviews summary;
        try {
            summary = ReviewSummary.summarize(reviews.get(), currentEdition.get(), start, end);
        } catch (RuntimeException unavailable) {
            summary = null;
        }
        return new AnalyticsReport(period, now, stats.players(), stats.previousPlayers(),
                stats.online(), stats.previousOnline(), stats.sessions(), stats.previousSessions(), stats.chart(),
                economy(activity), economy(previous), endSupply, change, sellers, stats.features(),
                summary, insights);
    }

    private static AnalyticsReport.Economy economy(MoneyActivity activity) {
        return activity == null ? null : new AnalyticsReport.Economy(activity.sellCents(),
                activity.auctionCents(), activity.auctionCount(), activity.bankTaxCents(),
                activity.paymentTaxCents(), activity.transferCents(), activity.transferCount());
    }

    /** Money is optional for a report: a failure or timeout becomes null. */
    private static <T> CompletableFuture<T> guarded(CompletableFuture<T> future) {
        if (future == null) return CompletableFuture.completedFuture(null);
        return future.orTimeout(MONEY_TIMEOUT_SECONDS, TimeUnit.SECONDS).exceptionally(failure -> null);
    }

    private static Instant min(Instant first, Instant second) {
        return first.isBefore(second) ? first : second;
    }
}
