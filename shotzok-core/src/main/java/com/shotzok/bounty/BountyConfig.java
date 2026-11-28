package com.shotzok.bounty;

import com.shotzok.economy.auction.AuctionMessage;
import com.shotzok.economy.auction.AuctionSearchInputConfig;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/** The validated owner configuration for the Bounty feature. */
public record BountyConfig(
        boolean enabled,
        String usePermission,
        String addPermission,
        BountyLimits limits,
        BountyPolicy policy,
        BountySort defaultSort,
        boolean headOpensAddFlow,
        boolean broadcastPlacements,
        boolean broadcastPayouts,
        boolean notifyTarget,
        boolean notifyVictim,
        String currencySymbol,
        BountyGuiConfig gui,
        AuctionSearchInputConfig searchInput,
        BountyAddInputConfig addInput,
        BountySounds sounds,
        Map<BountyMessageKey, AuctionMessage> messages
) {
    public BountyConfig {
        Objects.requireNonNull(usePermission, "usePermission");
        Objects.requireNonNull(addPermission, "addPermission");
        Objects.requireNonNull(limits, "limits");
        Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(defaultSort, "defaultSort");
        Objects.requireNonNull(currencySymbol, "currencySymbol");
        Objects.requireNonNull(gui, "gui");
        Objects.requireNonNull(searchInput, "searchInput");
        Objects.requireNonNull(addInput, "addInput");
        Objects.requireNonNull(sounds, "sounds");
        messages = Map.copyOf(new EnumMap<>(Objects.requireNonNull(messages, "messages")));

        if (usePermission.isBlank() || addPermission.isBlank()) {
            throw new IllegalArgumentException("Bounty permissions cannot be blank.");
        }
        if (currencySymbol.isEmpty() || currencySymbol.length() > 8) {
            throw new IllegalArgumentException("The bounty currency symbol must be 1-8 characters.");
        }
        if (messages.size() != BountyMessageKey.values().length) {
            throw new IllegalArgumentException("Every Bounty message must be configured.");
        }
    }

    public AuctionMessage message(BountyMessageKey key) {
        return Objects.requireNonNull(messages.get(key), "Missing Bounty message.");
    }
}
