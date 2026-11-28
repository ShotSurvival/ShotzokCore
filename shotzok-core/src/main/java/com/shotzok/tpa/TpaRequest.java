package com.shotzok.tpa;

import java.util.UUID;

record TpaRequest(UUID id, UUID requester, UUID target, TpaType type, long expiresAtMillis) {
    boolean expired(long nowMillis) {
        return nowMillis >= expiresAtMillis;
    }
}
