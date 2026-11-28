package com.shotzok.bounty;

import com.shotzok.economy.auction.AuctionButtonConfig;
import com.shotzok.economy.auction.AuctionSearchInputMode;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

/**
 * Routing and presentation for the two-field Add Bounty flow.
 *
 * <p>A modern Java client gets a native dialog carrying both fields plus Cancel and Confirm.
 * Bedrock gets an equivalent custom form. A legacy Java client collects the two values
 * sequentially through sign or anvil input and then confirms in a chest GUI, because no
 * native dialog confirmation is available there.</p>
 */
public record BountyAddInputConfig(
        AuctionSearchInputMode modernJava,
        AuctionSearchInputMode bedrock,
        AuctionSearchInputMode legacyJava,
        AuctionSearchInputMode fallback,
        Duration timeout,
        String dialogTitle,
        String dialogPlayerLabel,
        String dialogPlayerPlaceholder,
        String dialogAmountLabel,
        String dialogAmountPlaceholder,
        String dialogConfirm,
        String dialogCancel,
        int dialogWidth,
        String bedrockTitle,
        String bedrockPlayerLabel,
        String bedrockPlayerPlaceholder,
        String bedrockAmountLabel,
        String bedrockAmountPlaceholder,
        String signPlayerPrompt,
        String signAmountPrompt,
        String anvilPlayerTitle,
        String anvilAmountTitle,
        String confirmTitle,
        int confirmSlot,
        int cancelSlot,
        AuctionButtonConfig confirmButton,
        AuctionButtonConfig cancelButton,
        AuctionButtonConfig confirmSummary,
        int summarySlot
) {
    private static final int CONFIRM_SIZE = 27;
    private static final Duration MINIMUM_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration MAXIMUM_TIMEOUT = Duration.ofMinutes(5);
    private static final int MAXIMUM_TEXT = 256;

    public BountyAddInputConfig {
        Objects.requireNonNull(modernJava, "modernJava");
        Objects.requireNonNull(bedrock, "bedrock");
        Objects.requireNonNull(legacyJava, "legacyJava");
        Objects.requireNonNull(fallback, "fallback");
        Objects.requireNonNull(timeout, "timeout");
        Objects.requireNonNull(confirmButton, "confirmButton");
        Objects.requireNonNull(cancelButton, "cancelButton");
        Objects.requireNonNull(confirmSummary, "confirmSummary");

        List<String> text = List.of(
                dialogTitle, dialogPlayerLabel, dialogPlayerPlaceholder,
                dialogAmountLabel, dialogAmountPlaceholder, dialogConfirm, dialogCancel,
                bedrockTitle, bedrockPlayerLabel, bedrockPlayerPlaceholder,
                bedrockAmountLabel, bedrockAmountPlaceholder,
                signPlayerPrompt, signAmountPrompt,
                anvilPlayerTitle, anvilAmountTitle, confirmTitle);
        for (String value : text) {
            Objects.requireNonNull(value, "bounty add input text");
            if (value.length() > MAXIMUM_TEXT) {
                throw new IllegalArgumentException("Bounty add input text is too long.");
            }
        }
        List<String> required = List.of(
                dialogTitle, dialogPlayerLabel, dialogAmountLabel, dialogConfirm, dialogCancel,
                bedrockTitle, bedrockPlayerLabel, bedrockAmountLabel,
                signPlayerPrompt, signAmountPrompt,
                anvilPlayerTitle, anvilAmountTitle, confirmTitle);
        if (required.stream().anyMatch(String::isBlank)) {
            throw new IllegalArgumentException("Bounty add input text cannot be blank.");
        }

        if (timeout.compareTo(MINIMUM_TIMEOUT) < 0 || timeout.compareTo(MAXIMUM_TIMEOUT) > 0) {
            throw new IllegalArgumentException(
                    "The bounty add input timeout must be between 5 seconds and 5 minutes.");
        }
        if (dialogWidth < 100 || dialogWidth > 1024) {
            throw new IllegalArgumentException("The bounty dialog width must be 100-1024.");
        }
        if (fallback != AuctionSearchInputMode.ANVIL
                || modernJava == AuctionSearchInputMode.FORM
                || bedrock == AuctionSearchInputMode.DIALOG
                || legacyJava == AuctionSearchInputMode.DIALOG
                || legacyJava == AuctionSearchInputMode.FORM) {
            throw new IllegalArgumentException("Invalid bounty add input routing.");
        }
        if (confirmSlot < 0 || confirmSlot >= CONFIRM_SIZE
                || cancelSlot < 0 || cancelSlot >= CONFIRM_SIZE
                || summarySlot < 0 || summarySlot >= CONFIRM_SIZE
                || confirmSlot == cancelSlot
                || confirmSlot == summarySlot
                || cancelSlot == summarySlot) {
            throw new IllegalArgumentException(
                    "Bounty confirmation slots must be unique within slots 0-26.");
        }
    }

    public static int confirmSize() {
        return CONFIRM_SIZE;
    }
}
