package com.shotzok.vanish;

import java.util.Locale;
import java.util.Optional;

/**
 * Actions vanish blocks by default that a staff member may switch back on for themselves.
 * Each one needs its own permission on top of {@code shotzokcore.vanish.use}; losing the
 * permission makes the action blocked again even if the player's saved toggle is still on.
 */
public enum VanishAbility {
    COMBAT("combat", 12, "IRON_SWORD", "&fHit entities: %status%", "hitting mobs and players"),
    BUILD("build", 13, "GRASS_BLOCK", "&fBuild: %status%", "breaking and placing blocks"),
    ITEMS("items", 14, "HOPPER", "&fItems: %status%", "picking up and dropping items");

    private final String id;
    private final int defaultSlot;
    private final String defaultMaterial;
    private final String defaultName;
    private final String defaultDescription;

    VanishAbility(String id, int defaultSlot, String defaultMaterial, String defaultName, String defaultDescription) {
        this.id = id;
        this.defaultSlot = defaultSlot;
        this.defaultMaterial = defaultMaterial;
        this.defaultName = defaultName;
        this.defaultDescription = defaultDescription;
    }

    public String id() {
        return id;
    }

    public String permission() {
        return "shotzokcore.vanish.ability." + id;
    }

    /** Menu config path, e.g. {@code menu.combat-toggle}. */
    public String menuPath() {
        return "menu." + id + "-toggle";
    }

    int defaultSlot() {
        return defaultSlot;
    }

    String defaultMaterial() {
        return defaultMaterial;
    }

    String defaultName() {
        return defaultName;
    }

    /** Lower-case phrase used in the default enabled/disabled messages. */
    String defaultDescription() {
        return defaultDescription;
    }

    public static Optional<VanishAbility> byId(String value) {
        if (value == null) {
            return Optional.empty();
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        for (VanishAbility ability : values()) {
            if (ability.id.equals(normalized)) {
                return Optional.of(ability);
            }
        }
        return Optional.empty();
    }
}
