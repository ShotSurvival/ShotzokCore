package com.shotzok.configdesign;

import com.shotzok.discord.DiscordConfig;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DiscordCanonicalConfigTest {
    @Test void shippedDiscordConfigMatchesItsImmutableSourceAndSafeDefaults() throws Exception {
        byte[] resource = Files.readAllBytes(Path.of("src/main/resources/discord.yml"));
        assertEquals("50D1AFE414978FE42C6426746D90A5B9542EE0D80E76A16E6ECC153FBCDA563E", HexFormat.of().withUpperCase().formatHex(MessageDigest.getInstance("SHA-256").digest(resource)));
        assertArrayEquals(resource, Files.readAllBytes(Path.of("../production-configs/discord.yml")));
        try (var input = new GZIPInputStream(Files.newInputStream(Path.of("src/test/resources/config-design/discord/source/discord.yml.gz")))) {
            assertArrayEquals(resource, NeutralDefaults.forwardPort("discord.yml", input.readAllBytes()));
        }
        DiscordConfig config = DiscordConfig.load(Path.of("src/main/resources/discord.yml"));
        assertFalse(config.enabled()); assertTrue(config.guild().isEmpty()); assertTrue(config.roles().isEmpty());
        assertEquals("SHOTSURVIVAL_DISCORD_TOKEN", config.text("token-environment-variable"));
        assertTrue(config.text("token").isEmpty());
        assertFalse(config.keys("commands").contains("challenges"));
        for (String channel : java.util.List.of("reports", "bugs", "dupes", "status", "reviews", "analytics")) assertTrue(config.channel(channel).isEmpty());
    }
}
