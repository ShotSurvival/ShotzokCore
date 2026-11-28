package com.shotzok.economy.operations;

import java.security.SecureRandom;
import java.time.Clock;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/** Bounded, actor-bound, expiring, single-consumption confirmation storage. */
final class OperatorConfirmationStore {
    private final int capacity;
    private final Clock clock;
    private final SecureRandom random;
    private final Map<String, Stored> entries = new HashMap<>();
    private final Map<ActorSlot, String> activeByActor = new HashMap<>();

    OperatorConfirmationStore(int capacity, Clock clock, SecureRandom random) {
        if (capacity < 1 || capacity > 1024) {
            throw new IllegalArgumentException("Invalid operator confirmation capacity.");
        }
        this.capacity = capacity;
        this.clock = Objects.requireNonNull(clock, "clock");
        this.random = Objects.requireNonNull(random, "random");
    }

    synchronized Issued issue(String actorKey, long expiresAtMillis, Object value) {
        Objects.requireNonNull(actorKey, "actorKey");
        Objects.requireNonNull(value, "value");
        purge();
        if (expiresAtMillis <= clock.millis()) {
            return null;
        }
        ActorSlot slot = new ActorSlot(actorKey, value.getClass());
        String previous = activeByActor.remove(slot);
        boolean replaced = previous != null && entries.remove(previous) != null;
        if (entries.size() >= capacity) {
            return null;
        }
        byte[] entropy = new byte[18];
        String token;
        do {
            random.nextBytes(entropy);
            token = Base64.getUrlEncoder().withoutPadding().encodeToString(entropy);
        } while (entries.containsKey(token));
        entries.put(token, new Stored(slot, expiresAtMillis, value));
        activeByActor.put(slot, token);
        return new Issued(token, replaced);
    }

    synchronized <T> T take(String token, String actorKey, Class<T> type) {
        Objects.requireNonNull(token, "token");
        Objects.requireNonNull(actorKey, "actorKey");
        Objects.requireNonNull(type, "type");
        purge();
        Stored stored = entries.get(token);
        if (stored == null || !stored.slot().actorKey().equals(actorKey)
                || !type.isInstance(stored.value())) {
            return null;
        }
        entries.remove(token);
        activeByActor.remove(stored.slot(), token);
        return type.cast(stored.value());
    }

    synchronized <T> T takeForActor(String actorKey, Class<T> type) {
        Objects.requireNonNull(actorKey, "actorKey");
        Objects.requireNonNull(type, "type");
        purge();
        String token = activeByActor.get(new ActorSlot(actorKey, type));
        return token == null ? null : take(token, actorKey, type);
    }

    synchronized boolean cancelForActor(String actorKey, Class<?> type) {
        Objects.requireNonNull(actorKey, "actorKey");
        Objects.requireNonNull(type, "type");
        purge();
        ActorSlot slot = new ActorSlot(actorKey, type);
        String token = activeByActor.remove(slot);
        return token != null && entries.remove(token) != null;
    }

    synchronized void invalidateActor(String actorKey) {
        entries.entrySet().removeIf(entry -> {
            if (!entry.getValue().slot().actorKey().equals(actorKey)) {
                return false;
            }
            activeByActor.remove(entry.getValue().slot(), entry.getKey());
            return true;
        });
    }

    synchronized void clear() {
        entries.clear();
        activeByActor.clear();
    }

    synchronized int size() {
        purge();
        return entries.size();
    }

    private void purge() {
        long now = clock.millis();
        entries.entrySet().removeIf(entry -> {
            if (entry.getValue().expiresAtMillis() > now) {
                return false;
            }
            activeByActor.remove(entry.getValue().slot(), entry.getKey());
            return true;
        });
    }

    record Issued(String token, boolean replaced) {
        Issued {
            Objects.requireNonNull(token, "token");
        }
    }

    private record ActorSlot(String actorKey, Class<?> type) {
    }

    private record Stored(ActorSlot slot, long expiresAtMillis, Object value) {
    }
}
