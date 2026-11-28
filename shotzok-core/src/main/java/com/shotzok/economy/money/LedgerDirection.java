package com.shotzok.economy.money;

public enum LedgerDirection {
    DEBIT {
        @Override
        public long apply(long balanceCents, long amountCents) {
            return Math.subtractExact(balanceCents, amountCents);
        }
    },
    CREDIT {
        @Override
        public long apply(long balanceCents, long amountCents) {
            return Math.addExact(balanceCents, amountCents);
        }
    };

    public abstract long apply(long balanceCents, long amountCents);
}
