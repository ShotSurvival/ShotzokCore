package com.shotzok.keyshop.expiry;

import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * Tells a player that a piece of timed gear has just been destroyed.
 *
 * <p>Kept as a one-method interface so {@link ExpiredGearReaper} does not have
 * to know about Keyshop configuration, message delivery modes or the plugin
 * itself. The Sell and Auction modules build their own reapers and hand in the
 * same implementation.
 */
@FunctionalInterface
public interface ExpiredGearNotifier {
    /** Used wherever no player is present to tell, such as startup checks. */
    ExpiredGearNotifier SILENT = (player, expired, reason) -> {
    };

    /**
     * Why the gear is gone.
     *
     * <p>Worth distinguishing: telling a player their pickaxe "expired" when
     * they mined it to the last block is simply the wrong explanation, and the
     * wrong explanation reads as a bug.
     */
    enum Reason {
        /** The purchase expiry instant passed. */
        TIME,
        /** The signed block budget was used up. */
        BLOCKS
    }

    /**
     * @param player  the owner watching the item disappear
     * @param expired the exact stack that was destroyed, for its display name
     * @param reason  which of the product's limits ran out
     */
    void notifyExpired(Player player, ItemStack expired, Reason reason);
}
