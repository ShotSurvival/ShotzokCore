package com.shotzok.challenges;

record RepeatableProgress(long progress, boolean newlyReady) {
    static RepeatableProgress calculate(long current, long added, long target) {
        long safeTarget = Math.max(1L, target);
        long safeCurrent = Math.min(safeTarget, Math.max(0L, current));
        if (safeCurrent >= safeTarget) {
            return new RepeatableProgress(safeTarget, false);
        }
        long safeAdded = Math.max(0L, added);
        long total = safeCurrent > Long.MAX_VALUE - safeAdded ? Long.MAX_VALUE : safeCurrent + safeAdded;
        long capped = Math.min(safeTarget, total);
        return new RepeatableProgress(capped, capped >= safeTarget);
    }
}
