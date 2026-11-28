package com.shotzok.economy.sell;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;

import com.shotzok.core.sound.ConfiguredSound;
import org.bukkit.Sound;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

final class SellHistorySoundConfigTest {
    @Test
    void oldLiveConfigKeepsOpenCueAndSilentHistoryNavigation() throws Exception {
        ConfiguredSound sellOpen = new ConfiguredSound(
                true, mock(Sound.class), 1.0F, 1.0F);

        SellHistorySounds sounds = SellConfigLoader.historySounds(
                new YamlConfiguration(), sellOpen);

        assertSame(sellOpen, sounds.open());
        assertFalse(sounds.navigate().enabled());
        assertSame(sounds.navigate(), sounds.pageNext());
        assertSame(sounds.navigate(), sounds.pagePrevious());
        assertSame(sounds.navigate(), sounds.refresh());
        assertSame(sounds.navigate(), sounds.back());
    }
}
