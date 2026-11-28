package com.shotzok.economy.money.persistence;

import static com.shotzok.economy.money.persistence.MoneyTestFixture.await;
import static org.junit.jupiter.api.Assertions.*;
import com.shotzok.economy.money.*;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MoneyShopLedgerIntegrationTest {
    @TempDir Path directory;

    @Test void shopSinkChargesExactlyOnceAndNeverCreatesSellRewards() throws Exception {
        UUID player = UUID.randomUUID(), operation = UUID.randomUUID();
        try (var fixture = MoneyTestFixture.ready(directory)) {
            assertEquals(MoneyServiceState.READY, fixture.start().state());
            await(fixture.service().credit(UUID.randomUUID(), player, MoneySystemAccount.ADMIN_ADJUSTMENTS,
                    MoneyAmount.parse("100"), MoneyTransactionReason.ADMIN_ADJUSTMENT, MoneyMetadata.empty()));
            var first = await(fixture.service().debit(operation, player, MoneySystemAccount.MONEY_SHOP_SINK,
                    MoneyAmount.parse("20"), MoneyTransactionReason.MONEY_SHOP_PURCHASE, MoneyMetadata.empty()));
            var replay = await(fixture.service().debit(operation, player, MoneySystemAccount.MONEY_SHOP_SINK,
                    MoneyAmount.parse("20"), MoneyTransactionReason.MONEY_SHOP_PURCHASE, MoneyMetadata.empty()));
            assertEquals(MoneyTransactionStatus.APPLIED, first.status());
            assertEquals(MoneyTransactionStatus.ALREADY_APPLIED, replay.status());
            assertEquals(MoneyAmount.parse("80"), await(fixture.service().balance(player)).balance().orElseThrow());
            assertEquals(2000L, fixture.queryLong("SELECT balance_cents FROM money_balance_projection JOIN money_accounts USING(account_id) WHERE system_code='money_shop_sink'"));
            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM sell_receipts"));
            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM sell_outbox"));
            assertTrue(await(fixture.service().reconciliationReport()).healthy());
            assertEquals(MoneyTransactionStatus.INVALID_REQUEST, await(fixture.service().credit(UUID.randomUUID(),
                    player, MoneySystemAccount.MONEY_SHOP_SINK, MoneyAmount.parse("20"),
                    MoneyTransactionReason.MONEY_SHOP_PURCHASE, MoneyMetadata.empty())).status());
        }
        try (var reopened = MoneyTestFixture.ready(directory)) {
            assertEquals(MoneyServiceState.READY, reopened.start().state());
            assertEquals(MoneyAmount.parse("80"), await(reopened.service().balance(player)).balance().orElseThrow());
        }
    }
}
