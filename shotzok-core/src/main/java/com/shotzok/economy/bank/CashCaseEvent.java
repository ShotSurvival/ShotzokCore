package com.shotzok.economy.bank;

public record CashCaseEvent(long id, String actor, String action, String detail, long atMillis) { }
