package com.shotzok.core.text;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.kyori.adventure.text.Component;

/** Canonical lore empty-value handling shared by future config adapters. */
public final class ConfiguredLore {
    private ConfiguredLore() {
    }

    public static List<String> visibleLines(List<String> configured) {
        Objects.requireNonNull(configured, "configured");
        return configured.stream()
                .map(line -> Objects.requireNonNull(line, "lore line"))
                .filter(line -> !line.isEmpty())
                .toList();
    }

    public static List<Component> renderItems(
            List<String> configured,
            Map<String, String> literalPlaceholders
    ) {
        return renderItems(configured, literalPlaceholders, Map.of());
    }

    /**
     * Renders lore where some placeholder values are themselves owner-configured
     * text. Literal values stay literal so player-supplied content can never
     * inject formatting; component values are parsed first, so an owner value
     * such as {@code "&cNo longer available"} renders with its colors instead of
     * showing the raw ampersand codes.
     */
    public static List<Component> renderItems(
            List<String> configured,
            Map<String, String> literalPlaceholders,
            Map<String, Component> componentPlaceholders
    ) {
        Objects.requireNonNull(literalPlaceholders, "literalPlaceholders");
        Objects.requireNonNull(componentPlaceholders, "componentPlaceholders");
        return visibleLines(configured).stream()
                .map(line -> ConfigText.item(
                        line, literalPlaceholders, componentPlaceholders))
                .toList();
    }
}
