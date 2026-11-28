package com.shotzok.economy.money.routing;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Process-lifetime routing latch. Once an external Money route is observed,
 * only a clean server restart after remediation can make Money available.
 */
public final class MoneyRoutingGate {
    private final AtomicLong epoch = new AtomicLong();
    private final AtomicReference<MoneyRoutingReport> report = new AtomicReference<>(
            new MoneyRoutingReport(
                    MoneyRoutingStatus.INDETERMINATE,
                    Instant.now(),
                    List.of("External Money routing has not been inspected yet."),
                    List.of()));

    public synchronized void update(MoneyRoutingReport next) {
        MoneyRoutingReport current = report.get();
        if (epoch.get() == 0L) {
            report.set(next);
            epoch.incrementAndGet();
            return;
        }
        if (!current.safe()) {
            return;
        }
        report.set(next);
        if (!next.safe()) {
            epoch.incrementAndGet();
        }
    }

    public MoneyRoutingReport report() {
        return report.get();
    }

    public long capturePermit() {
        return report.get().safe() ? epoch.get() : -1L;
    }

    public boolean permitStillValid(long permit) {
        return permit >= 0L && permit == epoch.get() && report.get().safe();
    }

    /**
     * Linearizes a security-sensitive action with routing updates. If an
     * external route is detected first, the action is not run. If the action
     * obtains the lease first, it completes before that detection is published.
     */
    public synchronized <E extends Exception> boolean runIfPermitValid(
            long permit,
            PermitAction<E> action
    ) throws E {
        if (!permitStillValid(permit)) {
            return false;
        }
        action.run();
        return true;
    }

    @FunctionalInterface
    public interface PermitAction<E extends Exception> {
        void run() throws E;
    }
}
