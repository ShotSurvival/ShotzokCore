package com.shotzok.economy.money.persistence;

import java.sql.SQLException;

@FunctionalInterface
interface MoneyStoreFaultInjector {
    MoneyStoreFaultInjector NONE = point -> {
    };

    void at(FaultPoint point) throws SQLException;

    enum FaultPoint {
        BEFORE_OPEN,
        AFTER_PROCESS_LOCK,
        AFTER_TRANSACTION_HEADER,
        AFTER_FIRST_LEDGER_ENTRY,
        BEFORE_SELL_MONEY_POSTING,
        AFTER_SELL_MONEY_POSTING,
        BEFORE_SELL_RECEIPT,
        AFTER_SELL_RECEIPT,
        AFTER_AUCTION_PREPARE,
        AFTER_AUCTION_MONEY_POSTING,
        AFTER_AUCTION_DELIVERY_INTENT,
        INSIDE_COMMIT_GATE_BEFORE_SQLITE_COMMIT,
        AFTER_DURABLE_COMMIT_BEFORE_ACKNOWLEDGEMENT,
        BEFORE_COMMIT,
        AFTER_COMMIT
    }
}
