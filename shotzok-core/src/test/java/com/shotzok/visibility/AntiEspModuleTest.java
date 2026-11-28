package com.shotzok.visibility;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.shotzok.core.ShotzokCorePlugin;
import io.papermc.paper.event.player.PlayerTrackEntityEvent;
import java.lang.reflect.Method;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

class AntiEspModuleTest {
    final ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
    final World world = mock(World.class);
    final Player observer = mock(Player.class);
    final AntiEspModule module = new AntiEspModule(plugin,
            new AntiEspConfig(true, 32, 15, 4, 4, "shotzokcore.antiesp.bypass", java.util.List.of()));

    AntiEspModuleTest() {
        when(world.getUID()).thenReturn(UUID.randomUUID());
        when(world.getName()).thenReturn("world");
        when(world.getMinHeight()).thenReturn(-64); when(world.getMaxHeight()).thenReturn(320);
        when(observer.getUniqueId()).thenReturn(UUID.randomUUID()); when(observer.getWorld()).thenReturn(world);
    }

    @Test void capsToFourThenRestoresEightAndNeverRaisesASmallerDistance() throws Exception {
        AtomicInteger distance = distance(8);
        publish(14);
        assertEquals(4, distance.get());
        publish(15);
        assertEquals(8, distance.get());
        distance.set(2);
        publish(-20);
        assertEquals(2, distance.get());
        publish(64);
        assertEquals(2, distance.get());
    }

    @Test void disablingOrBypassRestoresInheritedDistanceWithoutOverwritingAnExternalChange() throws Exception {
        AtomicInteger distance = distance(-1);
        publish(-20);
        assertEquals(4, distance.get());
        when(observer.hasPermission("shotzokcore.antiesp.bypass")).thenReturn(true);
        publish(-20);
        assertEquals(-1, distance.get());
        assertFalse(module.viewer(observer.getUniqueId()).protectedView());
        when(observer.hasPermission("shotzokcore.antiesp.bypass")).thenReturn(false);
        publish(-20);
        distance.set(3); // A different plugin changed the player's preference.
        publish(64);
        assertEquals(3, distance.get());
    }

    @Test void aDistantUndergroundPlayerNeverReceivesAnInitialSpawnAndNearbyTrackingIsAllowed() throws Exception {
        distance(8);
        publish(-20);
        Player target = mock(Player.class);
        when(target.getUniqueId()).thenReturn(UUID.randomUUID()); when(target.getWorld()).thenReturn(world);
        when(target.isVisibleByDefault()).thenReturn(true);
        when(target.getLocation()).thenReturn(new Location(world, 80, -20, 0));
        PlayerTrackEntityEvent far = new PlayerTrackEntityEvent(observer, target);
        module.onTrack(far);
        assertTrue(far.isCancelled());
        // Cancelling the track is the hide; Bukkit hiding would unlist the target from TAB and break canSee.
        verify(observer, never()).hidePlayer(plugin, target);
        assertTrue(module.isHiding(observer.getUniqueId(), target.getUniqueId()));
        when(target.getLocation()).thenReturn(new Location(world, 10, -20, 0));
        PlayerTrackEntityEvent near = new PlayerTrackEntityEvent(observer, target);
        module.onTrack(near);
        assertFalse(near.isCancelled());
    }

    @Test void revealingAnEntityDoesNotRevealVanishedPlayersOrPrivateStaffDisplays() throws Exception {
        distance(8); publish(-20);
        Player target = mock(Player.class);
        when(target.getUniqueId()).thenReturn(UUID.randomUUID()); when(target.getWorld()).thenReturn(world);
        when(target.isVisibleByDefault()).thenReturn(true);
        when(target.getLocation()).thenReturn(new Location(world, 80, -20, 0));
        module.onTrack(new PlayerTrackEntityEvent(observer, target));
        when(observer.canSee(target)).thenReturn(false); // Vanish hides the target from this viewer.
        Method show = AntiEspModule.class.getDeclaredMethod("show", Player.class, UUID.class, org.bukkit.entity.Entity.class);
        show.setAccessible(true); show.invoke(module, observer, target.getUniqueId(), target);
        verify(observer, never()).showPlayer(plugin, target);
        verify(observer, never()).hidePlayer(plugin, target);
        org.bukkit.entity.ItemDisplay privateHead = mock(org.bukkit.entity.ItemDisplay.class);
        when(privateHead.isVisibleByDefault()).thenReturn(false);
        PlayerTrackEntityEvent privateTracking = new PlayerTrackEntityEvent(observer, privateHead);
        module.onTrack(privateTracking);
        assertFalse(privateTracking.isCancelled());
        verify(observer, never()).hideEntity(plugin, privateHead);
        verify(observer, never()).showEntity(plugin, privateHead);
    }

