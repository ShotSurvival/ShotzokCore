package com.shotzok.economy.operations;

import com.shotzok.economy.auction.AuctionDeliveryKind;
import com.shotzok.economy.auction.AuctionDeliveryState;
import com.shotzok.economy.auction.AuctionListingState;
import com.shotzok.economy.money.MoneyAmount;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public final class AuctionOperatorModels {
    private AuctionOperatorModels() {
    }

    public record Inspection(
            UUID listingId,
            int revision,
            AuctionListingState state,
            UUID sellerId,
            MoneyAmount price,
            String materialKey,
            int quantity,
            Instant createdAt,
            Instant expiresAt,
            Optional<Instant> terminalAt,
            Optional<UUID> buyerId,
            Optional<AuctionDeliveryKind> deliveryKind,
            Optional<AuctionDeliveryState> deliveryState,
            String itemHashPrefix,
            String failureCode
    ) {
        public Inspection {
            Objects.requireNonNull(listingId, "listingId");
            Objects.requireNonNull(state, "state");
            Objects.requireNonNull(sellerId, "sellerId");
            Objects.requireNonNull(price, "price");
            Objects.requireNonNull(materialKey, "materialKey");
            Objects.requireNonNull(createdAt, "createdAt");
            Objects.requireNonNull(expiresAt, "expiresAt");
            terminalAt = Objects.requireNonNull(terminalAt, "terminalAt");
            buyerId = Objects.requireNonNull(buyerId, "buyerId");
            deliveryKind = Objects.requireNonNull(deliveryKind, "deliveryKind");
            deliveryState = Objects.requireNonNull(deliveryState, "deliveryState");
            itemHashPrefix = Objects.requireNonNull(itemHashPrefix, "itemHashPrefix");
            failureCode = failureCode == null ? "" : failureCode;
        }
    }

    public record HistoryPage(int page, int pageSize, boolean hasNext, List<Inspection> entries) {
        public HistoryPage {
            entries = List.copyOf(entries);
            if (page < 1 || pageSize < 1 || pageSize > 50 || entries.size() > pageSize) {
                throw new IllegalArgumentException("Invalid Auction history page.");
            }
        }
    }

    public record AdminCancel(
            UUID operationId,
            UUID listingId,
            int expectedRevision,
            String actorType,
            String actorId,
            String actorName,
            String reason
    ) {
        public AdminCancel {
            Objects.requireNonNull(operationId, "operationId");
            Objects.requireNonNull(listingId, "listingId");
            Objects.requireNonNull(actorType, "actorType");
            Objects.requireNonNull(actorId, "actorId");
            Objects.requireNonNull(actorName, "actorName");
            Objects.requireNonNull(reason, "reason");
            if (expectedRevision < 0
                    || (!actorType.equals("PLAYER") && !actorType.equals("CONSOLE"))
                    || actorType.length() > 16 || actorId.length() > 64
                    || actorName.length() > 32 || reason.isBlank() || reason.length() > 160) {
                throw new IllegalArgumentException("Invalid bounded Auction admin cancellation.");
            }
            if (invalid(actorId) || invalid(actorName) || invalid(reason)) {
                throw new IllegalArgumentException(
                        "Auction moderation audit text contains forbidden characters.");
            }
            if (actorType.equals("PLAYER")) {
                UUID.fromString(actorId);
            } else if (!actorId.equals("console")) {
                throw new IllegalArgumentException("Invalid console audit identity.");
            }
        }
    }

    private static boolean invalid(String value) {
        return value.codePoints().anyMatch(Character::isISOControl)
                || value.chars().anyMatch(character -> Character.isSurrogate((char) character));
    }
}
