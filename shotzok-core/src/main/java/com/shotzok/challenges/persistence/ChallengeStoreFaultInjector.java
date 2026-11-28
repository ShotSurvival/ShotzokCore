package com.shotzok.challenges.persistence;

import java.sql.SQLException;

@FunctionalInterface
interface ChallengeStoreFaultInjector {
    ChallengeStoreFaultInjector NONE = point -> {
    };

    void at(FaultPoint point) throws SQLException;

    enum FaultPoint {
        BEFORE_OPEN,
        AFTER_PROCESS_LOCK,
        BEFORE_SEMANTIC_INTEGRITY_CHECK,
        AFTER_CYCLE_INSERT_BEFORE_SELECTION,
        BEFORE_RECEIPT_DECISION,
        AFTER_PROGRESS_UPDATE,
        BEFORE_CURSOR_ADVANCE,
        BEFORE_CLAIM_INSERT,
        AFTER_CLAIM_INSERT,
        BEFORE_CLAIM_ACK,
        AFTER_CLAIM_ACK,
        BEFORE_COMMIT,
        AFTER_COMMIT,
        BEFORE_WAL_CHECKPOINT,
        AFTER_CONNECTION_CLOSE
    }
}
