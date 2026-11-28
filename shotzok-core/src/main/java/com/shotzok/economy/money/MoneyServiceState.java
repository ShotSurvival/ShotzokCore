package com.shotzok.economy.money;

public enum MoneyServiceState {
    NEW,
    STARTING,
    READY,
    ROUTING_CONFLICT,
    FAILED,
    CLOSING,
    CLOSED
}
