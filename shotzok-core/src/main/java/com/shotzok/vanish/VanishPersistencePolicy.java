package com.shotzok.vanish;

import java.util.List;
import java.util.Set;
import java.util.UUID;

final class VanishPersistencePolicy {
    private VanishPersistencePolicy() {
    }

    static List<String> persistedVanished(Set<UUID> vanished, Set<UUID> reconnectDisabled) {
        return vanished.stream()
                .filter(uuid -> !reconnectDisabled.contains(uuid))
                .map(UUID::toString)
                .sorted()
                .toList();
    }

    /** Vanish that survived a reconnect or restart is dropped once its permission is gone. */
    static boolean mustRevoke(boolean vanished, boolean hasUsePermission) {
        return vanished && !hasUsePermission;
    }
}
