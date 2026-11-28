package com.shotzok.settings.api;

import java.util.UUID;
import org.bukkit.entity.Player;

public interface ShotzokSettingsApi {
    boolean advancementFeedbackEnabled(UUID uuid);

    boolean challengeAutoClaimEnabled(UUID uuid);

    boolean challengeAutoClaimAvailable(Player player);

    boolean passiveKeyNotificationsEnabled(Player player);

    boolean tpaAutoAcceptEnabled(UUID uuid);

    boolean tpaChatMessagesEnabled(UUID uuid);

    boolean outgoingTpaConfirmationEnabled(UUID uuid);

    boolean incomingTpaConfirmationEnabled(UUID uuid);

    boolean receiveTpaRequests(UUID uuid);

    boolean receiveTpaHereRequests(UUID uuid);
}
