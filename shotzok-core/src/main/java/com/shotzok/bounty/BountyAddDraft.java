package com.shotzok.bounty;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The in-progress Add Bounty values, plus the browsing state to restore on cancel.
 *
 * <p>Mostly the raw text the player typed; nothing is resolved or charged until the final
 * confirmation is claimed.</p>
 *
 * <p>When the flow started by clicking a rendered bounty head, {@code capturedTargetId}
 * carries the exact player that head represented. Names are display data and can move
 * between accounts, so the captured id — not the name — decides the target, and it is
 * dropped the moment the player edits the name away from what they were shown.</p>
 */
public record BountyAddDraft(
        String targetName,
        String amountText,
        BountyBrowseContext back,
        Optional<UUID> capturedTargetId
) {
    public BountyAddDraft {
        Objects.requireNonNull(targetName, "targetName");
        Objects.requireNonNull(amountText, "amountText");
        Objects.requireNonNull(back, "back");
        Objects.requireNonNull(capturedTargetId, "capturedTargetId");
    }

    public static BountyAddDraft empty(BountyBrowseContext back) {
        return new BountyAddDraft("", "", back, Optional.empty());
    }

    /** Starts a draft from a rendered head, binding it to that head's exact player. */
    public static BountyAddDraft forTarget(
            UUID targetId,
            String targetName,
            BountyBrowseContext back
    ) {
        return new BountyAddDraft(
                targetName, "", back, Optional.of(Objects.requireNonNull(targetId, "targetId")));
    }

    public BountyAddDraft withTargetName(String value) {
        String updated = value == null ? "" : value;
        // Editing the name away from the captured player discards the binding, so what the
        // player typed is what gets resolved.
        Optional<UUID> retained = updated.equalsIgnoreCase(targetName)
                ? capturedTargetId
                : Optional.empty();
        return new BountyAddDraft(updated, amountText, back, retained);
    }

    public BountyAddDraft withAmountText(String value) {
        return new BountyAddDraft(
                targetName, value == null ? "" : value, back, capturedTargetId);
    }

    public boolean complete() {
        return !targetName.isBlank() && !amountText.isBlank();
    }
}
