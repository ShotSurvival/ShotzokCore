package com.shotzok.economy.money.routing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(10)
class MoneyRoutingGateTest {
    private static final Instant CHECKED_AT = Instant.parse("2026-07-30T00:00:00Z");

    @Test
    void permitIsEpochBoundAndConflictLatchesUntilRestart() {
        MoneyRoutingGate gate = new MoneyRoutingGate();
        assertFalse(gate.report().safe());
        assertEquals(-1L, gate.capturePermit());

        gate.update(report(MoneyRoutingStatus.SAFE));
        long permit = gate.capturePermit();
        assertTrue(permit >= 0L);
        assertTrue(gate.permitStillValid(permit));

        gate.update(report(MoneyRoutingStatus.SAFE));
        assertTrue(gate.permitStillValid(permit));

        gate.update(report(MoneyRoutingStatus.CONFLICT));
        assertFalse(gate.permitStillValid(permit));
        assertEquals(-1L, gate.capturePermit());

        gate.update(report(MoneyRoutingStatus.SAFE));
        assertEquals(MoneyRoutingStatus.CONFLICT, gate.report().status());
        assertEquals(-1L, gate.capturePermit());
    }

    @Test
    void permitLeaseAndConflictPublicationAreLinearized() throws Exception {
        MoneyRoutingGate gate = new MoneyRoutingGate();
        gate.update(report(MoneyRoutingStatus.SAFE));
        long permit = gate.capturePermit();
        CountDownLatch leaseEntered = new CountDownLatch(1);
        CountDownLatch releaseLease = new CountDownLatch(1);

        CompletableFuture<Boolean> leasedAction = CompletableFuture.supplyAsync(() -> {
            try {
                return gate.runIfPermitValid(permit, () -> {
                    leaseEntered.countDown();
                    if (!releaseLease.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Timed out holding routing lease.");
                    }
                });
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(exception);
            }
        });
        assertTrue(leaseEntered.await(5, TimeUnit.SECONDS));

        CompletableFuture<Void> conflictingUpdate = CompletableFuture.runAsync(
                () -> gate.update(report(MoneyRoutingStatus.CONFLICT)));
        assertFalse(conflictingUpdate.isDone(), "Conflict update bypassed the active permit lease");

        releaseLease.countDown();
        assertTrue(leasedAction.get(5, TimeUnit.SECONDS));
        conflictingUpdate.get(5, TimeUnit.SECONDS);
        assertFalse(gate.permitStillValid(permit));
        assertEquals(MoneyRoutingStatus.CONFLICT, gate.report().status());
    }

    private MoneyRoutingReport report(MoneyRoutingStatus status) {
        return new MoneyRoutingReport(
                status,
                CHECKED_AT,
                status == MoneyRoutingStatus.SAFE ? List.of() : List.of("conflict"),
                List.of());
    }
}
