package com.shotzok.core;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.logging.Logger;
import org.bukkit.Location;
import org.bukkit.PortalType;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityPortalEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EndEntityExitTest {
    @org.junit.jupiter.api.BeforeAll static void bootstrap() {
        com.shotzok.economy.sell.PaperRegistryTestBootstrap.install();
    }

    @Test void boatMobAndItemUseTheConfiguredLocationWithoutRecreatingAnything() {
        for (Class<? extends Entity> kind : List.of(org.bukkit.entity.Boat.class, org.bukkit.entity.Zombie.class, org.bukkit.entity.Item.class)) {
            var h = new Harness(); var entity = mock(kind); var event = h.event(entity);
            h.router.onPortal(event);
            var target = org.mockito.ArgumentCaptor.forClass(Location.class);
            verify(event).setTo(target.capture());
            assertEquals(h.overworld, target.getValue().getWorld()); assertEquals(500.5, target.getValue().getX());
            assertEquals(70, target.getValue().getY()); assertEquals(-600.5, target.getValue().getZ());
            verify(entity, never()).remove(); verify(entity, never()).teleport(any(Location.class));
            verify(event, never()).setCancelled(true);
        }
    }

    @Test void playersAndNestedPlayerPassengersKeepTheirExistingPortalBehaviour() {
        var h = new Harness(); var boat = mock(org.bukkit.entity.Boat.class); var mount = mock(org.bukkit.entity.Mob.class);
        when(boat.getPassengers()).thenReturn(List.of(mount)); when(mount.getPassengers()).thenReturn(List.of(mock(Player.class)));
        for (Entity entity : List.of(mock(Player.class), boat)) {
            var event = h.event(entity); h.router.onPortal(event);
            verify(event, never()).setTo(any()); verify(event, never()).setCancelled(anyBoolean());
        }
    }

    @Test void enteringTheEndNetherPortalsAndCancelledEventsRemainUntouched() {
        var h = new Harness();
        for (int variant = 0; variant < 3; variant++) {
            var event = h.event(mock(Entity.class));
            if (variant == 0) when(event.getFrom()).thenReturn(new Location(h.overworld, 0, 70, 0));
            if (variant == 1) when(event.getPortalType()).thenReturn(PortalType.NETHER);
            if (variant == 2) when(event.isCancelled()).thenReturn(true);
            h.router.onPortal(event); verify(event, never()).setTo(any());
        }
    }

    @Test void unavailableUnsafeOrEventWorldDestinationsNeverFallBackToSpawn() {
        for (int variant = 0; variant < 5; variant++) {
            var h = new Harness();
            if (variant == 0) when(h.server.getWorld("world")).thenReturn(null);
            if (variant == 1) when(h.overworld.getEnvironment()).thenReturn(World.Environment.THE_END);
            if (variant == 2) when(h.border.isInside(any())).thenReturn(false);
            if (variant == 3) h.config.set("end-entity-exit.location.y", 320);
            if (variant == 4) when(h.plugin.isEventWorld("world")).thenReturn(true);
            var event = h.event(mock(Entity.class)); h.router.onPortal(event);
            verify(event).setCancelled(true); verify(event, never()).setTo(any());
        }
    }

    @Test void attemptedCrossingsOutOfEventWorldsCannotBeReroutedPastTheirGuard() {
        var h = new Harness(); when(h.plugin.isEventWorld("world_the_end")).thenReturn(true);
        var event = h.event(mock(Entity.class)); h.router.onPortal(event);
        verify(event).setCancelled(true); verify(event, never()).setTo(any());
    }

    @Test void absentOrDisabledOwnerSectionLeavesVanillaRoutingAlone() {
        var h = new Harness(); h.config.set("end-entity-exit", null);
        var event = h.event(mock(Entity.class)); h.router.onPortal(event);
        verify(event, never()).setTo(any()); verify(event, never()).setCancelled(anyBoolean());
    }

    @Test void malformedLocationsAreRejectedAndRemovedOwnerDestinationStaysRemoved() throws Exception {
        for (var edit : List.of(java.util.Map.entry("enabled", (Object) "true"),
                java.util.Map.entry("location.x", (Object) Double.NaN), java.util.Map.entry("location.yaw", (Object) 1e100),
                java.util.Map.entry("location.z", (Object) 30_000_000), java.util.Map.entry("location.world", (Object) ""))) {
            var h = new Harness(); h.config.set("end-entity-exit." + edit.getKey(), edit.getValue());
            assertThrows(IOException.class, () -> WorldTravelConfigValidation.spawn(h.config));
        }
        var h = new Harness(); h.config.set("end-entity-exit.location", null);
        assertThrows(IOException.class, () -> WorldTravelConfigValidation.spawn(h.config));
        h.config.set("end-entity-exit", null);
        WorldTravelConfigValidation.spawn(h.config);
        assertTrue(OwnerConfigProfile.SPAWN.ownerManagedSections().contains("end-entity-exit"));
    }

    @Test void setCommandSavesOnlyTheEntityExitAndRequiresSpawnAdminPermission(@TempDir Path root) throws Exception {
        var h = new Harness();
        when(h.plugin.getDataFolder()).thenReturn(root.toFile());
        when(h.plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(h.plugin.getResource("spawn.yml")).thenAnswer(ignored -> getClass().getResourceAsStream("/spawn.yml"));
        when(h.server.getPluginManager()).thenReturn(mock(org.bukkit.plugin.PluginManager.class));
        Files.copy(Path.of("src/main/resources/spawn.yml"), root.resolve("spawn.yml"));
        var module = new ShotzokSpawnPlugin(h.plugin); module.onEnable();
        String before = Files.readString(root.resolve("spawn.yml"));
        Player player = mock(Player.class);
        module.onCommand(player, null, "spawn", new String[]{"entityexit", "set"});
        assertEquals(before, Files.readString(root.resolve("spawn.yml")));
        when(player.hasPermission("shotzokspawn.set")).thenReturn(true);
        when(player.getLocation()).thenReturn(new Location(h.overworld, 500.5, 70, -600.5));
        module.onCommand(player, null, "spawn", new String[]{"entityexit", "set"});
        var saved = YamlConfiguration.loadConfiguration(root.resolve("spawn.yml").toFile());
        assertTrue(saved.getBoolean("end-entity-exit.enabled"));
        assertEquals(500.5, saved.getDouble("end-entity-exit.location.x"));
        assertEquals("world_spawn", saved.getString("spawn.world"));
        saved.set("end-entity-exit", null);
        var original = new YamlConfiguration(); original.loadFromString(before); original.set("end-entity-exit", null);
        assertEquals(original.saveToString(), saved.saveToString());
    }

    private static class Harness {
        final ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        final Server server = mock(Server.class);
        final World end = mock(World.class), overworld = mock(World.class);
        final WorldBorder border = mock(WorldBorder.class);
        final YamlConfiguration config = new YamlConfiguration();
        final EndEntityExit router = new EndEntityExit(plugin, () -> config);
        Harness() {
            when(plugin.getServer()).thenReturn(server); when(server.getWorld("world")).thenReturn(overworld);
            when(end.getEnvironment()).thenReturn(World.Environment.THE_END); when(end.getName()).thenReturn("world_the_end");
            when(overworld.getEnvironment()).thenReturn(World.Environment.NORMAL); when(overworld.getName()).thenReturn("world");
            when(overworld.getMinHeight()).thenReturn(-64); when(overworld.getMaxHeight()).thenReturn(320);
            when(overworld.getWorldBorder()).thenReturn(border); when(border.isInside(any())).thenReturn(true);
            config.set("end-entity-exit.enabled", true);
            config.set("end-entity-exit.location.world", "world");
            config.set("end-entity-exit.location.x", 500.5); config.set("end-entity-exit.location.y", 70.0);
            config.set("end-entity-exit.location.z", -600.5); config.set("end-entity-exit.location.yaw", 0.0);
            config.set("end-entity-exit.location.pitch", 0.0);
        }
        EntityPortalEvent event(Entity entity) {
            var event = mock(EntityPortalEvent.class); when(event.getEntity()).thenReturn(entity);
            when(event.getFrom()).thenReturn(new Location(end, 0, 60, 0));
            when(event.getTo()).thenReturn(new Location(overworld, 0, 70, 0));
            when(event.getPortalType()).thenReturn(PortalType.ENDER); return event;
        }
    }
}
