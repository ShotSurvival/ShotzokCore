package com.shotzok.economy.money.persistence;

import static org.junit.jupiter.api.Assertions.*;
import static com.shotzok.economy.money.persistence.MoneyTestFixture.await;
import com.shotzok.economy.bank.CashPlan;
import com.shotzok.economy.bank.CashToken;
import com.shotzok.economy.money.*;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MoneyEconomyInsightsTest {
    @TempDir Path root;

    @Test void cashConversionsKeepTotalSupplyAndFrozenOrPendingCashAreCountedOnlyOnce() throws Exception {
        try (var f = MoneyTestFixture.ready(root)) {
            f.start(); var s = f.service(); UUID owner = UUID.randomUUID();
            assertTrue(await(s.credit(UUID.randomUUID(), owner, MoneySystemAccount.ADMIN_ADJUSTMENTS, MoneyAmount.ofCents(1_000_000),
                    MoneyTransactionReason.ADMIN_ADJUSTMENT, MoneyMetadata.empty())).applied());
            var token = CashToken.issue(100_000, 3);
            var plan = new CashPlan(UUID.randomUUID(), owner, CashPlan.Kind.WITHDRAW, List.of(), List.of(token), new byte[]{1}, new byte[]{2});
            assertTrue(await(s.prepareCash(plan)).prepared());
            var pending = insight(s);
            assertEquals(1_000_000, pending.totalCents()); assertEquals(700_000, pending.bankCents());
            assertEquals(300_000, pending.pendingCashCents()); assertEquals(0, pending.activeCashCents());
            await(s.completeCash(plan.operation(), owner, plan.hash()));
            var active = insight(s);
            assertEquals(1_000_000, active.totalCents()); assertEquals(300_000, active.activeCashCents()); assertEquals(0, active.pendingCashCents());
            await(s.flagCash(token, "DUPLICATE", "Test duplicate"));
            long transactions = f.queryLong("SELECT COUNT(*) FROM money_transactions");
            var frozen = insight(s);
            assertEquals(1_000_000, frozen.totalCents()); assertEquals(0, frozen.activeCashCents()); assertEquals(300_000, frozen.frozenCashCents());
            assertEquals(1_000_000, frozen.createdCents()); assertEquals(0, frozen.destroyedCents());
            assertEquals(1, frozen.flows().size()); assertEquals("ADMIN_ADJUSTMENT", frozen.flows().getFirst().reason());
            assertEquals(transactions, f.queryLong("SELECT COUNT(*) FROM money_transactions"));
            assertTrue(await(s.reconciliationReport()).healthy());
        }
    }

    @Test void distributionIncludesZeroAccountsAndTransfersDoNotMintMoney() throws Exception {
        try (var f = MoneyTestFixture.ready(root)) {
            f.start(); var s = f.service(); UUID a = UUID.randomUUID(), b = UUID.randomUUID();
            await(s.credit(UUID.randomUUID(), a, MoneySystemAccount.SELL_SOURCE, MoneyAmount.ofCents(10000), MoneyTransactionReason.SELL, MoneyMetadata.empty()));
            await(s.transfer(UUID.randomUUID(), a, b, MoneyAmount.ofCents(2000), MoneyMetadata.empty()));
            var facts = insight(s);
            assertEquals(2, facts.accounts()); assertEquals(5000, facts.medianBankCents()); assertEquals(80.0, facts.topTenPercentShare());
            assertEquals(10000, facts.createdCents()); assertEquals(0, facts.destroyedCents());
            var payments = facts.actions().stream().filter(x -> x.key().equals("pay-completed")).findFirst().orElseThrow();
            assertEquals(1, payments.completed()); assertEquals(1, payments.players());
            var sales = facts.actions().stream().filter(x -> x.key().equals("sell-completed")).findFirst().orElseThrow();
            assertEquals(0, sales.completed(), "a SELL posting alone is not a completed Sell receipt");
            var empty = await(s.insights(MoneyTestFixture.NOW, MoneyTestFixture.NOW, MoneyTestFixture.NOW, MoneyTestFixture.NOW));
            assertEquals(0, empty.createdCents()); assertEquals(10000, empty.totalCents(), "balances explicitly describe now, not the activity window");
        }
    }

    private static MoneyEconomyInsights insight(SQLiteMoneyService s) throws Exception {
        return await(s.insights(MoneyTestFixture.NOW.minusSeconds(1), MoneyTestFixture.NOW.plusSeconds(1),
                MoneyTestFixture.NOW.minusSeconds(60), MoneyTestFixture.NOW.minusSeconds(30)));
    }
}
