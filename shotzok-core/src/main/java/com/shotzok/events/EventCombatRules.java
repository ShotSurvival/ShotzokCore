package com.shotzok.events;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.function.ToDoubleFunction;

final class EventCombatRules {
    private EventCombatRules() {
    }

    static double nextBorderRadius(double currentRadius, double minimumRadius, double shrinkBlocks) {
        return Math.max(minimumRadius, currentRadius - shrinkBlocks);
    }

    static boolean shouldFinish(int alivePlayers, int maximumWinners, boolean waitingForReconnect) {
        return alivePlayers <= maximumWinners && (alivePlayers == 0 || !waitingForReconnect);
    }

    static List<UUID> rankWinners(Collection<UUID> players, ToDoubleFunction<UUID> health) {
        return players.stream()
                .sorted(Comparator.comparingDouble(health).reversed().thenComparing(UUID::toString))
                .toList();
    }
}
