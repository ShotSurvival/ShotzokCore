package com.shotzok.advancementxp.challenge;

import java.util.concurrent.CompletableFuture;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.entity.Player;

/**
 * Narrow capability injected into the Phase 3 Challenge runtime.
 *
 * <p>The active implementation is private to ShotzokCore; it is deliberately
 * not exposed through the plugin's public integration surface.</p>
 */
public interface ChallengeXpAwardService {
    long effectiveXp(Player player, long baseXp);

    CompletableFuture<ChallengeXpAwardResult> apply(
            Player player,
            ChallengeXpAwardRequest request);

    boolean matchesDurableProof(
            Player player,
            Optional<ChallengeXpAwardExpectation> expectation);

    CompletableFuture<Boolean> resetProgression(
            UUID resetId,
            UUID playerId);

    void sendFeedback(Player player, ChallengeXpAwardResult result);
}
