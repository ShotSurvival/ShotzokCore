package com.shotzok.economy.auction;

import com.shotzok.economy.money.MoneyAmount;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

public record AuctionConfig(
        boolean enabled,
        Duration listingDuration,
        int maximumActiveListings,
        List<AuctionListingLimitOverride> activeListingLimitOverrides,
        MoneyAmount minimumPrice,
        MoneyAmount maximumPrice,
        int maximumSerializedItemBytes,
        int workerBatchSize,
        long workerIntervalTicks,
        long workerFailureBackoffTicks,
        int shutdownTimeoutMillis,
        String usePermission,
        String sellPermission,
        String buyPermission,
        String confirmationTitle,
        int previewSlot,
        int confirmSlot,
        int cancelSlot,
        AuctionButtonConfig confirmButton,
        AuctionButtonConfig cancelButton,
        AuctionBrowseConfig browse,
        AuctionSearchConfig search,
        AuctionSearchInputConfig searchInput,
        AuctionPurchaseGuiConfig purchase,
        AuctionYoursConfig yours,
        AuctionShulkerPreviewConfig shulkerPreview,
        Map<AuctionMessageKey, AuctionMessage> messages,
        AuctionSounds sounds,
        AuctionUiText uiText,
        AuctionRankBenefits rankBenefits
) {
    public AuctionConfig(
        boolean enabled,
        Duration listingDuration,
        int maximumActiveListings,
        List<AuctionListingLimitOverride> activeListingLimitOverrides,
        MoneyAmount minimumPrice,
        MoneyAmount maximumPrice,
        int maximumSerializedItemBytes,
        int workerBatchSize,
        long workerIntervalTicks,
        long workerFailureBackoffTicks,
        int shutdownTimeoutMillis,
        String usePermission,
        String sellPermission,
        String buyPermission,
        String confirmationTitle,
        int previewSlot,
        int confirmSlot,
        int cancelSlot,
        AuctionButtonConfig confirmButton,
        AuctionButtonConfig cancelButton,
        AuctionBrowseConfig browse,
        AuctionSearchConfig search,
        AuctionSearchInputConfig searchInput,
        AuctionPurchaseGuiConfig purchase,
        AuctionYoursConfig yours,
        AuctionShulkerPreviewConfig shulkerPreview,
        Map<AuctionMessageKey, AuctionMessage> messages,
        AuctionSounds sounds,
        AuctionUiText uiText
    ) {
        this(enabled, listingDuration, maximumActiveListings, activeListingLimitOverrides, minimumPrice, maximumPrice, maximumSerializedItemBytes, workerBatchSize, workerIntervalTicks, workerFailureBackoffTicks, shutdownTimeoutMillis, usePermission, sellPermission, buyPermission, confirmationTitle, previewSlot, confirmSlot, cancelSlot, confirmButton, cancelButton, browse, search, searchInput, purchase, yours, shulkerPreview, messages, sounds, uiText, AuctionRankBenefits.DEFAULTS);
    }

    /** Uses the shipped defaults for every optional {@link AuctionUiText} string. */
    public AuctionConfig(
            boolean enabled,
            Duration listingDuration,
            int maximumActiveListings,
            List<AuctionListingLimitOverride> activeListingLimitOverrides,
            MoneyAmount minimumPrice,
            MoneyAmount maximumPrice,
            int maximumSerializedItemBytes,
            int workerBatchSize,
            long workerIntervalTicks,
            long workerFailureBackoffTicks,
            int shutdownTimeoutMillis,
            String usePermission,
            String sellPermission,
            String buyPermission,
            String confirmationTitle,
            int previewSlot,
            int confirmSlot,
            int cancelSlot,
            AuctionButtonConfig confirmButton,
            AuctionButtonConfig cancelButton,
            AuctionBrowseConfig browse,
            AuctionSearchConfig search,
            AuctionSearchInputConfig searchInput,
            AuctionPurchaseGuiConfig purchase,
            AuctionYoursConfig yours,
            AuctionShulkerPreviewConfig shulkerPreview,
            Map<AuctionMessageKey, AuctionMessage> messages,
            AuctionSounds sounds
    ) {
        this(enabled, listingDuration, maximumActiveListings, activeListingLimitOverrides,
                minimumPrice, maximumPrice, maximumSerializedItemBytes, workerBatchSize,
                workerIntervalTicks, workerFailureBackoffTicks, shutdownTimeoutMillis,
                usePermission, sellPermission, buyPermission, confirmationTitle,
                previewSlot, confirmSlot, cancelSlot, confirmButton, cancelButton,
                browse, search, searchInput, purchase, yours, shulkerPreview,
                messages, sounds, AuctionUiText.DEFAULTS);
    }

    public AuctionConfig {
        Objects.requireNonNull(rankBenefits, "rankBenefits");
        Objects.requireNonNull(listingDuration, "listingDuration");
        activeListingLimitOverrides = List.copyOf(Objects.requireNonNull(
                activeListingLimitOverrides, "activeListingLimitOverrides"));
        Objects.requireNonNull(minimumPrice, "minimumPrice");
        Objects.requireNonNull(maximumPrice, "maximumPrice");
        Objects.requireNonNull(usePermission, "usePermission");
        Objects.requireNonNull(sellPermission, "sellPermission");
        Objects.requireNonNull(buyPermission, "buyPermission");
        Objects.requireNonNull(confirmationTitle, "confirmationTitle");
        Objects.requireNonNull(confirmButton, "confirmButton");
        Objects.requireNonNull(cancelButton, "cancelButton");
        Objects.requireNonNull(browse, "browse");
        Objects.requireNonNull(search, "search");
        Objects.requireNonNull(searchInput, "searchInput");
        Objects.requireNonNull(purchase, "purchase");
        Objects.requireNonNull(yours, "yours");
        Objects.requireNonNull(shulkerPreview, "shulkerPreview");
        messages = Map.copyOf(Objects.requireNonNull(messages, "messages"));
        Objects.requireNonNull(sounds, "sounds");
        Objects.requireNonNull(uiText, "uiText");
        if (listingDuration.isNegative() || listingDuration.isZero()
                || listingDuration.compareTo(Duration.ofDays(365)) > 0
                || maximumActiveListings < 1 || maximumActiveListings > 10_000
                || !minimumPrice.isPositive()
                || maximumPrice.compareTo(minimumPrice) < 0
                || maximumSerializedItemBytes < 1
                || maximumSerializedItemBytes > 4_194_304
                || workerBatchSize < 1 || workerBatchSize > 1000
                || workerIntervalTicks < 20L || workerIntervalTicks > 72_000L
                || workerFailureBackoffTicks < workerIntervalTicks
                || workerFailureBackoffTicks > 720_000L
                || shutdownTimeoutMillis < 100 || shutdownTimeoutMillis > 60_000
                || previewSlot < 0 || previewSlot >= 27
                || confirmSlot < 0 || confirmSlot >= 27
                || cancelSlot < 0 || cancelSlot >= 27
                || previewSlot == confirmSlot || previewSlot == cancelSlot
                || confirmSlot == cancelSlot
                || usePermission.isBlank() || sellPermission.isBlank()
                || buyPermission.isBlank()
                || confirmationTitle.isBlank()) {
            throw new IllegalArgumentException("Invalid auction-house configuration.");
        }
        if (messages.size() != AuctionMessageKey.values().length) {
            throw new IllegalArgumentException("Auction messages are incomplete.");
        }
        Set<String> ids = new HashSet<>();
        Set<String> permissions = new HashSet<>();
        for (AuctionListingLimitOverride override : activeListingLimitOverrides) {
            if (!ids.add(override.id()) || !permissions.add(override.permission())) {
                throw new IllegalArgumentException(
                        "Auction listing-limit overrides must be unique.");
            }
        }
    }

    public Duration listingDuration(Predicate<String> permissions) {
        return rankBenefits.resolve(listingDuration, permissions);
    }

    public int maximumActiveListings(Predicate<String> permissionChecker) {
        Objects.requireNonNull(permissionChecker, "permissionChecker");
        int resolved = maximumActiveListings;
        for (AuctionListingLimitOverride override : activeListingLimitOverrides) {
            if (permissionChecker.test(override.permission())) {
                resolved = Math.max(resolved, override.maximumActiveListings());
            }
        }
        return resolved;
    }

    public AuctionMessage message(AuctionMessageKey key) {
        return Objects.requireNonNull(messages.get(key), "Missing auction message.");
    }
}
