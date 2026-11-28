package com.shotzok.core.ui;

import com.destroystokyo.paper.profile.PlayerProfile;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.inventory.meta.SkullMeta;

/**
 * Applies a player head skin without ever calling Mojang.
 *
 * <p>{@code setOwningPlayer(Bukkit.getOfflinePlayer(uuid))} makes Paper fetch
 * the profile from the session server whenever it is not already cached. A menu
 * that renders 45 heads at once therefore issues 45 lookups, and paging through
 * one quickly earns HTTP 429 and a console full of
 * {@code Couldn't look up profile properties} stack traces.
 *
 * <p>Two kinds of UUID make that permanent rather than transient: Floodgate and
 * Geyser identities, which begin {@code 00000000-0000-0000-0009}, can never
 * resolve at Mojang, so they fail on every single render.
 *
 * <p>{@link PlayerProfile#completeFromCache()} fills the profile from local
 * caches only and returns false rather than reaching the network. A head whose
 * skin is not cached simply renders as the default, which is a much better
 * outcome than rate-limiting the whole server for a cosmetic texture.
 */
public final class PlayerHeads {
    private PlayerHeads() {
    }

    /**
     * Applies the skin for an owner that may be offline.
     *
     * <p>An online player's profile is already loaded, so the ordinary path is
     * used and costs nothing. An offline owner goes through the cache only.
     */
    public static void applyCachedSkin(SkullMeta meta, OfflinePlayer owner) {
        if (meta == null || owner == null) {
            return;
        }
        if (owner.isOnline()) {
            meta.setOwningPlayer(owner);
            return;
        }
        applyCachedSkin(meta, owner.getUniqueId());
    }

    /**
     * Applies the cached skin for {@code playerId}, leaving the head at its
     * default appearance when no cached profile exists.
     *
     * @return true when a cached profile was applied
     */
    public static boolean applyCachedSkin(SkullMeta meta, UUID playerId) {
        if (meta == null || playerId == null) {
            return false;
        }
        try {
            PlayerProfile profile = Bukkit.createProfile(playerId);
            if (!profile.completeFromCache()) {
                return false;
            }
            meta.setPlayerProfile(profile);
            return true;
        } catch (RuntimeException | LinkageError unavailable) {
            // A cosmetic texture must never break menu rendering.
            return false;
        }
    }
}
