package com.shotzok.events;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.type.RespawnAnchor;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.EnderCrystal;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class EventCombatTrackerTest {
    @BeforeAll static void bootstrap() { PaperRegistryTestBootstrap.install(); }
    final AtomicLong time = new AtomicLong(10000L);
    final EventCombatTracker tracker = new EventCombatTracker(player -> player != null, () -> 60000L, time::get);
    final Player attacker = player();
    final Player victim = player();

    @Test void meleeAndEnvironmentalFollowupExpireAndNeverCountSelfKills() {
        EntityDamageByEntityEvent hit = hit(attacker, victim);
        tracker.onDamage(hit);
        assertEquals(attacker.getUniqueId(), tracker.claim(victim, null));
        assertNull(tracker.claim(victim, null), "claimed damage is consumed");
        tracker.onDamage(hit);
        time.addAndGet(60001L);
        assertNull(tracker.claim(victim, null));
        tracker.onDamage(hit(victim, victim));
        assertNull(tracker.claim(victim, null));
    }

    @Test void crystalDetonatorAndCrystalChainsAreCredited() {
        EnderCrystal first = mock(EnderCrystal.class), second = mock(EnderCrystal.class);
        when(first.getUniqueId()).thenReturn(UUID.randomUUID());
        when(second.getUniqueId()).thenReturn(UUID.randomUUID());
        tracker.onDamage(hit(attacker, first));
        tracker.onDamage(hit(first, second));
        tracker.onDamage(hit(second, victim));
        assertEquals(attacker.getUniqueId(), tracker.claim(victim, null));
        time.addAndGet(2001L);
        tracker.onDamage(hit(first, victim));
        assertNull(tracker.claim(victim, null), "expired explosion sources cannot claim later kills");
    }

    @Test void intentionalGameDesignUsesTheAnchorClickerRatherThanNearbyPlayers() {
        Location anchor = anchor(Material.AIR, 1, World.Environment.NORMAL, Event.Result.ALLOW);
        DamageSource source = mock(DamageSource.class);
        DamageType type = anchorDamage();
        when(source.getDamageType()).thenReturn(type);
        when(source.getSourceLocation()).thenReturn(anchor);
        assertEquals(attacker.getUniqueId(), tracker.claim(victim, source));
        when(source.getSourceLocation()).thenReturn(anchor.clone().add(2D, 0D, 0D));
        assertNull(tracker.claim(victim, source), "proximity is not proof of who detonated an anchor");
        time.addAndGet(2001L);
        when(source.getSourceLocation()).thenReturn(anchor);
        assertNull(tracker.claim(victim, source));
    }

    @Test void chargingCancelledClicksAndNetherAnchorsDoNotRegister() {
        for (Location location : new Location[] {
                anchor(Material.GLOWSTONE, 1, World.Environment.NORMAL, Event.Result.ALLOW),
                anchor(Material.AIR, 0, World.Environment.NORMAL, Event.Result.ALLOW),
                anchor(Material.AIR, 1, World.Environment.NORMAL, Event.Result.DENY),
                anchor(Material.AIR, 1, World.Environment.NETHER, Event.Result.ALLOW)}) {
            DamageSource source = mock(DamageSource.class);
            DamageType type = anchorDamage();
            when(source.getDamageType()).thenReturn(type);
            when(source.getSourceLocation()).thenReturn(location);
            assertNull(tracker.claim(victim, source));
        }
    }

    @Test void nativeAnchorDamageWithoutACausingEntityUsesTheVictimsWorld() {
        Location anchor = anchor(Material.STONE, 1, World.Environment.NORMAL, Event.Result.ALLOW);
        when(victim.getWorld()).thenReturn(anchor.getWorld());
        Location sourceLocation = anchor.clone();
        sourceLocation.setWorld(null);
        DamageSource source = mock(DamageSource.class);
        DamageType type = anchorDamage();
        when(source.getDamageType()).thenReturn(type);
        when(source.getSourceLocation()).thenReturn(sourceLocation);
        assertEquals(attacker.getUniqueId(), tracker.claim(victim, source));
        EntityDamageEvent damage = mock(org.bukkit.event.entity.EntityDamageByBlockEvent.class);
        when(damage.getEntity()).thenReturn(victim);
        when(damage.getDamageSource()).thenReturn(source);
        when(damage.getFinalDamage()).thenReturn(59D);
        tracker.onDamage(damage);
        assertEquals(attacker.getUniqueId(), tracker.claim(victim, null), "the damage listener retains native anchor credit");
        assertNull(sourceLocation.getWorld(), "do not change the server's damage location");
        World otherWorld = mock(World.class);
        when(otherWorld.getUID()).thenReturn(UUID.randomUUID());
        when(victim.getWorld()).thenReturn(otherWorld);
        assertNull(tracker.claim(victim, source), "same coordinates in another world are not the same anchor");
    }

    @Test void clearRemovesAttributionBetweenEventsAndZeroDamageDoesNotCount() {
        tracker.onDamage(hit(attacker, victim));
        tracker.clear();
        assertNull(tracker.claim(victim, null));
        EntityDamageByEntityEvent hit = hit(attacker, victim);
        when(hit.getFinalDamage()).thenReturn(0D);
        tracker.onDamage(hit);
        assertNull(tracker.claim(victim, null));
    }

    private Location anchor(Material held, int charges, World.Environment environment, Event.Result result) {
        World world = mock(World.class);
        when(world.getUID()).thenReturn(UUID.randomUUID());
        when(world.getEnvironment()).thenReturn(environment);
        Location location = new Location(world, 0D, 64D, 0D);
        Block block = mock(Block.class);
        when(block.getWorld()).thenReturn(world);
        when(block.getLocation()).thenAnswer(ignored -> location.clone());
        when(block.getType()).thenReturn(Material.RESPAWN_ANCHOR);
        RespawnAnchor data = mock(RespawnAnchor.class);
        when(data.getCharges()).thenReturn(charges);
        when(block.getBlockData()).thenReturn(data);
        PlayerInventory inventory = mock(PlayerInventory.class);
        when(attacker.getInventory()).thenReturn(inventory);
        ItemStack main = mock(ItemStack.class), off = mock(ItemStack.class);
        when(main.getType()).thenReturn(held); when(off.getType()).thenReturn(Material.AIR);
        when(inventory.getItemInMainHand()).thenReturn(main);
        when(inventory.getItemInOffHand()).thenReturn(off);
        PlayerInteractEvent click = mock(PlayerInteractEvent.class);
        when(click.getClickedBlock()).thenReturn(block);
        when(click.getAction()).thenReturn(Action.RIGHT_CLICK_BLOCK);
        when(click.getPlayer()).thenReturn(attacker);
        when(click.useInteractedBlock()).thenReturn(result);
        tracker.onInteract(click);
        return location.add(0.5D, 0.5D, 0.5D);
    }

    private static Player player() {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        return player;
    }
    private static DamageType anchorDamage() {
        DamageType type = mock(DamageType.class);
        when(type.getKey()).thenReturn(org.bukkit.NamespacedKey.minecraft("bad_respawn_point"));
        return type;
    }
    private static EntityDamageByEntityEvent hit(org.bukkit.entity.Entity attacker, org.bukkit.entity.Entity victim) {
        EntityDamageByEntityEvent event = mock(EntityDamageByEntityEvent.class);
        when(event.getDamager()).thenReturn(attacker);
        when(event.getEntity()).thenReturn(victim);
        when(event.getFinalDamage()).thenReturn(5D);
        return event;
    }
}