    @Test void revealingAPlayerTheViewerMaySeeRetracksItEvenWhenVanished() throws Exception {
        distance(8); publish(-20);
        Player target = mock(Player.class);
        when(target.getUniqueId()).thenReturn(UUID.randomUUID()); when(target.getWorld()).thenReturn(world);
        when(target.isVisibleByDefault()).thenReturn(true);
        when(target.getLocation()).thenReturn(new Location(world, 80, -20, 0));
        module.onTrack(new PlayerTrackEntityEvent(observer, target));
        when(plugin.isVanished(target)).thenReturn(true); // Staff with vanish-see keep canSee.
        when(observer.canSee(target)).thenReturn(true);
        Method show = AntiEspModule.class.getDeclaredMethod("show", Player.class, UUID.class, org.bukkit.entity.Entity.class);
        show.setAccessible(true); show.invoke(module, observer, target.getUniqueId(), target);
        var order = inOrder(observer);
        order.verify(observer).hidePlayer(plugin, target);
        order.verify(observer).showPlayer(plugin, target);
        assertFalse(module.isHiding(observer.getUniqueId(), target.getUniqueId()));
    }

    @Test void anIdleViewerIsNotReconciledAgainUntilItMovesABlock() throws Exception {
        distance(8);
        AtomicInteger reconciles = bridge();
        publish(-20);
        publish(-20);
        assertEquals(1, reconciles.get(), "an idle viewer's masks cannot change");
        publish(-21);
        assertEquals(2, reconciles.get());
    }

    @Test void becomingMaskedResendsTheChunksSentWhileUnmasked() throws Exception {
        distance(8);
        bridge();
        when(observer.hasPermission("shotzokcore.antiesp.bypass")).thenReturn(true);
        publish(-20);
        assertTrue(refreshes().isEmpty());
        when(observer.hasPermission("shotzokcore.antiesp.bypass")).thenReturn(false);
        publish(-20);
        // Unmasked chunk packets are never decoded or recorded, so every chunk in view is resent.
        assertEquals(121, refreshes().size()); // capped send distance 4, plus one: an 11x11 square
    }

    private AtomicInteger bridge() throws Exception {
        AtomicInteger reconciles = new AtomicInteger();
        AntiEspPacketBridge fake = new AntiEspPacketBridge() {
            @Override public void reconcile(UUID player, AntiEspViewer viewer) { reconciles.incrementAndGet(); }
            @Override public void forget(UUID player) {}
            @Override public void close() {}
        };
        var field = AntiEspModule.class.getDeclaredField("packets");
        field.setAccessible(true); field.set(module, fake);
        return reconciles;
    }

    private java.util.Set<?> refreshes() throws Exception {
        var field = AntiEspModule.class.getDeclaredField("refreshes");
        field.setAccessible(true);
        return (java.util.Set<?>) field.get(module);
    }

    private AtomicInteger distance(int initial) {
        AtomicInteger distance = new AtomicInteger(initial);
        when(observer.getSendViewDistance()).thenAnswer(ignored -> distance.get());
        doAnswer(call -> { distance.set(call.getArgument(0)); return null; }).when(observer).setSendViewDistance(org.mockito.ArgumentMatchers.anyInt());
        return distance;
    }
    private void publish(int y) throws Exception {
        Method method = AntiEspModule.class.getDeclaredMethod("publish", Player.class, Location.class);
        method.setAccessible(true); method.invoke(module, observer, new Location(world, 0, y, 0));
    }
}
