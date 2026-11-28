package com.shotzok.modpanel;

/** Immutable display data; no database objects or addresses cross onto the UI thread. */
public record MuteStatus(State state, String reason, String staff, String remaining, String scope) {
    public enum State { LOADING, UNAVAILABLE, CLEAR, ACTIVE }
    public static MuteStatus of(State state) { return new MuteStatus(state, "-", "-", "-", "-"); }
}
