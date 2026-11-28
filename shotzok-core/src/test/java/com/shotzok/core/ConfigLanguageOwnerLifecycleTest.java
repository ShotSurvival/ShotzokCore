package com.shotzok.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.core.message.ConfiguredMessage;
import com.shotzok.core.message.ConfiguredMessageAdapter;
import com.shotzok.core.message.MessageDelivery;
import com.shotzok.core.sound.ConfiguredSound;
import com.shotzok.core.sound.ConfiguredSoundAdapter;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConfigLanguageOwnerLifecycleTest {
    private static final String VALID = """
            messages:
              status:
                text: "&aReady."
                delivery: ACTION_BAR
            sounds:
              status:
                enabled: true
                sound: UI_BUTTON_CLICK
                volume: 0.8
                pitch: 1.0
            """;

    @TempDir
    Path temporaryDirectory;

    @BeforeAll
    static void bootstrap() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void semanticReloadFailureRetainsLastKnownGoodAndNeverRewritesInput()
            throws Exception {
        Path config = temporaryDirectory.resolve("phase-b.yml");
        Files.writeString(config, VALID, StandardCharsets.UTF_8);
        AtomicInteger backups = new AtomicInteger();
        AtomicInteger writes = new AtomicInteger();
        OwnerConfigLoader loader = loader(config, backups, writes);

        Snapshot initial = loader.loadInitialValidated(
                ConfigLanguageOwnerLifecycleTest::decode);
        assertEquals(MessageDelivery.ACTION_BAR, initial.message().delivery());

        String invalid = VALID.replace("UI_BUTTON_CLICK", "NOT_A_SOUND");
        byte[] invalidBytes = invalid.getBytes(StandardCharsets.UTF_8);
        Files.write(config, invalidBytes);
        OwnerConfigLoader.ReloadResult<Snapshot> rejected =
                loader.reloadValidated(ConfigLanguageOwnerLifecycleTest::decode);

        assertFalse(rejected.accepted());
        assertEquals("UI_BUTTON_CLICK", loader.active().getString("sounds.status.sound"));
        assertArrayEquals(invalidBytes, Files.readAllBytes(config));
        assertEquals(0, backups.get());
        assertEquals(0, writes.get());
    }

    @Test
    void unknownDeliveryRejectsReloadAndRepeatedValidLoadIsByteStable()
            throws Exception {
        Path config = temporaryDirectory.resolve("phase-b.yml");
        byte[] validBytes = VALID.getBytes(StandardCharsets.UTF_8);
        Files.write(config, validBytes);
        AtomicInteger backups = new AtomicInteger();
        AtomicInteger writes = new AtomicInteger();
        OwnerConfigLoader loader = loader(config, backups, writes);
        loader.loadInitialValidated(ConfigLanguageOwnerLifecycleTest::decode);

        assertTrue(loader.reloadValidated(
                ConfigLanguageOwnerLifecycleTest::decode).accepted());
        assertArrayEquals(validBytes, Files.readAllBytes(config));
        assertEquals(0, backups.get());
        assertEquals(0, writes.get());

        String invalid = VALID.replace("ACTION_BAR", "TITLE");
        Files.writeString(config, invalid, StandardCharsets.UTF_8);
        assertFalse(loader.reloadValidated(
                ConfigLanguageOwnerLifecycleTest::decode).accepted());
        assertEquals(
                MessageDelivery.ACTION_BAR,
                decode(loader.active()).message().delivery());
        assertEquals(invalid, Files.readString(config, StandardCharsets.UTF_8));
    }

    private OwnerConfigLoader loader(
            Path config,
            AtomicInteger backups,
            AtomicInteger writes
    ) {
        return new OwnerConfigLoader(
                config,
                temporaryDirectory.resolve("backups"),
                "phase-b.yml",
                () -> VALID.getBytes(StandardCharsets.UTF_8),
                List.of(),
                (current, defaults) -> {
                },
                warning -> {
                },
                (source, directory) -> {
                    backups.incrementAndGet();
                    return directory.resolve("unexpected.yml");
                },
                (target, contents) -> {
                    writes.incrementAndGet();
                    Files.write(target, contents);
                });
    }

    private static Snapshot decode(YamlConfiguration yaml) throws IOException {
        return new Snapshot(
                ConfiguredMessageAdapter.read(
                        yaml, "messages.status", MessageDelivery.CHAT),
                ConfiguredSoundAdapter.read(yaml, "sounds.status"));
    }

    private record Snapshot(
            ConfiguredMessage message,
            ConfiguredSound sound
    ) {
    }
}
