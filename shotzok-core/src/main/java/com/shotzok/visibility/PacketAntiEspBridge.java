package com.shotzok.visibility;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.world.chunk.BaseChunk;
import com.github.retrooper.packetevents.protocol.world.chunk.Column;
import com.github.retrooper.packetevents.protocol.world.chunk.LightData;
import com.github.retrooper.packetevents.protocol.world.chunk.TileEntity;
import com.github.retrooper.packetevents.protocol.world.chunk.impl.v_1_18.Chunk_v1_18;
import com.github.retrooper.packetevents.protocol.world.chunk.palette.DataPalette;
import com.github.retrooper.packetevents.protocol.world.chunk.palette.PaletteType;
import com.github.retrooper.packetevents.protocol.world.chunk.palette.SingletonPalette;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.play.server.*;
import com.shotzok.core.ShotzokCorePlugin;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;

/** Client projection only. Holds masks, never caches real chunk contents or calls Bukkit on a connection thread. */
public final class PacketAntiEspBridge implements AntiEspPacketBridge {
    private record Sent(UUID world, int x, int z, BitSet hidden) {}
    private final ShotzokCorePlugin plugin;
    private final AntiEspModule module;
    private final Map<UUID, Map<Long, Sent>> sent = new ConcurrentHashMap<>();
    private final AtomicInteger diagnostics = new AtomicInteger();
    private final PacketListenerAbstract listener = new PacketListenerAbstract() {
        @Override public void onPacketSend(PacketSendEvent event) { project(event); }
    };

    public PacketAntiEspBridge(ShotzokCorePlugin plugin, AntiEspModule module) {
        this.plugin = plugin;
        this.module = module;
        if (PacketEvents.getAPI() == null || !PacketEvents.getAPI().isInitialized()) {
            throw new IllegalStateException("PacketEvents is not initialized");
        }
        PacketEvents.getAPI().getEventManager().registerListener(listener);
    }

    @Override public void reconcile(UUID player, AntiEspViewer viewer) {
        Map<Long, Sent> chunks = sent.get(player);
        if (chunks == null) return;
        if (!viewer.masksTerrain()) {
            // Unmasked chunk packets are no longer decoded or recorded: resend what was masked, then forget it.
            for (Sent chunk : chunks.values()) {
                if (chunk.world().equals(viewer.worldId()) && !chunk.hidden().isEmpty()) module.refresh(chunk.world(), chunk.x(), chunk.z());
            }
            chunks.clear();
            return;
        }
        for (var entry : chunks.entrySet()) {
            Sent chunk = entry.getValue();
            if (!chunk.world().equals(viewer.worldId())) chunks.remove(entry.getKey(), chunk);
            else if (!chunk.hidden().equals(viewer.hiddenSections(chunk.x(), chunk.z()))) {
                // The Bukkit module batches fresh server chunk sends, including current tile NBT and light.
                module.refresh(chunk.world(), chunk.x(), chunk.z());
            }
        }
    }
    @Override public void forget(UUID player) { sent.remove(player); }
    @Override public void close() {
        PacketEvents.getAPI().getEventManager().unregisterListener(listener);
        sent.clear();
    }

