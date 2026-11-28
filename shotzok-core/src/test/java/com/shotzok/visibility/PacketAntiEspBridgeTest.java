package com.shotzok.visibility;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.PacketEventsAPI;
import com.github.retrooper.packetevents.manager.server.ServerManager;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.nbt.NBTCompound;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.world.chunk.*;
import com.github.retrooper.packetevents.protocol.world.chunk.impl.v_1_18.Chunk_v1_18;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.github.retrooper.packetevents.settings.PacketEventsSettings;
import io.github.retrooper.packetevents.netty.NettyManagerImpl;
import java.util.BitSet;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class PacketAntiEspBridgeTest {
    static final ClientVersion VERSION = ClientVersion.V_1_21_11;
    @BeforeAll static void setup() {
        PacketEventsAPI<?> api = mock(PacketEventsAPI.class);
        ServerManager manager = mock(ServerManager.class);
        when(manager.getVersion()).thenReturn(ServerVersion.V_1_21_11);
        when(api.getServerManager()).thenReturn(manager);
        when(api.getNettyManager()).thenReturn(new NettyManagerImpl());
        when(api.getLogManager()).thenReturn(mock(com.github.retrooper.packetevents.util.LogManager.class));
        when(api.getSettings()).thenReturn(new PacketEventsSettings().customResourceProvider(
                path -> PacketEventsAPI.class.getResourceAsStream(path.startsWith("/") ? path : "/" + path)));
        PacketEvents.setAPI(api);
    }
    @AfterAll static void cleanup() { PacketEvents.setAPI(null); }

    @Test void hiddenTerrainAndTileNbtAreReplacedWithoutChangingTheOriginalColumn() {
        BaseChunk[] chunks = new BaseChunk[24];
        for (int i = 0; i < chunks.length; i++) chunks[i] = new Chunk_v1_18(VERSION);
        int stone = WrappedBlockState.getByString(VERSION, "minecraft:stone").getGlobalId();
        chunks[3].set(2, 5, 2, stone);
        TileEntity secret = new TileEntity((byte) 0, (short) -5, 1, new NBTCompound());
        TileEntity above = new TileEntity((byte) 0, (short) 20, 1, new NBTCompound());
        long[] heights = new long[37];
        Column original = new Column(0, 0, true, chunks, new TileEntity[] {secret, above},
                Map.of(HeightmapType.WORLD_SURFACE, heights));
        AntiEspViewer viewer = new AntiEspViewer(UUID.randomUUID(), -64, 320, 0, 80, 0, true, 32);
        Column projected = PacketAntiEspBridge.maskColumn(original, viewer.hiddenSections(0, 0), viewer, VERSION);
        int deepslate = WrappedBlockState.getDefaultState(VERSION,
                com.github.retrooper.packetevents.protocol.world.states.type.StateTypes.DEEPSLATE).getGlobalId();
        assertNotEquals(0, deepslate, "an incomplete property string must never silently mask solid terrain as air");
        assertEquals(deepslate, projected.getChunks()[3].getBlockId(2, 5, 2));
        assertEquals(stone, original.getChunks()[3].getBlockId(2, 5, 2));
        assertArrayEquals(new TileEntity[] {above}, projected.getTileEntities());
        assertEquals(2, original.getTileEntities().length);
        assertSame(original.getChunks()[4], projected.getChunks()[4], "Y>=0 terrain passes through");
        assertEquals(0L, heights[0], "server heightmaps remain untouched");
        assertEquals(64L, projected.getHeightmaps().get(HeightmapType.WORLD_SURFACE)[0] & 511L);
        assertEquals(4096, ((Chunk_v1_18) projected.getChunks()[3]).getBlockCount());
        assertEquals(0, ((Chunk_v1_18) projected.getChunks()[3]).getFluidCount());
    }

    @Test void lightArraysAreRemovedWithCorrectBitMasksAndNoMutation() {
        BitSet present = bits(1, 4, 6);
        byte[] a = new byte[2048], b = new byte[2048], c = new byte[2048];
        a[0] = 15; b[0] = 12; c[0] = 8;
        LightData light = new LightData(true, present, (BitSet) present.clone(), new BitSet(), new BitSet(),
                3, 3, new byte[][] {a, b, c}, new byte[][] {a, b, c});
        LightData projected = PacketAntiEspBridge.maskLight(light, bits(0, 3));
        assertEquals(bits(6), projected.getBlockLightMask());
        assertEquals(bits(6), projected.getSkyLightMask());
        assertEquals(bits(1, 4), projected.getEmptyBlockLightMask());
        assertEquals(1, projected.getBlockLightCount());
        assertArrayEquals(c, projected.getBlockLightArray()[0]);
        assertEquals(bits(1, 4, 6), present);
        assertEquals(3, light.getBlockLightCount());
        assertEquals(15, a[0]);
    }

    @Test void heightmapsPreserveVisibleHeightsAndTheirPacking() {
        long[] input = new long[37];
        input[0] = 120L | (20L << 9) | (80L << 18);
        long[] result = PacketAntiEspBridge.raiseHeightmap(input, 9, 64);
        assertEquals(120, result[0] & 511L);
        assertEquals(64, (result[0] >>> 9) & 511L);
        assertEquals(80, (result[0] >>> 18) & 511L);
        assertEquals(20, (input[0] >>> 9) & 511L);
    }
    private static BitSet bits(int... values) {
        BitSet bits = new BitSet();
        for (int value : values) bits.set(value);
        return bits;
    }
}
