package com.shotzok.core.sound;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.io.IOException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ConfiguredSoundAdapterTest {
    @BeforeAll
    static void bootstrap() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void readsLegacyScalarWithCanonicalDefaults() throws Exception {
        YamlConfiguration yaml = yaml("sound: UI_BUTTON_CLICK\n");

        ConfiguredSound sound = ConfiguredSoundAdapter.read(yaml, "sound");

        assertTrue(sound.enabled());
        assertEquals(1.0F, sound.volume());
        assertEquals(1.0F, sound.pitch());
    }

    @Test
    void readsCurrentAndCanonicalMappingExactly() throws Exception {
        YamlConfiguration yaml = yaml("sound:\n  enabled: false\n"
                + "  sound: UI_BUTTON_CLICK\n  volume: 0.65\n  pitch: 1.3\n");

        ConfiguredSound sound = ConfiguredSoundAdapter.read(yaml, "sound");

        assertFalse(sound.enabled());
        assertEquals(0.65F, sound.volume());
        assertEquals(1.3F, sound.pitch());
    }

    @Test
    void rejectsUnknownIdentifierAndNonFiniteOrOutOfRangeNumbers()
            throws Exception {
        YamlConfiguration unknown = mapped();
        unknown.set("sound.sound", "NOT_A_SOUND");
        assertThrows(IOException.class,
                () -> ConfiguredSoundAdapter.read(unknown, "sound"));

        YamlConfiguration nan = mapped();
        nan.set("sound.volume", Double.NaN);
        assertThrows(IOException.class,
                () -> ConfiguredSoundAdapter.read(nan, "sound"));

        YamlConfiguration infinite = mapped();
        infinite.set("sound.pitch", Double.POSITIVE_INFINITY);
        assertThrows(IOException.class,
                () -> ConfiguredSoundAdapter.read(infinite, "sound"));

        YamlConfiguration volume = mapped();
        volume.set("sound.volume", 10.1D);
        assertThrows(IOException.class,
                () -> ConfiguredSoundAdapter.read(volume, "sound"));

        YamlConfiguration pitch = mapped();
        pitch.set("sound.pitch", -0.1D);
        assertThrows(IOException.class,
                () -> ConfiguredSoundAdapter.read(pitch, "sound"));
    }

    private static YamlConfiguration mapped() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("sound.enabled", true);
        yaml.set("sound.sound", "UI_BUTTON_CLICK");
        yaml.set("sound.volume", 1.0D);
        yaml.set("sound.pitch", 1.0D);
        return yaml;
    }

    private static YamlConfiguration yaml(String raw) throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString(raw);
        return yaml;
    }
}
