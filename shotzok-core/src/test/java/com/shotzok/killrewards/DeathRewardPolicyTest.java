package com.shotzok.killrewards;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.shotzok.core.ShotzokCorePlugin;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

class DeathRewardPolicyTest {
    @Test void eventWorldDeathsPayNeitherKillRewardsNorBounties() {
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        Player victim = mock(Player.class);
        World world = mock(World.class);
        when(victim.getWorld()).thenReturn(world);
        when(world.getName()).thenReturn("event_arena");
        when(plugin.isEventWorld("event_arena")).thenReturn(true);
        assertTrue(DeathRewardPolicy.excluded(plugin, victim));
        when(world.getName()).thenReturn("world");
        assertFalse(DeathRewardPolicy.excluded(plugin, victim));
    }

    @Test void bountyAndKillRewardDeathHandlersShareThePolicy() throws Exception {
        // One rule, not two copies: both death handlers must route through DeathRewardPolicy.
        for (String source : new String[] {
                "src/main/java/com/shotzok/bounty/ShotzokBountyModule.java",
                "src/main/java/com/shotzok/killrewards/ShotzokKillRewardsPlugin.java"}) {
            String text = java.nio.file.Files.readString(java.nio.file.Path.of(source));
            assertTrue(text.contains("DeathRewardPolicy.excluded(plugin, victim)"), source);
            assertFalse(text.contains("isEventWorld("), source);
        }
    }
}
