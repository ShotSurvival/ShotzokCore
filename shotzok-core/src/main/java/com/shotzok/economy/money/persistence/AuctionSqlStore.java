package com.shotzok.economy.money.persistence;

import com.shotzok.economy.auction.AuctionDeliveryKind;
import com.shotzok.economy.auction.AuctionDeliverySnapshot;
import com.shotzok.economy.auction.AuctionDeliveryState;
import com.shotzok.economy.auction.AuctionListingSnapshot;
import com.shotzok.economy.auction.AuctionListingState;
import com.shotzok.economy.auction.AuctionIntegrityReport;
import com.shotzok.economy.auction.AuctionPreparedListing;
import com.shotzok.economy.auction.AuctionPurchaseRequest;
import com.shotzok.economy.auction.AuctionPageCursor;
import com.shotzok.economy.auction.AuctionPageRequest;
import com.shotzok.economy.auction.AuctionStorageResult;
import com.shotzok.economy.auction.AuctionStorageStatus;
import com.shotzok.economy.auction.AuctionSellerNotificationSnapshot;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.operations.AuctionOperatorModels;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

final class AuctionSqlStore {
    private final Connection connection;
    private final Clock clock;

    AuctionSqlStore(Connection connection, Clock clock) {
        this.connection = Objects.requireNonNull(connection, "connection");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    AuctionStorageResult prepare(AuctionPreparedListing prepared, int maximumActive)
            throws SQLException {
        AuctionListingSnapshot existing = findListing(prepared.listingId());
        if (existing != null) {
            boolean same = existing.sellerId().equals(prepared.sellerId())
                    && existing.price().equals(prepared.price())
                    && existing.materialKey().equals(prepared.materialKey())
                    && existing.quantity() == prepared.quantity()
                    && existing.serializationVersion() == prepared.serializationVersion()
                    && existing.serverDataVersion() == prepared.serverDataVersion()
                    && Arrays.equals(existing.itemBytes(), prepared.itemBytes())
                    && Arrays.equals(existing.itemSha256(), prepared.itemSha256())
                    && existing.createdAt().equals(prepared.createdAt())
                    && existing.expiresAt().equals(prepared.expiresAt());
            return result(
                    prepared.listingId(),
                    same ? AuctionStorageStatus.ALREADY_APPLIED
                            : AuctionStorageStatus.CONFLICTING_IDEMPOTENCY_KEY,
                    existing,
                    null,
                    same ? "" : "LISTING_ID_PAYLOAD_CONFLICT");
        }
        try (PreparedStatement count = connection.prepareStatement(
                """
                SELECT COUNT(*)
                FROM auction_listings
                WHERE seller_uuid = ? AND state IN ('PREPARING', 'ACTIVE')
                """)) {
            count.setBytes(1, MoneySql.uuidBytes(prepared.sellerId()));
            try (ResultSet rows = count.executeQuery()) {
                if (!rows.next() || rows.getLong(1) >= maximumActive) {
                    return result(
                            prepared.listingId(),
                            AuctionStorageStatus.ACTIVE_LIMIT_REACHED,
                            null,
                            null,
                            "ACTIVE_LISTING_LIMIT");
                }
            }
        }
        try (PreparedStatement insert = connection.prepareStatement(
                """
                INSERT INTO auction_listings(
                    listing_id, seller_uuid, price_cents, material_key, quantity,
                    serialization_version, server_data_version, item_bytes,
                    item_sha256, state, revision,
                    created_at_ms, expires_at_ms
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'PREPARING', 0, ?, ?)
                """)) {
            insert.setBytes(1, MoneySql.uuidBytes(prepared.listingId()));
            insert.setBytes(2, MoneySql.uuidBytes(prepared.sellerId()));
            insert.setLong(3, prepared.price().cents());
            insert.setString(4, prepared.materialKey());
            insert.setInt(5, prepared.quantity());
            insert.setInt(6, prepared.serializationVersion());
            insert.setInt(7, prepared.serverDataVersion());
            insert.setBytes(8, prepared.itemBytes());
            insert.setBytes(9, prepared.itemSha256());
            insert.setLong(10, prepared.createdAt().toEpochMilli());
            insert.setLong(11, prepared.expiresAt().toEpochMilli());
            requireOne(insert, "prepare auction listing");
        }
        insertTransition(
                prepared.listingId(),
                0,
                null,
                AuctionListingState.PREPARING,
                "DURABLE_PREPARE",
                prepared.itemSha256(),
                prepared.createdAt().toEpochMilli());
        return result(
                prepared.listingId(),
                AuctionStorageStatus.APPLIED,
                findListing(prepared.listingId()),
                null,
                "");
    }

    AuctionStorageResult activate(UUID listingId, byte[] proof) throws SQLException {
        AuctionListingSnapshot listing = findListing(listingId);
        if (listing == null) {
            return result(listingId, AuctionStorageStatus.NOT_FOUND, null, null, "LISTING_NOT_FOUND");
        }
        if (listing.state() == AuctionListingState.ACTIVE) {
            return result(listingId, AuctionStorageStatus.ALREADY_APPLIED, listing, null, "");
        }
        if (listing.state() != AuctionListingState.PREPARING
                || !MessageDigest.isEqual(listing.itemSha256(), proof)) {
            return result(
                    listingId,
                    AuctionStorageStatus.ILLEGAL_STATE,
                    listing,
                    null,
                    "ESCROW_PROOF_OR_STATE_INVALID");
        }
        long now = now();
        try (PreparedStatement update = connection.prepareStatement(
                """
                UPDATE auction_listings
                SET state = 'ACTIVE', revision = revision + 1, activated_at_ms = ?
                WHERE listing_id = ? AND state = 'PREPARING' AND revision = ?
                """)) {
            update.setLong(1, now);
            update.setBytes(2, MoneySql.uuidBytes(listingId));
            update.setInt(3, listing.revision());
            requireOne(update, "activate auction listing");
        }
        insertTransition(
                listingId,
                listing.revision() + 1,
                AuctionListingState.PREPARING,
                AuctionListingState.ACTIVE,
                "ESCROW_REMOVAL_PROVEN",
                proof,
                now);
        return result(listingId, AuctionStorageStatus.APPLIED, findListing(listingId), null, "");
    }

    AuctionStorageResult abortPreparation(
            UUID listingId,
            UUID sellerId,
            byte[] proof
    ) throws SQLException {
        AuctionListingSnapshot listing = findListing(listingId);
        if (listing == null) {
            return result(listingId, AuctionStorageStatus.NOT_FOUND, null, null, "LISTING_NOT_FOUND");
        }
        if (listing.state() == AuctionListingState.CANCELLED
                && listing.sellerId().equals(sellerId)) {
            return result(listingId, AuctionStorageStatus.ALREADY_APPLIED, listing, null, "");
        }
        if (!listing.sellerId().equals(sellerId)
                || listing.state() != AuctionListingState.PREPARING
                || proof == null
                || !MessageDigest.isEqual(listing.itemSha256(), proof)) {
            return result(
                    listingId,
                    AuctionStorageStatus.ILLEGAL_STATE,
                    listing,
                    null,
                    "PREPARATION_ABORT_PROOF_INVALID");
        }
        long happenedAt = now();
        try (PreparedStatement update = connection.prepareStatement(
                """
                UPDATE auction_listings
                SET state = 'CANCELLED', revision = revision + 1, terminal_at_ms = ?
                WHERE listing_id = ? AND state = 'PREPARING' AND revision = 0
                """)) {
            update.setLong(1, happenedAt);
            update.setBytes(2, MoneySql.uuidBytes(listingId));
            requireOne(update, "abort auction preparation");
        }
        insertTransition(
                listingId,
                1,
                AuctionListingState.PREPARING,
                AuctionListingState.CANCELLED,
                "ITEM_RETAINED",
                proof,
                happenedAt);
        return result(
                listingId,
                AuctionStorageStatus.APPLIED,
                findListing(listingId),
                null,
                "");
    }

    AuctionStorageResult cancel(UUID listingId, int expectedRevision, UUID sellerId)
            throws SQLException {
        AuctionListingSnapshot listing = findListing(listingId);
        if (listing == null) {
            return result(listingId, AuctionStorageStatus.NOT_FOUND, null, null, "LISTING_NOT_FOUND");
        }
        AuctionDeliverySnapshot existingDelivery = findDeliveryByListing(listingId);
        if (listing.state() == AuctionListingState.CANCELLED && existingDelivery != null
                && listing.sellerId().equals(sellerId)) {
            return result(
                    listingId,
                    AuctionStorageStatus.ALREADY_APPLIED,
                    listing,
                    existingDelivery,
                    "");
        }
        if (!listing.sellerId().equals(sellerId)) {
            return result(listingId, AuctionStorageStatus.ILLEGAL_STATE, listing, null, "NOT_SELLER");
        }
        if (listing.revision() != expectedRevision) {
            return result(listingId, AuctionStorageStatus.STALE_VERSION, listing, null, "STALE_VERSION");
        }
        if (listing.state() != AuctionListingState.ACTIVE) {
            return result(listingId, AuctionStorageStatus.ILLEGAL_STATE, listing, null, "NOT_ACTIVE");
        }
        return returnListing(listing, AuctionListingState.CANCELLED, "SELLER_CANCELLED", now());
    }

    Optional<AuctionOperatorModels.Inspection> operatorInspection(UUID listingId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT listing.*, delivery.kind AS delivery_kind,
                       delivery.state AS delivery_state
                FROM auction_listings listing
                LEFT JOIN auction_deliveries delivery
                  ON delivery.listing_id = listing.listing_id
                WHERE listing.listing_id = ?
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(listingId));
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return Optional.empty();
                }
                AuctionOperatorModels.Inspection result = operatorInspection(rows);
                if (rows.next()) {
                    throw new SQLException("Auction listing has duplicate delivery state.");
                }
                return Optional.of(result);
            }
        }
    }

    AuctionOperatorModels.HistoryPage operatorHistory(
            UUID playerId, int page, int pageSize
    ) throws SQLException {
        int offset = Math.multiplyExact(page - 1, pageSize);
        List<AuctionOperatorModels.Inspection> result = new ArrayList<>();
        List<UUID> listingIds = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT DISTINCT listing.listing_id, listing.listing_sequence
                FROM auction_listings listing
                LEFT JOIN auction_deliveries delivery
                  ON delivery.listing_id = listing.listing_id
                WHERE listing.seller_uuid = ? OR listing.buyer_uuid = ?
                   OR delivery.owner_uuid = ?
                ORDER BY listing.listing_sequence DESC
                LIMIT ? OFFSET ?
                """)) {
            byte[] player = MoneySql.uuidBytes(playerId);
            statement.setBytes(1, player);
            statement.setBytes(2, player);
            statement.setBytes(3, player);
            statement.setInt(4, pageSize + 1);
            statement.setInt(5, offset);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    listingIds.add(MoneySql.uuid(rows.getBytes("listing_id")));
                }
            }
        }
        for (UUID listingId : listingIds) {
            operatorInspection(listingId).ifPresent(result::add);
        }
        boolean hasNext = result.size() > pageSize;
        if (hasNext) {
            result.remove(result.size() - 1);
        }
        return new AuctionOperatorModels.HistoryPage(page, pageSize, hasNext, result);
    }

    List<AuctionOperatorModels.Inspection> operatorHolds(int page, int pageSize)
            throws SQLException {
        int offset = Math.multiplyExact(page - 1, pageSize);
        List<AuctionOperatorModels.Inspection> result = new ArrayList<>();
        List<UUID> listingIds = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT DISTINCT listing.listing_id, listing.listing_sequence
                FROM auction_listings listing
                LEFT JOIN auction_deliveries delivery
                  ON delivery.listing_id = listing.listing_id
                WHERE listing.state = 'QUARANTINED' OR delivery.state = 'QUARANTINED'
                ORDER BY listing.listing_sequence
                LIMIT ? OFFSET ?
                """)) {
            statement.setInt(1, pageSize);
            statement.setInt(2, offset);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    listingIds.add(MoneySql.uuid(rows.getBytes("listing_id")));
                }
            }
        }
        for (UUID listingId : listingIds) {
            operatorInspection(listingId).ifPresent(result::add);
        }
        return List.copyOf(result);
    }

    AuctionStorageResult adminCancel(AuctionOperatorModels.AdminCancel request)
            throws SQLException {
        byte[] payload = moderationPayload(request);
        byte[] payloadHash = sha256(payload);
        try (PreparedStatement existing = connection.prepareStatement(
                """
                SELECT payload_sha256, result_code
                FROM auction_moderation_attempts
                WHERE operation_id = ?
                """)) {
            existing.setBytes(1, MoneySql.uuidBytes(request.operationId()));
            try (ResultSet rows = existing.executeQuery()) {
                if (rows.next()) {
                    if (!MessageDigest.isEqual(payloadHash, rows.getBytes("payload_sha256"))) {
                        return result(
                                request.listingId(),
                                AuctionStorageStatus.CONFLICTING_IDEMPOTENCY_KEY,
                                findListing(request.listingId()),
                                null,
                                "MODERATION_OPERATION_CONFLICT");
                    }
                    String resultCode = rows.getString("result_code");
                    AuctionStorageStatus replay = "APPLIED".equals(resultCode)
                            ? AuctionStorageStatus.ALREADY_APPLIED
                            : AuctionStorageStatus.valueOf(resultCode);
                    return result(
                            request.listingId(),
                            replay,
                            findListing(request.listingId()),
                            findDeliveryByListing(request.listingId()),
                            "");
                }
            }
        }

        AuctionListingSnapshot listing = findListing(request.listingId());
        AuctionStorageStatus status;
        String failure;
        AuctionStorageResult applied = null;
        if (listing == null) {
            status = AuctionStorageStatus.NOT_FOUND;
            failure = "LISTING_NOT_FOUND";
        } else if (listing.revision() != request.expectedRevision()) {
            status = AuctionStorageStatus.STALE_VERSION;
            failure = "STALE_VERSION";
        } else if (listing.state() != AuctionListingState.ACTIVE) {
            status = AuctionStorageStatus.ILLEGAL_STATE;
            failure = "NOT_ACTIVE";
        } else {
            applied = returnListing(
                    listing,
                    AuctionListingState.CANCELLED,
                    "ADMIN_CANCELLED",
                    payloadHash,
                    now());
            status = AuctionStorageStatus.APPLIED;
            failure = "";
        }
        insertModerationAttempt(request, payloadHash, status);
        return applied == null
                ? result(request.listingId(), status, listing, null, failure)
                : applied;
    }

    private void insertModerationAttempt(
            AuctionOperatorModels.AdminCancel request,
            byte[] payloadHash,
            AuctionStorageStatus status
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                INSERT INTO auction_moderation_attempts(
                    operation_id, listing_id, expected_revision, actor_type,
                    actor_id, actor_name, reason, payload_sha256, result_code,
                    happened_at_ms
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(request.operationId()));
            statement.setBytes(2, MoneySql.uuidBytes(request.listingId()));
            statement.setInt(3, request.expectedRevision());
            statement.setString(4, request.actorType());
            statement.setString(5, request.actorId());
            statement.setString(6, request.actorName());
            statement.setString(7, request.reason());
            statement.setBytes(8, payloadHash);
            statement.setString(9, status.name());
            statement.setLong(10, now());
            requireOne(statement, "record auction moderation attempt");
        }
    }

    private AuctionOperatorModels.Inspection operatorInspection(ResultSet rows)
            throws SQLException {
        long terminal = rows.getLong("terminal_at_ms");
        boolean terminalMissing = rows.wasNull();
        String deliveryKind = rows.getString("delivery_kind");
        String deliveryState = rows.getString("delivery_state");
        byte[] hash = rows.getBytes("item_sha256");
        return new AuctionOperatorModels.Inspection(
                MoneySql.uuid(rows.getBytes("listing_id")),
                rows.getInt("revision"),
                AuctionListingState.valueOf(rows.getString("state")),
                MoneySql.uuid(rows.getBytes("seller_uuid")),
                MoneyAmount.ofCents(rows.getLong("price_cents")),
                rows.getString("material_key"),
                rows.getInt("quantity"),
                Instant.ofEpochMilli(rows.getLong("created_at_ms")),
                Instant.ofEpochMilli(rows.getLong("expires_at_ms")),
                terminalMissing ? Optional.empty() : Optional.of(Instant.ofEpochMilli(terminal)),
                rows.getBytes("buyer_uuid") == null
                        ? Optional.empty()
                        : Optional.of(MoneySql.uuid(rows.getBytes("buyer_uuid"))),
                deliveryKind == null
                        ? Optional.empty()
                        : Optional.of(AuctionDeliveryKind.valueOf(deliveryKind)),
                deliveryState == null
                        ? Optional.empty()
                        : Optional.of(AuctionDeliveryState.valueOf(deliveryState)),
                HexFormat.of().formatHex(hash, 0, Math.min(6, hash.length)),
                rows.getString("failure_code") == null ? "" : rows.getString("failure_code"));
    }

    private static byte[] moderationPayload(AuctionOperatorModels.AdminCancel request) {
        String canonical = "v1\u0000" + request.listingId() + "\u0000"
                + request.expectedRevision() + "\u0000" + request.actorType() + "\u0000"
                + request.actorId() + "\u0000" + request.actorName() + "\u0000"
                + request.reason();
        return canonical.getBytes(StandardCharsets.UTF_8);
    }

    List<AuctionStorageResult> expire(Instant cutoff, int limit) throws SQLException {
        long cutoffMillis = saturatedEpochMillis(cutoff);
        List<AuctionListingSnapshot> expired = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT *
                FROM auction_listings
                WHERE state = 'ACTIVE' AND expires_at_ms <= ?
                ORDER BY expires_at_ms, listing_sequence
                LIMIT ?
                """)) {
            statement.setLong(1, cutoffMillis);
            statement.setInt(2, limit);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    expired.add(readListing(rows));
                }
            }
        }
        List<AuctionStorageResult> results = new ArrayList<>(expired.size());
        long happenedAt = now();
        for (AuctionListingSnapshot listing : expired) {
            results.add(returnListing(
                    listing,
                    AuctionListingState.EXPIRED,
                    "LISTING_EXPIRED",
                    happenedAt));
        }
        return List.copyOf(results);
    }

    private static long saturatedEpochMillis(Instant instant) {
        try {
            return instant.toEpochMilli();
        } catch (ArithmeticException exception) {
            return instant.isBefore(Instant.EPOCH) ? Long.MIN_VALUE : Long.MAX_VALUE;
        }
    }

    AuctionStorageResult markSold(
            AuctionListingSnapshot listing,
            AuctionPurchaseRequest request,
            byte[] payloadHash,
            AuctionStorageStatus status,
            String failureCode,
            long happenedAt
    ) throws SQLException {
        if (status != AuctionStorageStatus.APPLIED) {
            insertPurchaseAttempt(request, payloadHash, status, happenedAt);
            return result(listing.listingId(), status, listing, null, failureCode);
        }
        try (PreparedStatement update = connection.prepareStatement(
                """
                UPDATE auction_listings
                SET state = 'SOLD', revision = revision + 1, terminal_at_ms = ?,
                    buyer_uuid = ?, purchase_operation_id = ?
                WHERE listing_id = ? AND state = 'ACTIVE' AND revision = ?
                """)) {
            update.setLong(1, happenedAt);
            update.setBytes(2, MoneySql.uuidBytes(request.buyerId()));
            update.setBytes(3, MoneySql.uuidBytes(request.operationId()));
            update.setBytes(4, MoneySql.uuidBytes(request.listingId()));
            update.setInt(5, request.expectedRevision());
            requireOne(update, "sell auction listing");
        }
        insertTransition(
                listing.listingId(),
                listing.revision() + 1,
                AuctionListingState.ACTIVE,
                AuctionListingState.SOLD,
                "ATOMIC_PURCHASE",
                payloadHash,
                happenedAt);
        AuctionDeliverySnapshot delivery = insertDelivery(
                listing,
                request.buyerId(),
                AuctionDeliveryKind.BUYER_PURCHASE,
                happenedAt);
        insertSellerNotification(listing, request.buyerId(), happenedAt);
        insertPurchaseAttempt(request, payloadHash, AuctionStorageStatus.APPLIED, happenedAt);
        return result(
                listing.listingId(),
                AuctionStorageStatus.APPLIED,
                findListing(listing.listingId()),
                delivery,
                "");
    }

    void insertPurchaseAttempt(
            AuctionPurchaseRequest request,
            byte[] payloadHash,
            AuctionStorageStatus result,
            long happenedAt
    ) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement(
                """
                INSERT INTO auction_purchase_attempts(
                    operation_id, listing_id, expected_revision, buyer_uuid,
                    payload_sha256, result_code, happened_at_ms
                ) VALUES (?, ?, ?, ?, ?, ?, ?)
                """)) {
            insert.setBytes(1, MoneySql.uuidBytes(request.operationId()));
            insert.setBytes(2, MoneySql.uuidBytes(request.listingId()));
            insert.setInt(3, request.expectedRevision());
            insert.setBytes(4, MoneySql.uuidBytes(request.buyerId()));
            insert.setBytes(5, payloadHash);
            insert.setString(6, result.name());
            insert.setLong(7, happenedAt);
            requireOne(insert, "record auction purchase attempt");
        }
    }

    PurchaseAttempt findPurchaseAttempt(UUID operationId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT listing_id, expected_revision, buyer_uuid, payload_sha256, result_code
                FROM auction_purchase_attempts
                WHERE operation_id = ?
                ORDER BY attempt_sequence DESC
                LIMIT 1
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(operationId));
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return null;
                }
                try {
                    return new PurchaseAttempt(
                            MoneySql.uuid(rows.getBytes("listing_id")),
                            rows.getInt("expected_revision"),
                            MoneySql.uuid(rows.getBytes("buyer_uuid")),
                            rows.getBytes("payload_sha256"),
                            AuctionStorageStatus.valueOf(rows.getString("result_code")));
                } catch (IllegalArgumentException exception) {
                    throw new AuctionIsolationException(
                            "Invalid auction purchase-attempt row.",
                            exception);
                }
            }
        }
    }

    List<AuctionListingSnapshot> listings(
            UUID sellerId,
            AuctionListingState state,
            long afterSequence,
            int limit
    ) throws SQLException {
        List<AuctionListingSnapshot> listings = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT *
                FROM auction_listings
                WHERE seller_uuid = ? AND state = ? AND listing_sequence > ?
                ORDER BY listing_sequence
                LIMIT ?
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(sellerId));
            statement.setString(2, state.name());
            statement.setLong(3, afterSequence);
            statement.setInt(4, limit);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    listings.add(readListing(rows));
                }
            }
        }
        return List.copyOf(listings);
    }

    List<AuctionListingSnapshot> activeListings(AuctionPageRequest request)
            throws SQLException {
        String order;
        String cursor;
        switch (request.sort()) {
            case RECENTLY_LISTED -> {
                order = "created_at_ms DESC, listing_sequence DESC";
                cursor = "(created_at_ms < ? OR "
                        + "(created_at_ms = ? AND listing_sequence < ?))";
            }
            case LOWEST_PRICE -> {
                order = "price_cents ASC, listing_sequence ASC";
                cursor = "(price_cents > ? OR "
                        + "(price_cents = ? AND listing_sequence > ?))";
            }
            case HIGHEST_PRICE -> {
                order = "price_cents DESC, listing_sequence DESC";
                cursor = "(price_cents < ? OR "
                        + "(price_cents = ? AND listing_sequence < ?))";
            }
            default -> throw new IllegalStateException("Unknown auction listing sort.");
        }
        boolean hasCursor = request.after().isPresent();
        String sql = "SELECT * FROM auction_listings WHERE state = 'ACTIVE'"
                + (hasCursor ? " AND " + cursor : "")
                + " ORDER BY " + order + " LIMIT ?";
        List<AuctionListingSnapshot> rows = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            int parameter = 1;
            if (hasCursor) {
                AuctionPageCursor after = request.after().orElseThrow();
                statement.setLong(parameter++, after.primaryValue());
                statement.setLong(parameter++, after.primaryValue());
                statement.setLong(parameter++, after.listingSequence());
            }
            statement.setInt(parameter, request.limit());
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    rows.add(readListing(result));
                }
            }
        }
        return List.copyOf(rows);
    }

    List<AuctionListingSnapshot> listingsById(List<UUID> listingIds)
            throws SQLException {
        if (listingIds.isEmpty()) {
            return List.of();
        }
        String placeholders = String.join(
                ",", java.util.Collections.nCopies(listingIds.size(), "?"));
        List<AuctionListingSnapshot> rows = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT * FROM auction_listings WHERE listing_id IN (" + placeholders + ")")) {
            for (int index = 0; index < listingIds.size(); index++) {
                statement.setBytes(index + 1, MoneySql.uuidBytes(listingIds.get(index)));
            }
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    rows.add(readListing(result));
                }
            }
        }
        return List.copyOf(rows);
    }

    List<AuctionDeliverySnapshot> claims(UUID ownerId, int limit) throws SQLException {
        List<AuctionDeliverySnapshot> deliveries = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT delivery.*, listing.item_bytes, listing.item_sha256
                FROM auction_deliveries delivery
                JOIN auction_listings listing ON listing.listing_id = delivery.listing_id
                WHERE delivery.owner_uuid = ? AND delivery.state IN ('PENDING', 'LEASED')
                ORDER BY delivery.delivery_sequence
                LIMIT ?
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(ownerId));
            statement.setInt(2, limit);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    deliveries.add(readDelivery(rows));
                }
            }
        }
        return List.copyOf(deliveries);
    }

    List<AuctionSellerNotificationSnapshot> notifications(UUID sellerId, int limit)
            throws SQLException {
        List<AuctionSellerNotificationSnapshot> notifications = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT notification_sequence, notification_id, listing_id,
                       seller_uuid, received_cents, created_at_ms
                FROM auction_seller_notifications
                WHERE seller_uuid = ? AND state = 'PENDING'
                ORDER BY notification_sequence
                LIMIT ?
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(sellerId));
            statement.setInt(2, limit);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    notifications.add(new AuctionSellerNotificationSnapshot(
                            rows.getLong("notification_sequence"),
                            MoneySql.uuid(rows.getBytes("notification_id")),
                            MoneySql.uuid(rows.getBytes("listing_id")),
                            MoneySql.uuid(rows.getBytes("seller_uuid")),
                            MoneyAmount.ofCents(rows.getLong("received_cents")),
                            Instant.ofEpochMilli(rows.getLong("created_at_ms"))));
                }
            }
        }
        return List.copyOf(notifications);
    }

    AuctionStorageResult acknowledgeNotification(UUID notificationId, UUID sellerId)
            throws SQLException {
        UUID listingId = null;
        String state = null;
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT listing_id, seller_uuid, state
                FROM auction_seller_notifications
                WHERE notification_id = ?
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(notificationId));
            try (ResultSet rows = statement.executeQuery()) {
                if (rows.next()) {
                    listingId = MoneySql.uuid(rows.getBytes("listing_id"));
                    if (!sellerId.equals(MoneySql.uuid(rows.getBytes("seller_uuid")))) {
                        return result(
                                notificationId, AuctionStorageStatus.ILLEGAL_STATE,
                                null, null, "NOT_NOTIFICATION_OWNER");
                    }
                    state = rows.getString("state");
                }
            }
        }
        if (listingId == null) {
            return result(
                    notificationId, AuctionStorageStatus.NOT_FOUND,
                    null, null, "NOTIFICATION_NOT_FOUND");
        }
        if ("DELIVERED".equals(state)) {
            return result(
                    notificationId, AuctionStorageStatus.ALREADY_APPLIED,
                    findListing(listingId), null, "");
        }
        try (PreparedStatement update = connection.prepareStatement(
                """
                UPDATE auction_seller_notifications
                SET state = 'DELIVERED', delivered_at_ms = ?
                WHERE notification_id = ? AND seller_uuid = ? AND state = 'PENDING'
                """)) {
            update.setLong(1, now());
            update.setBytes(2, MoneySql.uuidBytes(notificationId));
            update.setBytes(3, MoneySql.uuidBytes(sellerId));
            requireOne(update, "acknowledge auction seller notification");
        }
        return result(
                notificationId, AuctionStorageStatus.APPLIED,
                findListing(listingId), null, "");
    }

    AuctionStorageResult leaseDelivery(UUID deliveryId, UUID ownerId, UUID leaseToken)
            throws SQLException {
        AuctionDeliverySnapshot delivery = findDelivery(deliveryId);
        if (delivery == null) {
            return result(deliveryId, AuctionStorageStatus.NOT_FOUND, null, null, "DELIVERY_NOT_FOUND");
        }
        AuctionListingSnapshot listing = findListing(delivery.listingId());
        if (!delivery.ownerId().equals(ownerId)) {
            return result(deliveryId, AuctionStorageStatus.ILLEGAL_STATE, listing, delivery, "NOT_DELIVERY_OWNER");
        }
        if (delivery.state() == AuctionDeliveryState.LEASED
                && delivery.leaseToken().filter(leaseToken::equals).isPresent()) {
            return result(deliveryId, AuctionStorageStatus.ALREADY_APPLIED, listing, delivery, "");
        }
        if (delivery.state() != AuctionDeliveryState.PENDING) {
            return result(deliveryId, AuctionStorageStatus.ILLEGAL_STATE, listing, delivery, "DELIVERY_NOT_PENDING");
        }
        try (PreparedStatement update = connection.prepareStatement(
                """
                UPDATE auction_deliveries
                SET state = 'LEASED', lease_token = ?, lease_started_at_ms = ?
                WHERE delivery_id = ? AND owner_uuid = ? AND state = 'PENDING'
                """)) {
            update.setBytes(1, MoneySql.uuidBytes(leaseToken));
            update.setLong(2, now());
            update.setBytes(3, MoneySql.uuidBytes(deliveryId));
            update.setBytes(4, MoneySql.uuidBytes(ownerId));
            requireOne(update, "lease auction delivery");
        }
        return result(
                deliveryId,
                AuctionStorageStatus.APPLIED,
                listing,
                findDelivery(deliveryId),
                "");
    }

    AuctionStorageResult completeDelivery(
            UUID deliveryId,
            UUID ownerId,
            UUID leaseToken,
            byte[] proof
    ) throws SQLException {
        AuctionDeliverySnapshot delivery = findDelivery(deliveryId);
        if (delivery == null) {
            return result(deliveryId, AuctionStorageStatus.NOT_FOUND, null, null, "DELIVERY_NOT_FOUND");
        }
        AuctionListingSnapshot listing = findListing(delivery.listingId());
        if (delivery.state() == AuctionDeliveryState.DELIVERED
                && delivery.ownerId().equals(ownerId)
                && delivery.leaseToken().filter(leaseToken::equals).isPresent()
                && MessageDigest.isEqual(
                        deliveryProof(delivery),
                        proof == null ? new byte[0] : proof)) {
            return result(deliveryId, AuctionStorageStatus.ALREADY_APPLIED, listing, delivery, "");
        }
        if (!delivery.ownerId().equals(ownerId)
                || delivery.state() != AuctionDeliveryState.LEASED
                || delivery.leaseToken().filter(leaseToken::equals).isEmpty()
                || proof == null || proof.length != 32
                || !MessageDigest.isEqual(deliveryProof(delivery), proof)) {
            return result(deliveryId, AuctionStorageStatus.ILLEGAL_STATE, listing, delivery, "DELIVERY_PROOF_INVALID");
        }
        try (PreparedStatement update = connection.prepareStatement(
                """
                UPDATE auction_deliveries
                SET state = 'DELIVERED', durability_proof_sha256 = ?, delivered_at_ms = ?
                WHERE delivery_id = ? AND owner_uuid = ? AND state = 'LEASED' AND lease_token = ?
                """)) {
            update.setBytes(1, proof);
            update.setLong(2, now());
            update.setBytes(3, MoneySql.uuidBytes(deliveryId));
            update.setBytes(4, MoneySql.uuidBytes(ownerId));
            update.setBytes(5, MoneySql.uuidBytes(leaseToken));
            requireOne(update, "complete auction delivery");
        }
        return result(
                deliveryId,
                AuctionStorageStatus.APPLIED,
                listing,
                findDelivery(deliveryId),
                "");
    }

    AuctionListingSnapshot findListing(UUID listingId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT * FROM auction_listings WHERE listing_id = ?")) {
            statement.setBytes(1, MoneySql.uuidBytes(listingId));
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return null;
                }
                AuctionListingSnapshot listing = readListing(rows);
                if (rows.next()) {
                    throw new SQLException("Duplicate auction listing identity.");
                }
                return listing;
            }
        }
    }

    AuctionIntegrityReport integrityReport() throws SQLException {
        List<String> violations = new ArrayList<>();
        long listingCount = count("SELECT COUNT(*) FROM auction_listings");
        long deliveryCount = count("SELECT COUNT(*) FROM auction_deliveries");
        addCountViolation(
                violations,
                """
                SELECT COUNT(*)
                FROM auction_listings listing
                WHERE (
                    SELECT COUNT(*) FROM auction_listing_transitions transition
                    WHERE transition.listing_id = listing.listing_id
                ) <> listing.revision + 1
                """,
                "LISTING_TRANSITION_COUNT");
        addCountViolation(
                violations,
                """
                SELECT COUNT(*)
                FROM auction_listings listing
                WHERE NOT EXISTS (
                    SELECT 1 FROM auction_listing_transitions transition
                    WHERE transition.listing_id = listing.listing_id
                      AND transition.revision = listing.revision
                      AND transition.to_state = listing.state
                )
                """,
                "LISTING_TRANSITION_HEAD");
        addCountViolation(
                violations,
                """
                SELECT COUNT(*)
                FROM auction_listings listing
                WHERE (
                    (
                        listing.state IN ('SOLD', 'EXPIRED')
                        OR (listing.state = 'CANCELLED' AND listing.activated_at_ms IS NOT NULL)
                    )
                    AND (SELECT COUNT(*) FROM auction_deliveries delivery
                         WHERE delivery.listing_id = listing.listing_id) <> 1
                ) OR (
                    (
                        listing.state IN ('PREPARING', 'ACTIVE')
                        OR (listing.state = 'CANCELLED' AND listing.activated_at_ms IS NULL)
                    )
                    AND EXISTS (SELECT 1 FROM auction_deliveries delivery
                                WHERE delivery.listing_id = listing.listing_id)
                )
                """,
                "DELIVERY_CARDINALITY");
        addCountViolation(
                violations,
                """
                SELECT COUNT(*)
                FROM auction_listings listing
                LEFT JOIN money_transactions transaction_row
                  ON transaction_row.operation_id = listing.purchase_operation_id
                WHERE listing.state = 'SOLD'
                  AND (
                    transaction_row.operation_id IS NULL
                    OR transaction_row.state <> 'POSTED'
                    OR transaction_row.reason_code <> 'AUCTION_SETTLEMENT'
                    OR transaction_row.result_code <> 'APPLIED'
                  )
                """,
                "SOLD_MONEY_LINK");
        if (tableExists("auction_moderation_attempts")) {
            addCountViolation(
                    violations,
                    """
                SELECT COUNT(*)
                FROM auction_listing_transitions transition
                WHERE transition.cause_code = 'ADMIN_CANCELLED'
                  AND (
                    transition.from_state <> 'ACTIVE'
                    OR transition.to_state <> 'CANCELLED'
                    OR (SELECT COUNT(*)
                        FROM auction_moderation_attempts attempt
                        WHERE attempt.listing_id = transition.listing_id
                          AND attempt.expected_revision + 1 = transition.revision
                          AND attempt.result_code = 'APPLIED'
                          AND attempt.payload_sha256 = transition.proof_sha256) <> 1
                  )
                    """,
                    "ADMIN_CANCEL_TRANSITION_AUDIT");
            addCountViolation(
                    violations,
                    """
                SELECT COUNT(*)
                FROM auction_moderation_attempts attempt
                WHERE attempt.result_code = 'APPLIED'
                  AND NOT EXISTS (
                    SELECT 1
                    FROM auction_listing_transitions transition
                    WHERE transition.listing_id = attempt.listing_id
                      AND transition.revision = attempt.expected_revision + 1
                      AND transition.cause_code = 'ADMIN_CANCELLED'
                      AND transition.proof_sha256 = attempt.payload_sha256
                  )
                    """,
                    "ADMIN_CANCEL_ATTEMPT_TRANSITION");
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT listing_id, item_bytes, item_sha256 FROM auction_listings");
             ResultSet rows = statement.executeQuery()) {
            while (rows.next()) {
                byte[] bytes = rows.getBytes("item_bytes");
                byte[] expected = rows.getBytes("item_sha256");
                if (bytes == null || expected == null
                        || !MessageDigest.isEqual(sha256(bytes), expected)) {
                    if (violations.size() < 100) {
                        violations.add("ITEM_FINGERPRINT:"
                                + MoneySql.uuid(rows.getBytes("listing_id")));
                    }
                }
            }
        }
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT delivery.delivery_id, delivery.kind, delivery.state,
                       delivery.durability_proof_sha256,
                       listing.item_sha256
                FROM auction_deliveries delivery
                JOIN auction_listings listing ON listing.listing_id = delivery.listing_id
                WHERE delivery.state = 'DELIVERED'
                """);
             ResultSet rows = statement.executeQuery()) {
            while (rows.next()) {
                UUID deliveryId = MoneySql.uuid(rows.getBytes("delivery_id"));
                AuctionDeliveryKind kind;
                try {
                    kind = AuctionDeliveryKind.valueOf(rows.getString("kind"));
                } catch (IllegalArgumentException exception) {
                    if (violations.size() < 100) {
                        violations.add("DELIVERY_KIND:" + deliveryId);
                    }
                    continue;
                }
                byte[] expected = deliveryProof(
                        deliveryId,
                        rows.getBytes("item_sha256"),
                        kind);
                if (!MessageDigest.isEqual(
                        expected,
                        rows.getBytes("durability_proof_sha256"))) {
                    if (violations.size() < 100) {
                        violations.add("DELIVERY_PROOF:" + deliveryId);
                    }
                }
            }
        }
        long violationCount = violations.size();
        return new AuctionIntegrityReport(
                Instant.ofEpochMilli(now()),
                violationCount == 0L,
                listingCount,
                deliveryCount,
                violationCount,
                violations);
    }

    private boolean tableExists(String name) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT COUNT(*) FROM sqlite_schema
                WHERE type = 'table' AND name = ?
                """)) {
            statement.setString(1, name);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() && rows.getLong(1) == 1L;
            }
        }
    }

    AuctionDeliverySnapshot findDelivery(UUID deliveryId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT delivery.*, listing.item_bytes, listing.item_sha256
                FROM auction_deliveries delivery
                JOIN auction_listings listing ON listing.listing_id = delivery.listing_id
                WHERE delivery.delivery_id = ?
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(deliveryId));
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? readDelivery(rows) : null;
            }
        }
    }

    private AuctionStorageResult returnListing(
            AuctionListingSnapshot listing,
            AuctionListingState terminal,
            String cause,
            long happenedAt
    ) throws SQLException {
        return returnListing(listing, terminal, cause, listing.itemSha256(), happenedAt);
    }

    private AuctionStorageResult returnListing(
            AuctionListingSnapshot listing,
            AuctionListingState terminal,
            String cause,
            byte[] proof,
            long happenedAt
    ) throws SQLException {
        try (PreparedStatement update = connection.prepareStatement(
                """
                UPDATE auction_listings
                SET state = ?, revision = revision + 1, terminal_at_ms = ?
                WHERE listing_id = ? AND state = 'ACTIVE' AND revision = ?
                """)) {
            update.setString(1, terminal.name());
            update.setLong(2, happenedAt);
            update.setBytes(3, MoneySql.uuidBytes(listing.listingId()));
            update.setInt(4, listing.revision());
            requireOne(update, "terminate auction listing");
        }
        insertTransition(
                listing.listingId(),
                listing.revision() + 1,
                AuctionListingState.ACTIVE,
                terminal,
                cause,
                proof,
                happenedAt);
        AuctionDeliverySnapshot delivery = insertDelivery(
                listing,
                listing.sellerId(),
                AuctionDeliveryKind.SELLER_RETURN,
                happenedAt);
        return result(
                listing.listingId(),
                AuctionStorageStatus.APPLIED,
                findListing(listing.listingId()),
                delivery,
                "");
    }

    private AuctionDeliverySnapshot insertDelivery(
            AuctionListingSnapshot listing,
            UUID ownerId,
            AuctionDeliveryKind kind,
            long happenedAt
    ) throws SQLException {
        UUID deliveryId = deterministicId(listing.listingId(), "delivery:" + kind.name());
        try (PreparedStatement insert = connection.prepareStatement(
                """
                INSERT INTO auction_deliveries(
                    delivery_id, listing_id, owner_uuid, kind, state, created_at_ms
                ) VALUES (?, ?, ?, ?, 'PENDING', ?)
                """)) {
            insert.setBytes(1, MoneySql.uuidBytes(deliveryId));
            insert.setBytes(2, MoneySql.uuidBytes(listing.listingId()));
            insert.setBytes(3, MoneySql.uuidBytes(ownerId));
            insert.setString(4, kind.name());
            insert.setLong(5, happenedAt);
            requireOne(insert, "create auction delivery");
        }
        return findDelivery(deliveryId);
    }

    private void insertSellerNotification(
            AuctionListingSnapshot listing,
            UUID buyerId,
            long happenedAt
    ) throws SQLException {
        UUID notificationId = deterministicId(listing.listingId(), "seller-notification");
        try (PreparedStatement insert = connection.prepareStatement(
                """
                INSERT INTO auction_seller_notifications(
                    notification_id, listing_id, seller_uuid, buyer_uuid,
                    received_cents, state, created_at_ms
                ) VALUES (?, ?, ?, ?, ?, 'PENDING', ?)
                """)) {
            insert.setBytes(1, MoneySql.uuidBytes(notificationId));
            insert.setBytes(2, MoneySql.uuidBytes(listing.listingId()));
            insert.setBytes(3, MoneySql.uuidBytes(listing.sellerId()));
            insert.setBytes(4, MoneySql.uuidBytes(buyerId));
            insert.setLong(5, listing.price().cents());
            insert.setLong(6, happenedAt);
            requireOne(insert, "create auction seller notification");
        }
    }

    private AuctionDeliverySnapshot findDeliveryByListing(UUID listingId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT delivery.*, listing.item_bytes, listing.item_sha256
                FROM auction_deliveries delivery
                JOIN auction_listings listing ON listing.listing_id = delivery.listing_id
                WHERE delivery.listing_id = ?
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(listingId));
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? readDelivery(rows) : null;
            }
        }
    }

    private AuctionListingSnapshot readListing(ResultSet rows) throws SQLException {
        byte[] buyer = rows.getBytes("buyer_uuid");
        byte[] operation = rows.getBytes("purchase_operation_id");
        try {
            return new AuctionListingSnapshot(
                    rows.getLong("listing_sequence"),
                    MoneySql.uuid(rows.getBytes("listing_id")),
                    MoneySql.uuid(rows.getBytes("seller_uuid")),
                    MoneyAmount.ofCents(rows.getLong("price_cents")),
                    rows.getString("material_key"),
                    rows.getInt("quantity"),
                    rows.getInt("serialization_version"),
                    rows.getInt("server_data_version"),
                    rows.getBytes("item_bytes"),
                    rows.getBytes("item_sha256"),
                    AuctionListingState.valueOf(rows.getString("state")),
                    rows.getInt("revision"),
                    Instant.ofEpochMilli(rows.getLong("created_at_ms")),
                    Instant.ofEpochMilli(rows.getLong("expires_at_ms")),
                    buyer == null ? Optional.empty() : Optional.of(MoneySql.uuid(buyer)),
                    operation == null
                            ? Optional.empty() : Optional.of(MoneySql.uuid(operation)),
                    rows.getString("failure_code"));
        } catch (IllegalArgumentException exception) {
            throw new AuctionIsolationException("Invalid auction listing row.", exception);
        }
    }

    private AuctionDeliverySnapshot readDelivery(ResultSet rows) throws SQLException {
        byte[] lease = rows.getBytes("lease_token");
        try {
            return new AuctionDeliverySnapshot(
                    MoneySql.uuid(rows.getBytes("delivery_id")),
                    MoneySql.uuid(rows.getBytes("listing_id")),
                    MoneySql.uuid(rows.getBytes("owner_uuid")),
                    AuctionDeliveryKind.valueOf(rows.getString("kind")),
                    AuctionDeliveryState.valueOf(rows.getString("state")),
                    rows.getBytes("item_bytes"),
                    rows.getBytes("item_sha256"),
                    lease == null ? Optional.empty() : Optional.of(MoneySql.uuid(lease)),
                    Instant.ofEpochMilli(rows.getLong("created_at_ms")),
                    rows.getString("failure_code"));
        } catch (IllegalArgumentException exception) {
            throw new AuctionIsolationException("Invalid auction delivery row.", exception);
        }
    }

    private void insertTransition(
            UUID listingId,
            int revision,
            AuctionListingState from,
            AuctionListingState to,
            String cause,
            byte[] proof,
            long happenedAt
    ) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement(
                """
                INSERT INTO auction_listing_transitions(
                    listing_id, revision, from_state, to_state, cause_code,
                    proof_sha256, happened_at_ms
                ) VALUES (?, ?, ?, ?, ?, ?, ?)
                """)) {
            insert.setBytes(1, MoneySql.uuidBytes(listingId));
            insert.setInt(2, revision);
            if (from == null) {
                insert.setNull(3, Types.VARCHAR);
            } else {
                insert.setString(3, from.name());
            }
            insert.setString(4, to.name());
            insert.setString(5, cause);
            if (proof == null) {
                insert.setNull(6, Types.BLOB);
            } else {
                insert.setBytes(6, proof);
            }
            insert.setLong(7, happenedAt);
            requireOne(insert, "record auction transition");
        }
    }

    private static UUID deterministicId(UUID listingId, String purpose) {
        return UUID.nameUUIDFromBytes(
                (listingId + ":" + purpose).getBytes(StandardCharsets.US_ASCII));
    }

    private long count(String sql) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet rows = statement.executeQuery()) {
            if (!rows.next()) {
                throw new SQLException("Auction integrity query returned no count.");
            }
            return rows.getLong(1);
        }
    }

    private void addCountViolation(
            List<String> violations,
            String sql,
            String code
    ) throws SQLException {
        long count = count(sql);
        if (count > 0L && violations.size() < 100) {
            violations.add(code + ":" + count);
        }
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable.", exception);
        }
    }

    private static byte[] deliveryProof(AuctionDeliverySnapshot delivery) {
        return deliveryProof(
                delivery.deliveryId(),
                delivery.itemSha256(),
                delivery.kind());
    }

    private static byte[] deliveryProof(
            UUID deliveryId,
            byte[] manifest,
            AuctionDeliveryKind kind
    ) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(deliveryId.toString().getBytes(StandardCharsets.US_ASCII));
            digest.update((byte) 0);
            digest.update(manifest);
            digest.update((byte) 0);
            digest.update((kind == AuctionDeliveryKind.BUYER_PURCHASE
                    ? "AUCTION_DELIVERED" : "AUCTION_RECLAIMED")
                    .getBytes(StandardCharsets.US_ASCII));
            return digest.digest();
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable.", exception);
        }
    }

    private static byte[] purchasePayload(AuctionPurchaseRequest request) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(MoneySql.uuidBytes(request.operationId()));
            digest.update(MoneySql.uuidBytes(request.listingId()));
            digest.update(java.nio.ByteBuffer.allocate(Integer.BYTES)
                    .putInt(request.expectedRevision()).array());
            digest.update(MoneySql.uuidBytes(request.buyerId()));
            return digest.digest();
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable.", exception);
        }
    }

    byte[] purchasePayloadHash(AuctionPurchaseRequest request) {
        return purchasePayload(request);
    }

    private long now() {
        return Math.max(0L, clock.millis());
    }

    private static AuctionStorageResult result(
            UUID subject,
            AuctionStorageStatus status,
            AuctionListingSnapshot listing,
            AuctionDeliverySnapshot delivery,
            String failure
    ) {
        return new AuctionStorageResult(
                subject,
                status,
                Optional.ofNullable(listing),
                Optional.ofNullable(delivery),
                failure);
    }

    private static void requireOne(PreparedStatement statement, String action) throws SQLException {
        if (statement.executeUpdate() != 1) {
            throw new SQLException("Could not " + action + ".");
        }
    }

    record PurchaseAttempt(
            UUID listingId,
            int expectedRevision,
            UUID buyerId,
            byte[] payloadHash,
            AuctionStorageStatus status
    ) {
        PurchaseAttempt {
            payloadHash = payloadHash.clone();
        }

        @Override
        public byte[] payloadHash() {
            return payloadHash.clone();
        }
    }
}

final class AuctionIsolationException extends SQLException {
    AuctionIsolationException(String message) {
        super(message);
    }

    AuctionIsolationException(String message, Throwable cause) {
        super(message, cause);
    }
}
