package com.shotzok.core.ui;

import java.util.HashSet;
import java.util.Set;

/**
 * Shared handling for owner-configurable GUI control slots, including the
 * {@link #DISABLED} sentinel that hides a button entirely.
 *
 * <p>An owner who does not want a control sets its slot to {@code -1} rather
 * than needing a separate {@code enabled} key. Out-of-range values keep failing
 * the configuration closed, so a typo such as {@code 54} is still a loud error
 * instead of a button that silently vanishes.
 *
 * <p>Adding this to another GUI means three things, and missing any one of them
 * breaks differently:
 *
 * <ol>
 *   <li>validate with {@link #validateControlRow} or {@link #validate}, which
 *       accept the sentinel and exclude disabled slots from the uniqueness
 *       check - two disabled buttons must not collide with each other;</li>
 *   <li>guard rendering with {@link #enabled} so nothing is written to slot
 *       {@code -1};</li>
 *   <li>guard click handling the same way, or a disabled slot can still match a
 *       comparison and fire an invisible button.</li>
 * </ol>
 */
public final class GuiSlot {
    /** Slot value that hides a control entirely. */
    public static final int DISABLED = -1;

    private GuiSlot() {
    }

    public static boolean disabled(int slot) {
        return slot == DISABLED;
    }

    public static boolean enabled(int slot) {
        return slot != DISABLED;
    }

    /**
     * Validates control slots confined to one row, as the Auction House and
     * Bounty browsers are. Disabled slots are skipped entirely.
     *
     * @throws IllegalArgumentException if an enabled slot leaves the row or two
     *                                  enabled slots collide
     */
    public static void validateControlRow(
            int firstSlot, int lastSlot, String message, int... slots) {
        Set<Integer> unique = new HashSet<>();
        for (int slot : slots) {
            if (disabled(slot)) {
                continue;
            }
            if (slot < firstSlot || slot > lastSlot || !unique.add(slot)) {
                throw new IllegalArgumentException(message);
            }
        }
    }

    /**
     * Validates slots against an inventory size. Disabled slots are skipped.
     *
     * @throws IllegalArgumentException if an enabled slot is outside the
     *                                  inventory or two enabled slots collide
     */
    public static void validate(
            int inventorySize, String message, int... slots) {
        validateControlRow(0, inventorySize - 1, message, slots);
    }
}
