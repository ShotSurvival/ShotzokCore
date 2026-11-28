package com.shotzok.bounty;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.UUID;

/**
 * Derives the stable operation identifiers a bounty operation is recovered by.
 *
 * <p>Every identifier is a pure function of the operation's own identity, so a retry after
 * an ambiguous commit reproduces exactly the same Money transaction ID and therefore
 * resolves through ledger idempotency instead of creating a second debit or payout. A
 * payout's identity is the target plus the aggregate version it claims, which is why a
 * replayed settlement can never pay a bounty twice even across a restart.</p>
 */
public final class BountyOperationIds {
    private static final String PLACEMENT_MONEY = "shotzok-bounty-placement-money:";
    private static final String PAYOUT = "shotzok-bounty-payout:";
    private static final String PAYOUT_MONEY = "shotzok-bounty-payout-money:";

    private BountyOperationIds() {
    }

    /** The Money transaction ID that carries a contribution's debit and escrow credit. */
    public static UUID placementMoneyId(UUID contributionId) {
        Objects.requireNonNull(contributionId, "contributionId");
        return derive(PLACEMENT_MONEY + contributionId);
    }

    /**
     * The immutable operation UUID for settling {@code targetId} at {@code claimedVersion}.
     *
     * <p>The recipient and cause are part of the identity because they are part of the Money
     * payload. A settlement that the ledger durably rejects leaves that exact identity
     * spent; a later death with a different recipient or cause must therefore be a distinct
     * operation, otherwise the aggregate would be permanently unpayable. Retrying the same
     * settlement still reproduces the same identity and resolves idempotently.</p>
     */
    public static UUID payoutId(
            UUID targetId,
            long claimedVersion,
            UUID recipientId,
            String cause
    ) {
        return derive(PAYOUT + identity(targetId, claimedVersion, recipientId, cause));
    }

    /** The Money transaction ID that carries a payout's escrow debit and recipient credit. */
    public static UUID payoutMoneyId(
            UUID targetId,
            long claimedVersion,
            UUID recipientId,
            String cause
    ) {
        return derive(PAYOUT_MONEY + identity(targetId, claimedVersion, recipientId, cause));
    }

    private static String identity(
            UUID targetId,
            long claimedVersion,
            UUID recipientId,
            String cause
    ) {
        Objects.requireNonNull(targetId, "targetId");
        Objects.requireNonNull(recipientId, "recipientId");
        Objects.requireNonNull(cause, "cause");
        requireVersion(claimedVersion);
        return targetId + ":" + claimedVersion + ":" + recipientId + ":" + cause;
    }

    private static void requireVersion(long claimedVersion) {
        if (claimedVersion < 1L) {
            throw new IllegalArgumentException("Bounty aggregate version must be positive.");
        }
    }

    private static UUID derive(String seed) {
        return UUID.nameUUIDFromBytes(seed.getBytes(StandardCharsets.UTF_8));
    }
}
