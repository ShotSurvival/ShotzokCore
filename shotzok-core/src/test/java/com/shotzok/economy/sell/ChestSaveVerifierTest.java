package com.shotzok.economy.sell;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.zip.DeflaterOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ChestSaveVerifierTest {
    @TempDir Path directory;
    @Test void regionDirectoriesFollowTheDimensionRatherThanTheWorldRoot() {
        assertEquals(directory.resolve("region"), ChestSaveVerifier.regionDirectory(directory, org.bukkit.World.Environment.NORMAL, null));
        assertEquals(directory.resolve("DIM-1/region"), ChestSaveVerifier.regionDirectory(directory, org.bukkit.World.Environment.NETHER, null));
        assertEquals(directory.resolve("DIM1/region"), ChestSaveVerifier.regionDirectory(directory, org.bukkit.World.Environment.THE_END, null));
        assertEquals(directory.resolve("dimensions/example/moon/region"), ChestSaveVerifier.regionDirectory(directory,
                org.bukkit.World.Environment.CUSTOM, new org.bukkit.NamespacedKey("example", "moon")));
    }
    @Test void onlyTheExactBlockEntityPositionAndRootPdcProveTheSave() throws Exception {
        var target = new ChestSaveVerifier.Target(directory.resolve("r.-1.0.mca"), -1, 64, 32);
        byte[] nbt = chunk(-1, 64, 32, "sale:POST:hash", false);
        assertTrue(ChestSaveVerifier.hasProof(nbt, target, "sale:POST:hash"));
        assertFalse(ChestSaveVerifier.hasProof(nbt, target, "other-sale:POST:hash"));
        assertFalse(ChestSaveVerifier.hasProof(chunk(0, 64, 32, "sale:POST:hash", false), target, "sale:POST:hash"));
        assertFalse(ChestSaveVerifier.hasProof(chunk(-1, 64, 32, "sale:POST:hash", true), target, "sale:POST:hash"));
        assertThrows(IOException.class, () -> ChestSaveVerifier.hasProof(new byte[]{10,0,0,9}, target, "sale:POST:hash"));
    }

    @Test void readsAndFlushesTheSavedZlibRegionSectorIncludingNegativeCoordinates() throws Exception {
        Path file = directory.resolve("r.-1.0.mca");
        var target = new ChestSaveVerifier.Target(file, -1, 64, 32);
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        try (var zlib = new DeflaterOutputStream(compressed)) { zlib.write(chunk(-1,64,32,"proof",false)); }
        byte[] bytes = new byte[12288];
        ByteBuffer region = ByteBuffer.wrap(bytes);
        region.putInt((31 + 32 * 2) * 4, (2 << 8) | 1);
        region.position(8192); region.putInt(compressed.size() + 1); region.put((byte)2); region.put(compressed.toByteArray());
        Files.write(file, bytes);
        assertTrue(ChestSaveVerifier.verify(target, "proof"));
        assertFalse(ChestSaveVerifier.verify(target, "wrong"));
        bytes[8196] = (byte)130; // external chunk pointer must never be mistaken for inline proof
        Files.write(file, bytes);
        assertFalse(ChestSaveVerifier.verify(target, "proof"));
    }

    private static byte[] chunk(int x, int y, int z, String proof, boolean nested) throws IOException {
        var bytes = new ByteArrayOutputStream();
        var out = new DataOutputStream(bytes);
        tag(out,10,""); tag(out,9,"block_entities"); out.writeByte(10); out.writeInt(1);
        tag(out,3,"x"); out.writeInt(x); tag(out,3,"y"); out.writeInt(y); tag(out,3,"z"); out.writeInt(z);
        if (nested) tag(out,10,"unrelated");
        tag(out,10,"PublicBukkitValues"); tag(out,8,ChestSaveVerifier.KEY); out.writeUTF(proof);
        out.writeByte(0); if (nested) out.writeByte(0);
        out.writeByte(0); out.writeByte(0);
        return bytes.toByteArray();
    }
    private static void tag(DataOutputStream out, int type, String name) throws IOException { out.writeByte(type); out.writeUTF(name); }
}
