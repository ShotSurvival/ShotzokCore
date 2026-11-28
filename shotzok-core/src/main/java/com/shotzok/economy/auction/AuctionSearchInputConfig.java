package com.shotzok.economy.auction;

import java.time.Duration;
import java.util.Objects;

public record AuctionSearchInputConfig(
        AuctionSearchInputMode modernJava,
        AuctionSearchInputMode bedrock,
        AuctionSearchInputMode legacyJava,
        AuctionSearchInputMode fallback,
        Duration timeout,
        String dialogTitle,
        String dialogLabel,
        String dialogPlaceholder,
        String dialogCancel,
        String dialogSearch,
        int dialogWidth,
        String bedrockTitle,
        String bedrockLabel,
        String bedrockPlaceholder,
        String signPrompt,
        String signDefault
) {
    public AuctionSearchInputConfig {
        Objects.requireNonNull(modernJava, "modernJava");
        Objects.requireNonNull(bedrock, "bedrock");
        Objects.requireNonNull(legacyJava, "legacyJava");
        Objects.requireNonNull(fallback, "fallback");
        Objects.requireNonNull(timeout, "timeout");
        Objects.requireNonNull(dialogTitle, "dialogTitle");
        Objects.requireNonNull(dialogLabel, "dialogLabel");
        Objects.requireNonNull(dialogPlaceholder, "dialogPlaceholder");
        Objects.requireNonNull(dialogCancel, "dialogCancel");
        Objects.requireNonNull(dialogSearch, "dialogSearch");
        Objects.requireNonNull(bedrockTitle, "bedrockTitle");
        Objects.requireNonNull(bedrockLabel, "bedrockLabel");
        Objects.requireNonNull(bedrockPlaceholder, "bedrockPlaceholder");
        Objects.requireNonNull(signPrompt, "signPrompt");
        Objects.requireNonNull(signDefault, "signDefault");
        if (timeout.compareTo(Duration.ofSeconds(5)) < 0
                || timeout.compareTo(Duration.ofMinutes(5)) > 0
                || dialogWidth < 100 || dialogWidth > 1024
                || fallback != AuctionSearchInputMode.ANVIL
                || modernJava == AuctionSearchInputMode.FORM
                || bedrock == AuctionSearchInputMode.DIALOG
                || legacyJava == AuctionSearchInputMode.DIALOG
                || legacyJava == AuctionSearchInputMode.FORM
                || dialogTitle.isBlank() || dialogLabel.isBlank()
                || dialogCancel.isBlank() || dialogSearch.isBlank()
                || bedrockTitle.isBlank() || bedrockLabel.isBlank()
                || signPrompt.isBlank()
                || dialogTitle.length() > 256 || dialogLabel.length() > 256
                || dialogPlaceholder.length() > 256 || dialogCancel.length() > 256
                || dialogSearch.length() > 256 || bedrockTitle.length() > 256
                || bedrockLabel.length() > 256 || bedrockPlaceholder.length() > 256
                || signPrompt.length() > 256 || signDefault.length() > 256) {
            throw new IllegalArgumentException("Invalid adaptive auction search input configuration.");
        }
    }
}
