package com.shotzok.economy.player;

import com.shotzok.core.PlayerNames;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.OfflinePlayer;
import org.bukkit.Server;
import org.bukkit.entity.Player;

public final class KnownPlayerRegistry {
    private final Server server;
    private final Map<String, Set<Identity>> byName = new HashMap<>();
    private final Map<UUID, Identity> byUuid = new HashMap<>();

    public KnownPlayerRegistry(Server server) {
        this.server = server;
    }

    public void load() {
        byName.clear();
        byUuid.clear();
        for (OfflinePlayer offline : server.getOfflinePlayers()) {
            String name = offline.getName();
            if (offline.hasPlayedBefore() && valid(name)) {
                remember(offline.getUniqueId(), name);
            }
        }
        for (Player player : server.getOnlinePlayers()) {
            remember(player.getUniqueId(), player.getName());
        }
    }

    public void remember(UUID uuid, String name) {
        if (uuid == null || !valid(name)) {
            return;
        }
        Identity previous = byUuid.put(uuid, new Identity(uuid, name));
        if (previous != null) {
            remove(previous);
        }
        Identity identity = byUuid.get(uuid);
        byName.computeIfAbsent(normalize(name), ignored -> new LinkedHashSet<>()).add(identity);
    }

    public Resolution resolve(String input) {
        try {
            UUID uuid = UUID.fromString(input);
            Identity identity = byUuid.get(uuid);
            return identity == null ? Resolution.unknown() : Resolution.exact(identity);
        } catch (IllegalArgumentException ignored) {
            // Continue with exact local-name resolution.
        }
        if (!valid(input)) {
            return Resolution.unknown();
        }
        Set<Identity> matches = byName.get(normalize(input));
        if (matches == null || matches.isEmpty()) {
            return Resolution.unknown();
        }
        if (matches.size() != 1) {
            return Resolution.ambiguous();
        }
        return Resolution.exact(matches.iterator().next());
    }

    public List<String> onlineSuggestions(String prefix) {
        String normalized = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        List<String> names = new ArrayList<>();
        for (Player player : server.getOnlinePlayers()) {
            if (player.getName().toLowerCase(Locale.ROOT).startsWith(normalized)) {
                names.add(player.getName());
            }
        }
        names.sort(String.CASE_INSENSITIVE_ORDER);
        return List.copyOf(names);
    }

    public List<String> knownSuggestions(String prefix, int maximum) {
        if (maximum < 1 || maximum > 100) {
            throw new IllegalArgumentException("Known-player suggestion bound is invalid.");
        }
        String normalized = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        return byUuid.values().stream()
                .map(Identity::name)
                .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(normalized))
                .distinct()
                .sorted(String.CASE_INSENSITIVE_ORDER)
                .limit(maximum)
                .toList();
    }

    private void remove(Identity identity) {
        Set<Identity> names = byName.get(normalize(identity.name()));
        if (names == null) {
            return;
        }
        names.remove(identity);
        if (names.isEmpty()) {
            byName.remove(normalize(identity.name()));
        }
    }

    private static boolean valid(String value) {
        return PlayerNames.valid(value);
    }

    private static String normalize(String value) {
        return value.toLowerCase(Locale.ROOT);
    }

    public record Identity(UUID uuid, String name) {
    }

    public record Resolution(Status status, Identity identity) {
        static Resolution exact(Identity identity) {
            return new Resolution(Status.EXACT, identity);
        }

        static Resolution unknown() {
            return new Resolution(Status.UNKNOWN, null);
        }

        static Resolution ambiguous() {
            return new Resolution(Status.AMBIGUOUS, null);
        }
    }

    public enum Status {
        EXACT,
        UNKNOWN,
        AMBIGUOUS
    }
}
