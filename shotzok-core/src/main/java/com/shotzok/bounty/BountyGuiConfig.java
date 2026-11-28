package com.shotzok.bounty;

import com.shotzok.core.ui.GuiSlot;
import com.shotzok.economy.auction.AuctionButtonConfig;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import org.bukkit.Material;

/**
 * The public Bounties GUI layout.
 *
 * <p>Every control slot is owner-configurable and validated as unique within the bottom row,
 * so a mistyped layout fails the config closed instead of silently overlapping controls.</p>
 */
public record BountyGuiConfig(
        String title,
        int filterSlot,
        int searchSlot,
        int previousSlot,
        int refreshSlot,
        int nextSlot,
        int addSlot,
        boolean fillerEnabled,
        String searchNone,
        String selectedMarker,
        String unselectedMarker,
        Material headMaterial,
        String headName,
        List<String> headLore,
        AuctionButtonConfig filler,
        AuctionButtonConfig filter,
        AuctionButtonConfig search,
        AuctionButtonConfig previous,
        AuctionButtonConfig refresh,
        AuctionButtonConfig next,
        AuctionButtonConfig add
) {
    /** Content slots 0-44; every control lives in the bottom row. */
    public static final int PAGE_SIZE = 45;
    private static final int FIRST_CONTROL_SLOT = 45;
    private static final int LAST_CONTROL_SLOT = 53;

    public BountyGuiConfig {
        Objects.requireNonNull(title, "title");
        Objects.requireNonNull(searchNone, "searchNone");
        Objects.requireNonNull(selectedMarker, "selectedMarker");
        Objects.requireNonNull(unselectedMarker, "unselectedMarker");
        Objects.requireNonNull(headMaterial, "headMaterial");
        Objects.requireNonNull(headName, "headName");
        headLore = List.copyOf(Objects.requireNonNull(headLore, "headLore"));
        for (Object value : List.of(filler, filter, search, previous, refresh, next, add)) {
            Objects.requireNonNull(value, "bounty button");
        }

        // A slot of GuiSlot.DISABLED hides that control; the rest must stay
        // unique inside the bottom row.
        GuiSlot.validateControlRow(
                FIRST_CONTROL_SLOT, LAST_CONTROL_SLOT,
                "Bounty control slots must be unique within slots 45-53.",
                filterSlot, searchSlot, previousSlot, refreshSlot,
                nextSlot, addSlot);
        if (title.isBlank() || headName.isBlank()) {
            throw new IllegalArgumentException("Bounty GUI text cannot be blank.");
        }
        if (!headMaterial.isItem() || headMaterial.isAir()) {
            throw new IllegalArgumentException("Bounty head material must be an item.");
        }
        if (headLore.size() > 20
                || headLore.stream().anyMatch(line -> line == null || line.length() > 512)) {
            throw new IllegalArgumentException("Bounty head lore is too large.");
        }
    }
}
