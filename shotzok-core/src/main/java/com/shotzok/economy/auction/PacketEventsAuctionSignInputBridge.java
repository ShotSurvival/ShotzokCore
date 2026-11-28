package com.shotzok.economy.auction;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientUpdateSign;
import com.shotzok.core.ShotzokCorePlugin;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.DyeColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.sign.Side;
import org.bukkit.entity.Player;

/**
 * Packet-only fake sign editor. UPDATE_SIGN is cancelled before Bukkit/world
 * processing and accepted only for the exact player, nonce, world and position.
 */
public final class PacketEventsAuctionSignInputBridge implements AuctionSignInputBridge {
    private final ShotzokCorePlugin plugin;
    private final Map<UUID, SignSession> sessions =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final PacketListenerAbstract listener = new Listener();
    private boolean closed;

    public PacketEventsAuctionSignInputBridge(ShotzokCorePlugin plugin) {
        this.plugin = plugin;
        PacketEvents.getAPI().getEventManager().registerListener(listener);
    }

    @Override
    public boolean open(
            Player player,
            UUID nonce,
            String initial,
            String prompt,
            BiConsumer<Player, String> submit
    ) {
        requireMain();
        if (closed || !PacketEvents.getAPI().isInitialized()) {
            return false;
        }
        cancelAny(player.getUniqueId());
        int min = player.getWorld().getMinHeight() + 1;
        int max = player.getWorld().getMaxHeight() - 2;
        int y = Math.max(min, Math.min(max, player.getLocation().getBlockY() - 4));
        Location location = new Location(
                player.getWorld(),
                player.getLocation().getBlockX(),
                y,
                player.getLocation().getBlockZ());
        BlockData original = location.getBlock().getBlockData().clone();
        SignSession session = new SignSession(
                player.getUniqueId(), nonce, player.getWorld().getUID(),
                location, original, submit);
        sessions.put(player.getUniqueId(), session);
        player.sendBlockChange(location, Material.OAK_SIGN.createBlockData());
        player.sendSignChange(
                location,
                java.util.List.of(
                        Component.text(limit(initial, 64)),
                        Component.empty(),
                        Component.text(limit(prompt, 64)),
                        Component.empty()),
                DyeColor.BLACK,
                false);
        player.openVirtualSign(io.papermc.paper.math.Position.block(location), Side.FRONT);
        return true;
    }

    @Override
    public void cancel(UUID playerId, UUID nonce) {
        requireMain();
        SignSession session = sessions.get(playerId);
        if (session != null && session.nonce.equals(nonce)) {
            sessions.remove(playerId, session);
            restore(session);
        }
    }

    private void cancelAny(UUID playerId) {
        SignSession old = sessions.remove(playerId);
        if (old != null) {
            restore(old);
        }
    }

    private void receive(UUID playerId, WrapperPlayClientUpdateSign packet) {
        Player player = Bukkit.getPlayer(playerId);
        if (player == null || !player.isOnline()) {
            return;
        }
        SignSession session = sessions.get(playerId);
        if (session == null || !session.worldId.equals(player.getWorld().getUID())) {
            return;
        }
        var position = packet.getBlockPosition();
        Location expected = session.location;
        if (position.getX() != expected.getBlockX()
                || position.getY() != expected.getBlockY()
                || position.getZ() != expected.getBlockZ()) {
            return;
        }
        String[] lines = packet.getTextLines();
        String value = lines.length == 0 ? "" : limit(lines[0], 256);
        sessions.remove(playerId, session);
        restore(session);
        if (session.completed.compareAndSet(false, true)) {
            session.submit.accept(player, value);
        }
    }

    private void restore(SignSession session) {
        if (!session.restored.compareAndSet(false, true)) {
            return;
        }
        Player player = Bukkit.getPlayer(session.playerId);
        if (player != null && player.isOnline()
                && player.getWorld().getUID().equals(session.worldId)) {
            player.sendBlockChange(session.location, session.original);
        }
    }

    @Override
    public void close() {
        requireMain();
        if (closed) {
            return;
        }
        closed = true;
        for (SignSession session : java.util.List.copyOf(sessions.values())) {
            restore(session);
        }
        sessions.clear();
        PacketEvents.getAPI().getEventManager().unregisterListener(listener);
    }

    private static String limit(String value, int maximum) {
        String safe = value == null ? "" : value;
        return safe.length() <= maximum ? safe : safe.substring(0, maximum);
    }

    private static void requireMain() {
        if (!Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("Virtual sign changes must run on the Paper main thread.");
        }
    }

    private final class Listener extends PacketListenerAbstract {
        @Override
        public void onPacketReceive(PacketReceiveEvent event) {
            if (event.getPacketType() != PacketType.Play.Client.UPDATE_SIGN) {
                return;
            }
            UUID playerId = event.getUser().getUUID();
            if (playerId == null) {
                return;
            }
            SignSession session = sessions.get(playerId);
            if (session == null) {
                return;
            }
            WrapperPlayClientUpdateSign packet =
                    new WrapperPlayClientUpdateSign(event);
            var position = packet.getBlockPosition();
            Location expected = session.location;
            if (position.getX() != expected.getBlockX()
                    || position.getY() != expected.getBlockY()
                    || position.getZ() != expected.getBlockZ()) {
                return;
            }
            // Prevent this fake sign update from reaching Bukkit or the world.
            event.setCancelled(true);
            String[] copied = packet.getTextLines().clone();
            plugin.getServer().getScheduler().runTask(
                    plugin,
                    () -> receive(
                            playerId,
                            new WrapperPlayClientUpdateSign(
                                    position, copied, packet.isFrontText())));
        }
    }

    private static final class SignSession {
        private final UUID playerId;
        private final UUID nonce;
        private final UUID worldId;
        private final Location location;
        private final BlockData original;
        private final BiConsumer<Player, String> submit;
        private final AtomicBoolean restored = new AtomicBoolean();
        private final AtomicBoolean completed = new AtomicBoolean();

        private SignSession(
                UUID playerId,
                UUID nonce,
                UUID worldId,
                Location location,
                BlockData original,
                BiConsumer<Player, String> submit
        ) {
            this.playerId = playerId;
            this.nonce = nonce;
            this.worldId = worldId;
            this.location = location;
            this.original = original;
            this.submit = submit;
        }
    }
}
