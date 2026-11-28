package com.shotzok.economy.bank;

public record CashResult(State state, String failureCode) {
    public enum State { PREPARED, COMPLETED, REJECTED, FROZEN }
    public boolean prepared() { return state == State.PREPARED || state == State.COMPLETED; }
}