    private void project(PacketSendEvent event) {
        var type = event.getPacketType();
        if (!(type instanceof PacketType.Play.Server)) return;
        UUID player = event.getUser().getUUID();
        if (player == null) return;
        if (type == PacketType.Play.Server.RESPAWN) { forget(player); return; }
        if (type == PacketType.Play.Server.UNLOAD_CHUNK) {
            Map<Long, Sent> chunks = sent.get(player);
            if (chunks == null || chunks.isEmpty()) return;
            WrapperPlayServerUnloadChunk packet = new WrapperPlayServerUnloadChunk(event);
            chunks.remove(key(packet.getChunkX(), packet.getChunkZ()));
            return;
        }
        AntiEspViewer viewer = module.viewer(player);
        // Bypass, excluded, disabled and Nether/End views never decode a packet: a full chunk
        // decode and re-encode is the expensive part of this listener.
        if (viewer == null || !viewer.masksTerrain()) return;
        try {
            if (type == PacketType.Play.Server.CHUNK_DATA) {
                WrapperPlayServerChunkData packet = new WrapperPlayServerChunkData(event);
                Column original = packet.getColumn();
                BitSet mask = viewer.hiddenSections(original.getX(), original.getZ());
                if (!mask.isEmpty()) {
                    packet.setColumn(maskColumn(original, mask, viewer, event.getServerVersion().toClientVersion()));
                    packet.setLightData(maskLight(packet.getLightData(), mask));
                    event.markForReEncode(true);
                }
                sent.computeIfAbsent(player, ignored -> new ConcurrentHashMap<>()).put(key(original.getX(), original.getZ()),
                        new Sent(viewer.worldId(), original.getX(), original.getZ(), mask));
            } else {
                if (type == PacketType.Play.Server.BLOCK_CHANGE) {
                    WrapperPlayServerBlockChange packet = new WrapperPlayServerBlockChange(event);
                    if (hidden(viewer, packet.getBlockPosition())) {
                        packet.setBlockID(maskId(event.getServerVersion().toClientVersion()));
                        event.markForReEncode(true);
                    }
                } else if (type == PacketType.Play.Server.MULTI_BLOCK_CHANGE) {
                    WrapperPlayServerMultiBlockChange packet = new WrapperPlayServerMultiBlockChange(event);
                    Vector3i section = packet.getChunkPosition();
                    if (viewer.hideSection(section.getX(), section.getY(), section.getZ())) {
                        int id = maskId(event.getServerVersion().toClientVersion());
                        var blocks = packet.getBlocks();
                        var replacements = new WrapperPlayServerMultiBlockChange.EncodedBlock[blocks.length];
                        for (int i = 0; i < blocks.length; i++) {
                            replacements[i] = new WrapperPlayServerMultiBlockChange.EncodedBlock(id,
                                    blocks[i].getX(), blocks[i].getY(), blocks[i].getZ());
                        }
                        packet.setBlocks(replacements);
                        event.markForReEncode(true);
                    }
                } else if (type == PacketType.Play.Server.BLOCK_ENTITY_DATA) {
                    if (hidden(viewer, new WrapperPlayServerBlockEntityData(event).getPosition())) event.setCancelled(true);
                } else if (type == PacketType.Play.Server.BLOCK_ACTION) {
                    if (hidden(viewer, new WrapperPlayServerBlockAction(event).getBlockPosition())) event.setCancelled(true);
                } else if (type == PacketType.Play.Server.BLOCK_BREAK_ANIMATION) {
                    if (hidden(viewer, new WrapperPlayServerBlockBreakAnimation(event).getBlockPosition())) event.setCancelled(true);
                } else if (type == PacketType.Play.Server.UPDATE_LIGHT) {
                    WrapperPlayServerUpdateLight packet = new WrapperPlayServerUpdateLight(event);
                    BitSet mask = viewer.hiddenSections(packet.getX(), packet.getZ());
                    if (!mask.isEmpty()) {
                        packet.setLightData(maskLight(packet.getLightData(), mask));
                        event.markForReEncode(true);
                    }
                }
            }
        } catch (RuntimeException | LinkageError exception) {
            // Malformed/unsupported terrain must not leak unprojected secrets.
            event.setCancelled(true);
            if (diagnostics.incrementAndGet() <= 10) plugin.getLogger().log(Level.SEVERE,
                    "Anti-ESP cancelled an unsupported terrain packet: " + type, exception);
        }
    }

