package com.shotzok.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

final class EconomyReloadContractTest {
    @Test
    void shippedDescriptorRestrictsEveryLiveEconomyReloadToOperators() {
        YamlConfiguration descriptor = YamlConfiguration.loadConfiguration(
                new InputStreamReader(
                        getClass().getClassLoader().getResourceAsStream("paper-plugin.yml"),
                        StandardCharsets.UTF_8));

        for (String permission : List.of(
                "shotzokcore.auction.reload",
                "shotzokcore.sell.reload",
                "shotzokcore.bounty.reload",
                "shotzokcore.worth.reload")) {
            assertEquals("op", descriptor.getString("permissions." + permission + ".default"));
        }
    }
}
