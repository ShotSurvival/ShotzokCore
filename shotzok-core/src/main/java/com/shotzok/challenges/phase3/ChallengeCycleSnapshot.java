package com.shotzok.challenges.phase3;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public record ChallengeCycleSnapshot(
        String cycleId,
        long resetEpoch,
        Instant startInclusive,
        Instant endExclusive,
        byte[] policySha256,
        List<ChallengeSellDefinition> definitions
) {
    public ChallengeCycleSnapshot {
        cycleId = ChallengePhase3Validation.identifier(cycleId, "Challenge cycle ID");
        if (resetEpoch < 0L) {
            throw new IllegalArgumentException("Challenge reset epoch cannot be negative.");
        }
        startInclusive = ChallengePhase3Validation.timestamp(
                startInclusive,
                "Challenge cycle start");
        endExclusive = ChallengePhase3Validation.timestamp(
                endExclusive,
                "Challenge cycle end");
        if (!endExclusive.isAfter(startInclusive)) {
            throw new IllegalArgumentException("Challenge cycle end must follow its start.");
        }
        policySha256 = ChallengePhase3Validation.hash(
                policySha256,
                "Challenge cycle policy hash");
        definitions = List.copyOf(definitions);
        if (definitions.isEmpty()) {
            throw new IllegalArgumentException(
                    "Challenge cycle must contain at least one sell definition.");
        }
        Set<String> identifiers = new HashSet<>();
        String previous = null;
        for (ChallengeSellDefinition definition : definitions) {
            if (!identifiers.add(definition.definitionId())
                    || (previous != null
                    && previous.compareTo(definition.definitionId()) >= 0)) {
                throw new IllegalArgumentException(
                        "Challenge definitions must be unique and canonically ordered.");
            }
            previous = definition.definitionId();
        }
    }

    @Override
    public byte[] policySha256() {
        return policySha256.clone();
    }
}