    static Column maskColumn(Column original, BitSet hidden, AntiEspViewer viewer, ClientVersion version) {
        BaseChunk[] chunks = original.getChunks().clone();
        if (chunks.length != (viewer.maximumY() - viewer.minimumY()) / 16) {
            throw new IllegalArgumentException("Chunk dimension does not match the viewer snapshot");
        }
        int id = maskId(version);
        for (int index = hidden.nextSetBit(0); index >= 0; index = hidden.nextSetBit(index + 1)) {
            if (!(chunks[index] instanceof Chunk_v1_18 section)) throw new IllegalArgumentException("Unsupported chunk section");
            chunks[index] = new Chunk_v1_18(version, 4096, 0,
                    new DataPalette(new SingletonPalette(id), null, PaletteType.CHUNK), section.getBiomeData());
        }
        TileEntity[] tiles = Arrays.stream(original.getTileEntities()).filter(tile ->
                tile.getY() >= 0 || !hidden.get(Math.floorDiv(tile.getY() - viewer.minimumY(), 16))).toArray(TileEntity[]::new);
        var heightmaps = new HashMap<>(original.getHeightmaps());
        int floorHeight = hidden.length() * 16;
        int bits = 32 - Integer.numberOfLeadingZeros(viewer.maximumY() - viewer.minimumY());
        heightmaps.replaceAll((type, values) -> raiseHeightmap(values, bits, floorHeight));
        return new Column(original.getX(), original.getZ(), original.isFullChunk(), chunks, tiles, heightmaps);
    }

    static long[] raiseHeightmap(long[] source, int bits, int floor) {
        long[] result = source.clone();
        int perLong = 64 / bits;
        long mask = (1L << bits) - 1L;
        for (int column = 0; column < 256; column++) {
            int index = column / perLong, shift = (column % perLong) * bits;
            if (index >= result.length) break;
            long height = (result[index] >>> shift) & mask;
            result[index] = (result[index] & ~(mask << shift)) | (Math.max(height, floor) << shift);
        }
        return result;
    }

    static LightData maskLight(LightData original, BitSet sections) {
        if (original == null) return null;
        LightData result = original.clone();
        BitSet hidden = new BitSet();
        for (int index = sections.nextSetBit(0); index >= 0; index = sections.nextSetBit(index + 1)) hidden.set(index + 1);
        BitSet block = (BitSet) original.getBlockLightMask().clone(), sky = (BitSet) original.getSkyLightMask().clone();
        byte[][] blocks = filterLight(original.getBlockLightArray(), block, hidden);
        byte[][] skies = filterLight(original.getSkyLightArray(), sky, hidden);
        block.andNot(hidden); sky.andNot(hidden);
        BitSet emptyBlock = (BitSet) original.getEmptyBlockLightMask().clone(); emptyBlock.or(hidden);
        BitSet emptySky = (BitSet) original.getEmptySkyLightMask().clone(); emptySky.or(hidden);
        result.setBlockLightMask(block); result.setSkyLightMask(sky);
        result.setEmptyBlockLightMask(emptyBlock); result.setEmptySkyLightMask(emptySky);
        result.setBlockLightArray(blocks); result.setSkyLightArray(skies);
        result.setBlockLightCount(blocks.length); result.setSkyLightCount(skies.length);
        return result;
    }

    private static byte[][] filterLight(byte[][] original, BitSet present, BitSet hidden) {
        var result = new ArrayList<byte[]>();
        int position = 0;
        for (int bit = present.nextSetBit(0); bit >= 0; bit = present.nextSetBit(bit + 1)) {
            if (position >= original.length) throw new IllegalArgumentException("Light mask/array mismatch");
            if (!hidden.get(bit)) result.add(original[position]);
            position++;
        }
        return result.toArray(byte[][]::new);
    }

    private static boolean hidden(AntiEspViewer viewer, Vector3i block) {
        return viewer.hideSection(block.getX() >> 4, block.getY() >> 4, block.getZ() >> 4);
    }
    private static final Map<ClientVersion, Integer> MASK_IDS = new ConcurrentHashMap<>();
    private static int maskId(ClientVersion version) {
        return MASK_IDS.computeIfAbsent(version, ignored -> WrappedBlockState.getDefaultState(version,
                com.github.retrooper.packetevents.protocol.world.states.type.StateTypes.DEEPSLATE).getGlobalId());
    }
    private static long key(int x, int z) { return ((long) x << 32) | (z & 0xffffffffL); }
}
