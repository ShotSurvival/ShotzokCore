package com.shotzok.challenges.phase3;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public record ChallengeSelectionEvent(
        UUID eventId,
        String cycleId,
        Instant effectiveAt,
        List<String> activeDefinitionIds,
        byte[] selectionSha256
) {
    public ChallengeSelectionEvent {
        eventId = ChallengePhase3Validation.uuid(eventId, "eventId");
        cycleId = ChallengePhase3Validation.identifier(cycleId, "Challenge cycle ID");
        effectiveAt = ChallengePhase3Validation.timestamp(
                effectiveAt,
                "Challenge selection timestamp");
        activeDefinitionIds = List.copyOf(activeDefinitionIds);
        Set<String> identifiers = new HashSet<>();
        String previous = null;
        for (String definitionId : activeDefinitionIds) {
            ChallengePhase3Validation.identifier(definitionId, "Challenge definition ID");
            if (!identifiers.add(definitionId)
                    || (previous != null && previous.compareTo(definitionId) >= 0)) {
                throw new IllegalArgumentException(
                        "Active Challenge IDs must be unique and canonically ordered.");
            }
            previous = definitionId;
        }
        selectionSha256 = ChallengePhase3Validation.hash(
                selectionSha256,
                "Challenge selection hash");
    }

    @Override
    public byte[] selectionSha256() {
        return selectionSha256.clone();
    }
}
