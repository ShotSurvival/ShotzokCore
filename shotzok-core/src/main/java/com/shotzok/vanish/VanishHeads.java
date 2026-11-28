package com.shotzok.vanish;

import com.shotzok.core.ShotzokCorePlugin;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;

/** Main-thread, private head displays. Real players remain hidden from every viewer. */
final class VanishHeads implements AutoCloseable {
    private final ShotzokCorePlugin plugin;
    private final Predicate<Player> vanished;
    private final BooleanSupplier enabled;
    private final Map<UUID, Head> heads = new HashMap<>();
    private final Map<UUID, Head> entities = new HashMap<>();

    VanishHeads(ShotzokCorePlugin plugin, Predicate<Player> vanished, BooleanSupplier enabled) {
        this.plugin = plugin;
        this.vanished = vanished;
        this.enabled = enabled;
    }

    private boolean staffViewer(Player viewer) {
        return viewer.isOnline() && (viewer.isOp()
                || vanished.test(viewer) && viewer.hasPermission(ShotzokVanishPlugin.USE_PERMISSION));
    }

    private boolean visibleTo(Player viewer, Player target) {
        return enabled.getAsBoolean() && target.isOnline() && !target.isDead() && vanished.test(target)
                && !viewer.getUniqueId().equals(target.getUniqueId())
                && viewer.getWorld().equals(target.getWorld()) && staffViewer(viewer);
    }

    /** Also guards tracking events if another plugin attempts to show a private display. */
    boolean blocksTracking(Player viewer, Entity entity) {
        Head head = entities.get(entity.getUniqueId());
        return head != null && !visibleTo(viewer, head.target);
    }

    void refresh(Collection<? extends Player> online) {
        if (!enabled.getAsBoolean()) { close(); return; }
        Map<UUID, Player> targets = new HashMap<>();
        List<? extends Player> viewers = online.stream().filter(this::staffViewer).toList();
        for (Player target : online) {
            if (target.isOnline() && !target.isDead() && vanished.test(target)) {
                targets.put(target.getUniqueId(), target);
            }
        }
        for (UUID owner : List.copyOf(heads.keySet())) {
            Head head = heads.get(owner);
            Player target = targets.get(owner);
            if (target != head.target || !head.display.isValid()
                    || !head.display.getWorld().equals(target.getWorld())) remove(owner);
        }
        for (Player target : targets.values()) {
            List<? extends Player> allowed = viewers.stream().filter(viewer -> visibleTo(viewer, target)).toList();
            UUID owner = target.getUniqueId();
            if (allowed.isEmpty()) { remove(owner); continue; }
            Location position = position(target);
            // Following a player must not force-load their old or destination chunks.
            if (!position.getWorld().isChunkLoaded(position.getBlockX() >> 4, position.getBlockZ() >> 4)) {
                remove(owner); continue;
            }
            Head head = heads.get(owner);
            if (head == null) {
                ItemDisplay display = createDisplay(target, position);
                if (!display.isValid()) { display.remove(); continue; }
                head = new Head(target, display, position);
                heads.put(owner, head);
                entities.put(display.getUniqueId(), head);
            }
            Map<UUID, Player> desired = new HashMap<>();
            for (Player viewer : allowed) desired.put(viewer.getUniqueId(), viewer);
            for (var previous : List.copyOf(head.viewers.entrySet())) {
                if (desired.get(previous.getKey()) != previous.getValue()) {
                    previous.getValue().hideEntity(plugin, head.display);
                    head.viewers.remove(previous.getKey());
                }
            }
            if (!head.position.equals(position)) {
                if (!head.display.teleport(position)) { remove(owner); continue; }
                head.position = position;
            }
            for (Player viewer : allowed) {
                if (head.viewers.putIfAbsent(viewer.getUniqueId(), viewer) == null) {
                    viewer.showEntity(plugin, head.display);
                }
            }
        }
    }

    ItemDisplay createDisplay(Player target, Location position) {
        ItemStack item = new ItemStack(Material.PLAYER_HEAD);
        SkullMeta meta = (SkullMeta) item.getItemMeta();
        // The online profile already contains the skin; no profile lookup or player inventory mutation.
        meta.setPlayerProfile(target.getPlayerProfile());
        item.setItemMeta(meta);
        return position.getWorld().spawn(position, ItemDisplay.class, display -> {
            // The spawn consumer runs before the entity enters the world: no public spawn frame.
            display.setVisibleByDefault(false);
            display.setPersistent(false);
            display.setInvulnerable(true);
            display.setGravity(false);
            display.setSilent(true);
            display.setItemStack(item);
            display.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.FIXED);
            display.setTeleportDuration(1);
            display.setShadowRadius(0);
            display.setShadowStrength(0);
        });
    }

    static Location position(Player target) {
        // Vanilla eyes sit slightly above the centre of the head, including when crouching/swimming.
        return target.getEyeLocation().subtract(0, 0.12, 0);
    }

    void removePlayer(UUID player) {
        remove(player);
        for (Head head : heads.values()) {
            Player viewer = head.viewers.remove(player);
            if (viewer != null) viewer.hideEntity(plugin, head.display);
        }
    }

    private void remove(UUID owner) {
        Head head = heads.remove(owner);
        if (head == null) return;
        entities.remove(head.display.getUniqueId());
        for (Player viewer : head.viewers.values()) viewer.hideEntity(plugin, head.display);
        head.display.remove();
    }

    @Override public void close() {
        for (UUID owner : List.copyOf(heads.keySet())) remove(owner);
    }

    private static final class Head {
        final Player target;
        final ItemDisplay display;
        final Map<UUID, Player> viewers = new HashMap<>();
        Location position;
        Head(Player target, ItemDisplay display, Location position) {
            this.target = target;
            this.display = display;
            this.position = position;
        }
    }
}
