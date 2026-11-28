package com.shotzok.vanish;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import org.bukkit.configuration.file.YamlConfiguration;

/** Which vanished-player abilities each staff member has switched on, stored in data/vanish.yml. */
final class VanishAbilityState {
    static final String DATA_ROOT = "abilities";

    private final Map<VanishAbility, Set<UUID>> enabled = new EnumMap<>(VanishAbility.class);

    VanishAbilityState() {
        for (VanishAbility ability : VanishAbility.values()) {
            enabled.put(ability, ConcurrentHashMap.newKeySet());
        }
    }

    boolean enabled(UUID player, VanishAbility ability) {
        return enabled.get(ability).contains(player);
    }

    /** An ability applies only while it is switched on AND the player still holds its permission. */
    boolean allowed(UUID player, VanishAbility ability, boolean hasPermission) {
        return hasPermission && enabled(player, ability);
    }

    void set(UUID player, VanishAbility ability, boolean on) {
        if (on) {
            enabled.get(ability).add(player);
        } else {
            enabled.get(ability).remove(player);
        }
    }

    void clear(UUID player) {
        enabled.values().forEach(players -> players.remove(player));
    }

    void load(YamlConfiguration data, Consumer<String> invalid) {
        enabled.values().forEach(Set::clear);
        for (VanishAbility ability : VanishAbility.values()) {
            for (String value : data.getStringList(DATA_ROOT + "." + ability.id())) {
                try {
                    enabled.get(ability).add(UUID.fromString(value));
                } catch (IllegalArgumentException exception) {
                    invalid.accept(value);
                }
            }
        }
    }

    void save(YamlConfiguration data) {
        for (VanishAbility ability : VanishAbility.values()) {
            List<String> players = enabled.get(ability).stream().map(UUID::toString).sorted().toList();
            data.set(DATA_ROOT + "." + ability.id(), players);
        }
    }
}
