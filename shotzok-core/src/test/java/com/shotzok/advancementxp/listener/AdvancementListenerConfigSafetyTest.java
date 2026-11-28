package com.shotzok.advancementxp.listener;

import com.shotzok.advancementxp.config.PluginConfig;
import com.shotzok.advancementxp.data.PlayerDataService;
import com.shotzok.core.ShotzokCorePlugin;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.player.PlayerAdvancementDoneEvent;
import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class AdvancementListenerConfigSafetyTest {
    @Test
    void disabledRewardConfigTouchesNeitherEventNorPlayerData() {
        PlayerDataService playerDataService = mock(PlayerDataService.class);
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        PlayerAdvancementDoneEvent event =
                mock(PlayerAdvancementDoneEvent.class);
        AdvancementListener listener = new AdvancementListener(
                new PluginConfig(new YamlConfiguration()),
                playerDataService,
                plugin);

        listener.onAdvancement(event);

        verifyNoInteractions(event, playerDataService, plugin);
    }
}
