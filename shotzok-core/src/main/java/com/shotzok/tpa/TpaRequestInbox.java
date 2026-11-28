package com.shotzok.tpa;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class TpaRequestInbox {
    private final Map<UUID, Map<UUID, TpaRequest>> requestsByTarget = new HashMap<>();

    void add(TpaRequest request) {
        requestsByTarget
                .computeIfAbsent(request.target(), ignored -> new LinkedHashMap<>())
                .remove(request.requester());
        requestsByTarget.get(request.target()).put(request.requester(), request);
    }

    TpaRequest get(UUID target, UUID requester) {
        Map<UUID, TpaRequest> requests = requestsByTarget.get(target);
        return requests == null ? null : requests.get(requester);
    }

    TpaRequest getById(UUID target, UUID requestId) {
        return requests(target).stream()
                .filter(request -> request.id().equals(requestId))
                .findFirst()
                .orElse(null);
    }

    List<TpaRequest> requests(UUID target) {
        Map<UUID, TpaRequest> requests = requestsByTarget.get(target);
        return requests == null ? List.of() : List.copyOf(requests.values());
    }

    List<TpaRequest> removeAll(UUID target) {
        Map<UUID, TpaRequest> removed = requestsByTarget.remove(target);
        return removed == null ? List.of() : new ArrayList<>(removed.values());
    }

    boolean remove(TpaRequest request) {
        Map<UUID, TpaRequest> requests = requestsByTarget.get(request.target());
        if (requests == null || !requests.remove(request.requester(), request)) {
            return false;
        }
        if (requests.isEmpty()) {
            requestsByTarget.remove(request.target());
        }
        return true;
    }

    void clear() {
        requestsByTarget.clear();
    }
}
