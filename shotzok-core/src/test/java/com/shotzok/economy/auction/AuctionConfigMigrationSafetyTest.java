package com.shotzok.economy.auction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class AuctionConfigMigrationSafetyTest {
    private static final Set<String> V12_TO_V13_ALLOWED = Set.of(
            "config-version",
            "yours.slots.filter",
            "yours.slots.previous",
            "yours.slots.refresh",
            "yours.slots.next");

    @Test
    void acceptsAccidentallyReleasedVersionFifteenWithoutRewriting()
            throws Exception {
        YamlConfiguration defaults = bundled();
        YamlConfiguration current = clone(defaults);
        current.set("config-version", 15);
        current.set("sounds.filter", null);
        String before = current.saveToString();

        AuctionConfigLoader.migrate(current, defaults);

        assertEquals(before, current.saveToString());
        current.set("config-version", 16);
        assertThrows(
                java.io.IOException.class,
                () -> AuctionConfigLoader.migrate(current, defaults));
    }


    @Test
    void versionTwelveToThirteenChangesOnlyReviewedFilterPaths()
            throws Exception {
        YamlConfiguration defaults = bundled();
        YamlConfiguration current = clone(defaults);
        current.set("config-version", 12);
        current.set("yours.slots.back", 46);
        current.set("yours.slots.active", 47);
        current.set("yours.slots.sold", 48);
        current.set("yours.slots.claimable", 49);
        current.set("yours.slots.refresh", 50);
        current.set("yours.slots.previous", 51);
        current.set("yours.slots.next", 52);
        current.set("yours.slots.filter", null);
        current.set("yours.items.filter", null);
        current.set("search.aliases.owner", "material:minecraft:stone");
        current.set("messages.cancelled.text", "Owner cancellation copy");
        Map<String, Object> before = leaves(current);

        AuctionConfigLoader.migrate(current, defaults);

        Set<String> changed = changed(before, leaves(current));
        assertFalse(changed.isEmpty());
        assertTrue(changed.stream().allMatch(path ->
                V12_TO_V13_ALLOWED.contains(path)
                        || path.startsWith("yours.items.filter.")));
        assertEquals(14, current.getInt("config-version"));
        assertEquals(
                "material:minecraft:stone",
                current.getString("search.aliases.owner"));
        assertEquals(
                "Owner cancellation copy",
                current.getString("messages.cancelled.text"));
    }

    private static Set<String> changed(
            Map<String, Object> before,
            Map<String, Object> after
    ) {
        Set<String> paths = new LinkedHashSet<>(before.keySet());
        paths.addAll(after.keySet());
        paths.removeIf(path -> java.util.Objects.deepEquals(
                before.get(path), after.get(path)));
        return paths;
    }

    private static Map<String, Object> leaves(YamlConfiguration yaml) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (String path : yaml.getKeys(true)) {
            if (!yaml.isConfigurationSection(path)) {
                result.put(path, yaml.get(path));
            }
        }
        return result;
    }

    private static YamlConfiguration clone(YamlConfiguration source)
            throws Exception {
        YamlConfiguration result = new YamlConfiguration();
        result.loadFromString(source.saveToString());
        return result;
    }

    private static YamlConfiguration bundled() throws Exception {
        try (InputStream stream = AuctionConfigMigrationSafetyTest.class
                .getClassLoader()
                .getResourceAsStream(AuctionConfigLoader.RESOURCE_NAME)) {
            if (stream == null) {
                throw new IllegalStateException("Bundled auction config is missing.");
            }
            return YamlConfiguration.loadConfiguration(
                    new InputStreamReader(stream, StandardCharsets.UTF_8));
        }
    }
}
