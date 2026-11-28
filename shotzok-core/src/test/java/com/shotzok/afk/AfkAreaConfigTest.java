package com.shotzok.afk;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class AfkAreaConfigTest {
    @Test
    void writtenAreaLoadsWithTheSameBounds() {
        YamlConfiguration config = new YamlConfiguration();
        AfkArea expected = new AfkArea("spawn", "world", 1, 2, 3, 4, 5, 6);

        AfkAreaConfig.write(config, expected);

        assertEquals(List.of(expected), AfkAreaConfig.load(config));
    }

    @Test
    void incompleteAndDisabledAreasAreIgnored() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("areas.incomplete.world", "world");
        AfkAreaConfig.write(config, new AfkArea("disabled", "world", 1, 2, 3, 4, 5, 6));
        config.set("areas.disabled.enabled", false);

        assertEquals(List.of(), AfkAreaConfig.load(config));
    }
}
