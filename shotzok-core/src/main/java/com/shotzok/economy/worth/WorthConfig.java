package com.shotzok.economy.worth;

import com.shotzok.economy.auction.AuctionSearchInputConfig;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import org.bukkit.Material;

record WorthConfig(
        boolean enabled,
        String permission,
        int maximumQueryLength,
        Map<String, Material> aliases,
        WorthGuiConfig gui,
        AuctionSearchInputConfig searchInput,
        WorthSounds sounds,
        Map<WorthMessageKey, WorthMessage> messages
) {
    WorthConfig {
        Objects.requireNonNull(permission, "permission");
        aliases = Map.copyOf(Objects.requireNonNull(aliases, "aliases"));
        Objects.requireNonNull(gui, "gui");
        Objects.requireNonNull(searchInput, "searchInput");
        Objects.requireNonNull(sounds, "sounds");
        messages = Map.copyOf(new EnumMap<>(Objects.requireNonNull(messages, "messages")));
        if (permission.isBlank() || maximumQueryLength < 1 || maximumQueryLength > 256
                || messages.size() != WorthMessageKey.values().length) {
            throw new IllegalArgumentException("Invalid Worth configuration.");
        }
    }

    WorthMessage message(WorthMessageKey key) {
        return Objects.requireNonNull(messages.get(key), "Missing Worth message.");
    }
}
