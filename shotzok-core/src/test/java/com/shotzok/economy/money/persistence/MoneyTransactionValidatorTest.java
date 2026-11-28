package com.shotzok.economy.money.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.economy.money.LedgerDirection;
import com.shotzok.economy.money.LedgerPosting;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.MoneyMetadata;
import com.shotzok.economy.money.MoneyOperationType;
import com.shotzok.economy.money.MoneySystemAccount;
import com.shotzok.economy.money.MoneyTransactionReason;
import com.shotzok.economy.money.MoneyTransactionRequest;
import com.shotzok.economy.money.MoneyTransactionStatus;
import com.shotzok.economy.money.PlayerMoneyAccount;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MoneyTransactionValidatorTest {
    private final MoneyTransactionValidator validator =
            new MoneyTransactionValidator(MoneyAmount.HARD_MAX_CENTS);

    @Test
    void historicalAuctionChargeRowsRemainDecodableButCannotBeSubmittedLive() {
        MoneyTransactionRequest tax = request(
                new UUID(9L, 1L),
                MoneyTransactionReason.AUCTION_TAX);
        MoneyTransactionRequest settlementToSink = request(
                new UUID(9L, 2L),
                MoneyTransactionReason.AUCTION_SETTLEMENT);

        var liveTax = validator.validate(tax);
        assertFalse(liveTax.valid());
        assertEquals(MoneyTransactionStatus.INVALID_REQUEST, liveTax.status());
        assertEquals("DORMANT_TRANSACTION_REASON", liveTax.failureCode());

        var liveSettlement = validator.validate(settlementToSink);
        assertFalse(liveSettlement.valid());
        assertEquals("REASON_ACCOUNT_MISMATCH", liveSettlement.failureCode());

        assertTrue(validator.validatePersisted(tax).valid());
        assertTrue(validator.validatePersisted(settlementToSink).valid());
    }

    private MoneyTransactionRequest request(
            UUID operationId,
            MoneyTransactionReason reason
    ) {
        MoneyAmount amount = MoneyAmount.parse("1.00");
        return new MoneyTransactionRequest(
                operationId,
                MoneyOperationType.BALANCED_POSTING,
                reason,
                List.of(
                        new LedgerPosting(
                                new PlayerMoneyAccount(new UUID(0L, 1L)),
                                LedgerDirection.DEBIT,
                                amount),
                        new LedgerPosting(
                                MoneySystemAccount.AUCTION_TAX_SINK,
                                LedgerDirection.CREDIT,
                                amount)),
                MoneyMetadata.empty());
    }
}
