package com.shotzok.tpa;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A target who vanishes during the warmup is not reached, and nothing is charged. */
class TpaWarmupVisibilityTest {
    @BeforeAll static void bootstrap() { PaperRegistryTestBootstrap.install(); }

    @Test
    void aTargetWhoVanishedDuringTheWarmupIsNotReachedOrCharged(@TempDir Path dir) throws Exception {
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        when(plugin.getDataFolder()).thenReturn(dir.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(plugin.getServer()).thenReturn(mock(Server.class));
        ShotzokTpaPlugin module = new ShotzokTpaPlugin(plugin);
        Field config = ShotzokTpaPlugin.class.getDeclaredField("config");
        config.setAccessible(true);
        config.set(module, new YamlConfiguration());

        Player requester = player("Requester");
        Player target = player("Target");
        World world = mock(World.class);
        Location there = new Location(world, 0, 70, 0);
        when(target.getLocation()).thenReturn(there);
        when(requester.canSee(target)).thenReturn(false);

        Method execute = ShotzokTpaPlugin.class.getDeclaredMethod("executeTeleport", Player.class, Player.class,
                Player.class, Player.class, Location.class, TpaDestinationSafety.Result.class);
        execute.setAccessible(true);
        execute.invoke(module, requester, target, requester, target, there,
                TpaDestinationSafety.Result.safeResult());

        verify(plugin, never()).keyBalance(any(), anyString());
        verify(plugin, never()).withdrawKeys(any(), anyString(), anyDouble());
        verify(requester, never()).teleport(any(Location.class));
        java.lang.ref.Reference.reachabilityFence(world);
    }

    private static Player player(String name) {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getName()).thenReturn(name);
        when(player.isOnline()).thenReturn(true);
        return player;
    }
}
