package com.shotzok.economy.money.persistence;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Linearization gate for durable commits. Normal shutdown drains the database
 * queue with this gate open; forced shutdown closes it before abandoning work.
 */
final class MoneyCommitGate {
    private final AtomicBoolean open = new AtomicBoolean(true);
    private final ReentrantLock commitLock = new ReentrantLock();

    <E extends Exception> boolean runIfOpen(CommitAction<E> action) throws E {
        commitLock.lock();
        try {
            if (!open.get()) {
                return false;
            }
            action.run();
            return true;
        } finally {
            commitLock.unlock();
        }
    }

    boolean close() {
        open.set(false);
        return !commitLock.isLocked();
    }

    boolean isOpen() {
        return open.get();
    }

    @FunctionalInterface
    interface CommitAction<E extends Exception> {
        void run() throws E;
    }
}
