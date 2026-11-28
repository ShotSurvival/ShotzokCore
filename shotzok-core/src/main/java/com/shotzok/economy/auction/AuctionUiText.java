package com.shotzok.economy.auction;

import java.util.List;
import java.util.Objects;

/**
 * Small player-facing strings that used to be hardcoded. Every value is an
 * optional auction-house.yml key with a code-level default equal to the text
 * that shipped before, so an owner file without them renders unchanged.
 */
public record AuctionUiText(
        String selectedMarker,
        String unselectedMarker,
        String purchasedClaimLabel,
        String sellerReturnClaimLabel
) {
    public static final String SELECTED_MARKER_PATH = "browse.selected-marker";
    public static final String UNSELECTED_MARKER_PATH = "browse.unselected-marker";
    public static final String PURCHASED_CLAIM_PATH = "yours.claim-labels.purchased";
    public static final String SELLER_RETURN_CLAIM_PATH = "yours.claim-labels.seller-return";

    public static final AuctionUiText DEFAULTS = new AuctionUiText(
            "<green>●",
            "<dark_gray>○",
            "<gray>Purchased delivery",
            "<gray>Seller return");

    public AuctionUiText {
        for (String value : List.of(
                selectedMarker, unselectedMarker, purchasedClaimLabel, sellerReturnClaimLabel)) {
            Objects.requireNonNull(value, "auction UI text");
            if (value.isBlank() || value.length() > 256) {
                throw new IllegalArgumentException("Invalid auction UI text.");
            }
        }
    }

    public String marker(boolean selected) {
        return selected ? selectedMarker : unselectedMarker;
    }

    public String claimLabel(AuctionDeliveryKind kind) {
        return kind == AuctionDeliveryKind.BUYER_PURCHASE
                ? purchasedClaimLabel : sellerReturnClaimLabel;
    }
}
