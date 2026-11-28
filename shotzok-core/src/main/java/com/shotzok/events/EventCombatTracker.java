package com.shotzok.events;

import com.shotzok.core.PlayerAttackers;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.type.RespawnAnchor;
import org.bukkit.damage.DamageSource;
import org.bukkit.entity.EnderCrystal;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByBlockEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerInteractEvent;

/** Event-only attribution. Never infers an anchor's owner from proximity to the victim. */
final class EventCombatTracker implements Listener {
    private record Hit(UUID attacker, long at) {}
    private record Explosion(Location location, Hit hit) {}
    private final Predicate<Player> participant;
    private final Predicate<Player> attackerEligible;
    private final LongSupplier clock;
    private final LongSupplier creditWindow;
    private final Map<UUID, Hit> hits = new HashMap<>();
    private final Map<UUID, Hit> crystals = new HashMap<>();
    private final Map<String, Explosion> anchors = new HashMap<>();

    EventCombatTracker(Predicate<Player> participant, LongSupplier creditWindow) {
        this(participant, creditWindow, System::currentTimeMillis);
    }

    EventCombatTracker(Predicate<Player> participant, Predicate<Player> attackerEligible, LongSupplier creditWindow) {
        this(participant, attackerEligible, creditWindow, System::currentTimeMillis);
    }

    EventCombatTracker(Predicate<Player> participant, LongSupplier creditWindow, LongSupplier clock) {
        this(participant, participant, creditWindow, clock);
    }

    private EventCombatTracker(Predicate<Player> participant, Predicate<Player> attackerEligible,
                               LongSupplier creditWindow, LongSupplier clock) {
        this.participant = participant;
        this.attackerEligible = attackerEligible;
        this.creditWindow = creditWindow;
        this.clock = clock;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        Block block = event.getClickedBlock();
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || block == null
                || event.useInteractedBlock() == org.bukkit.event.Event.Result.DENY
                || !participant.test(event.getPlayer()) || block.getType() != Material.RESPAWN_ANCHOR
                || block.getWorld().getEnvironment() == World.Environment.NETHER
                || !(block.getBlockData() instanceof RespawnAnchor anchor) || anchor.getCharges() == 0) return;
        // Charging is not detonating. Vanilla also checks the other hand before exploding.
        Player player = event.getPlayer();
        if (anchor.getCharges() < 4 && (player.getInventory().getItemInMainHand().getType() == Material.GLOWSTONE
                || player.getInventory().getItemInOffHand().getType() == Material.GLOWSTONE)) return;
        prune();
        Location center = block.getLocation().add(0.5D, 0.5D, 0.5D);
        anchors.put(key(center), new Explosion(center, new Hit(player.getUniqueId(), clock.getAsLong())));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (event.getFinalDamage() <= 0D) return;
        // Survival damage (mob farms, falls, fire) never reaches the maps or the source resolution.
        if (!(event.getEntity() instanceof EnderCrystal)
                && !(event.getEntity() instanceof Player victim && participant.test(victim))) return;
        prune();
        UUID attacker = source(event);
        if (attacker == null) return;
        if (event.getEntity() instanceof EnderCrystal crystal) {
            // Retain the detonator through the subsequent explosion, including crystal chains.
            crystals.put(crystal.getUniqueId(), new Hit(attacker, clock.getAsLong()));
        } else if (event.getEntity() instanceof Player victim && participant.test(victim)
                && !victim.getUniqueId().equals(attacker)) {
            hits.put(victim.getUniqueId(), new Hit(attacker, clock.getAsLong()));
        }
    }

    UUID claim(Player victim, DamageSource damage) {
        Hit hit = hits.remove(victim.getUniqueId());
        UUID direct = source(damage, victim.getWorld());
        UUID killer = direct != null ? direct : valid(hit, creditWindow.getAsLong());
        if (killer == null && victim.getKiller() != null && attackerEligible.test(victim.getKiller())) {
            killer = victim.getKiller().getUniqueId();
        }
        return victim.getUniqueId().equals(killer) ? null : killer;
    }

    private UUID source(EntityDamageEvent event) {
        UUID result = source(event.getDamageSource(), event.getEntity().getWorld());
        if (result == null && event instanceof EntityDamageByEntityEvent byEntity) result = entity(byEntity.getDamager());
        if (result == null && event instanceof EntityDamageByBlockEvent byBlock && byBlock.getDamager() != null) {
            result = anchor(byBlock.getDamager().getLocation().add(0.5D, 0.5D, 0.5D));
        }
        return result;
    }

    private UUID source(DamageSource damage, World damagedWorld) {
        if (damage == null) return null;
        UUID result = entity(damage.getCausingEntity());
        if (result == null) result = entity(damage.getDirectEntity());
        if (result == null && damage.getDamageType() != null
                && org.bukkit.NamespacedKey.minecraft("bad_respawn_point").equals(damage.getDamageType().getKey())) {
            result = anchor(damage.getSourceLocation(), damagedWorld);
            if (result == null) result = anchor(damage.getDamageLocation(), damagedWorld);
        }
        return result;
    }

    private UUID entity(Entity entity) {
        Player player = PlayerAttackers.player(entity);
        if (player != null && attackerEligible.test(player)) return player.getUniqueId();
        return entity instanceof EnderCrystal ? valid(crystals.get(entity.getUniqueId()), 2000L) : null;
    }

    private UUID anchor(Location source) {
        if (source == null || source.getWorld() == null) return null;
        Explosion explosion = anchors.get(key(source));
        return explosion == null ? null : valid(explosion.hit(), 2000L);
    }

    private UUID anchor(Location source, World damagedWorld) {
        if (source == null) return null;
        // CraftDamageSource derives its Location world from the causing entity.
        // Anchors have no causing entity, so their exact coordinates have a null world.
        // Use the damaged entity's world, without mutating the API's Location.
        if (source.getWorld() == null) {
            if (damagedWorld == null) return null;
            source = source.clone();
            source.setWorld(damagedWorld);
        }
        return anchor(source);
    }

    private UUID valid(Hit hit, long window) {
        long age = hit == null ? Long.MAX_VALUE : clock.getAsLong() - hit.at();
        return age >= 0L && age <= window ? hit.attacker() : null;
    }

    private void prune() {
        hits.values().removeIf(hit -> valid(hit, creditWindow.getAsLong()) == null);
        crystals.values().removeIf(hit -> valid(hit, 2000L) == null);
        anchors.values().removeIf(explosion -> valid(explosion.hit(), 2000L) == null);
    }

    private static String key(Location location) {
        return location.getWorld().getUID() + ":" + location.getBlockX() + ":" + location.getBlockY() + ":" + location.getBlockZ();
    }

    void clear() {
        hits.clear();
        crystals.clear();
        anchors.clear();
    }
}
