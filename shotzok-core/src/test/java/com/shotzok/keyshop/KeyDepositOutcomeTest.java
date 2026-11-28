package com.shotzok.keyshop;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeoutException;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

class KeyDepositOutcomeTest {
    private static final Logger LOGGER = Logger.getAnonymousLogger();

    /** Stand-in for ExcellentEconomy's operation result record. */
    public record Operation(Object success) {
    }

    @Test
    void successfulOperationIsApplied() {
        assertEquals(KeyDepositResult.APPLIED,
                KeyShopService.depositOutcome(new Operation(true), null, LOGGER));
    }

    @Test
    void unsuccessfulOperationIsARefusal() {
        assertEquals(KeyDepositResult.REJECTED,
                KeyShopService.depositOutcome(new Operation(false), null, LOGGER));
    }

    @Test
    void failedOrTimedOutFutureIsUnknownNotARefusal() {
        assertEquals(KeyDepositResult.UNKNOWN,
                KeyShopService.depositOutcome(null,
                        new CompletionException(new TimeoutException("slow")), LOGGER));
        assertEquals(KeyDepositResult.UNKNOWN,
                KeyShopService.depositOutcome(new Operation(true),
                        new IllegalStateException("after commit"), LOGGER));
    }

    @Test
    void missingOrUnreadableResultIsUnknown() {
        assertEquals(KeyDepositResult.UNKNOWN,
                KeyShopService.depositOutcome(null, null, LOGGER));
        assertEquals(KeyDepositResult.UNKNOWN,
                KeyShopService.depositOutcome("no success method", null, LOGGER));
        assertEquals(KeyDepositResult.UNKNOWN,
                KeyShopService.depositOutcome(new Operation("yes"), null, LOGGER));
    }
}
