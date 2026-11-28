package com.shotzok.advancementxp.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

final class LeaderboardConfigTest {
    @Test
    void bundledResultHeadsAlwaysExposeTheirBoardSpecificValue() {
        InputStream input = getClass().getClassLoader()
                .getResourceAsStream("leaderboards.yml");
        assertNotNull(input);
        YamlConfiguration config = YamlConfiguration.loadConfiguration(
                new InputStreamReader(input, StandardCharsets.UTF_8));

        assertEquals(54, config.getInt("top-gui.size"));
        assertEquals(45, config.getIntegerList("top-gui.slots").size());
        assertTrue(config.getStringList("top-gui.generic-player-item.lore")
                .stream().anyMatch(line -> line.contains("%value%")));
        assertEquals(
                List.of(
                        "&7Player: &#80FF00%player%",
                        "&7%board%: &#80FF00%value%"),
                config.getStringList("top-gui.generic-own-item.lore"));
    }
}
