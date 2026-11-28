package com.shotzok.economy.sell;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/**
 * Reads only the block-entity proof from committed region NBT; never uses Bukkit off-thread.
 * Blocking file I/O (including the fsync): call it from an async task, never the main thread.
 */
final class ChestSaveVerifier {
    static final String KEY = "shotzokcore:sell_chest_proof";
    record Target(Path region, int x, int y, int z) { }

    static Path regionDirectory(Path worldFolder, org.bukkit.World.Environment environment,
                                org.bukkit.NamespacedKey worldKey) {
        Path dimension = switch (environment) {
            case NORMAL -> worldFolder;
            case NETHER -> worldFolder.resolve("DIM-1");
            case THE_END -> worldFolder.resolve("DIM1");
            case CUSTOM -> worldFolder.resolve("dimensions").resolve(worldKey.getNamespace()).resolve(worldKey.getKey());
        };
        return dimension.resolve("region");
    }

    static boolean verify(Target target, String proof) throws IOException {
        Path path = target.region();
        if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return false;
        try (FileChannel file = FileChannel.open(path, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            int index = Math.floorMod(target.x() >> 4, 32) + 32 * Math.floorMod(target.z() >> 4, 32);
            ByteBuffer header = ByteBuffer.allocate(4);
            if (!read(file, header, index * 4L)) return false;
            int location = header.flip().getInt();
            int sector = location >>> 8;
            int sectors = location & 255;
            if (sector < 2 || sectors == 0) return false;
            ByteBuffer prefix = ByteBuffer.allocate(5);
            if (!read(file, prefix, sector * 4096L)) return false;
            prefix.flip();
            int length = prefix.getInt();
            int compression = Byte.toUnsignedInt(prefix.get());
            if (length <= 1 || length > sectors * 4096 - 4) return false;
            // Oversized external chunks and alternative compression fail closed.
            if (compression < 1 || compression > 3) return false;
            ByteBuffer payload = ByteBuffer.allocate(length - 1);
            if (!read(file, payload, sector * 4096L + 5)) return false;
            InputStream raw = new ByteArrayInputStream(payload.array());
            try (InputStream decoded = compression == 1 ? new GZIPInputStream(raw)
                    : compression == 2 ? new InflaterInputStream(raw) : raw) {
                byte[] nbt = decoded.readNBytes(32 * 1_048_576 + 1);
                if (nbt.length > 32 * 1_048_576) return false;
                boolean matches = hasProof(nbt, target, proof);
                // Needed for the proof, and only ever run by the async verifier task:
                // with sync-chunk-writes=false the server's region write is not
                // DSYNC, so a visible sector may still be only in the OS cache. An
                // fsync of this (same-process) file flushes it whichever handle
                // wrote it; WRITE access is required for that on Windows.
                if (matches) file.force(true);
                return matches;
            }
        }
    }

    private static boolean read(FileChannel file, ByteBuffer bytes, long position) throws IOException {
        while (bytes.hasRemaining()) {
            int count = file.read(bytes, position + bytes.position());
            if (count <= 0) return false;
        }
        return true;
    }

    static boolean hasProof(byte[] nbt, Target target, String proof) throws IOException {
        try (var in = new DataInputStream(new ByteArrayInputStream(nbt))) {
            if (in.readUnsignedByte() != 10) return false;
            in.readUTF();
            Scanner scanner = new Scanner(in);
            Map<String, Object> root = scanner.compound(0, true);
            if (in.read() != -1) return false;
            Object entities = root.get("block_entities");
            if (!(entities instanceof List<?> list)) return false;
            int matches = 0;
            for (Object entry : list) {
                if (!(entry instanceof Map<?, ?> entity)) continue;
                if (Objects.equals(entity.get("x"), target.x()) && Objects.equals(entity.get("y"), target.y())
                        && Objects.equals(entity.get("z"), target.z())
                        && entity.get("PublicBukkitValues") instanceof Map<?, ?> values
                        && proof.equals(values.get(KEY))) matches++;
            }
            return matches == 1;
        }
    }

    private static final class Scanner {
        private final DataInputStream in;
        private int nodes;
        Scanner(DataInputStream in) { this.in = in; }

        Map<String, Object> compound(int depth, boolean keep) throws IOException {
            Map<String, Object> result = new HashMap<>();
            int type;
            while ((type = in.readUnsignedByte()) != 0) {
                String name = in.readUTF();
                boolean wanted = keep && (name.equals("block_entities") || name.equals("x") || name.equals("y")
                        || name.equals("z") || name.equals("PublicBukkitValues") || name.equals(KEY));
                Object value = payload(type, depth + 1, wanted);
                if (wanted && result.putIfAbsent(name, value) != null) throw new IOException("Duplicate NBT key");
            }
            return result;
        }

        Object payload(int type, int depth, boolean keep) throws IOException {
            if (depth > 64 || ++nodes > 1_000_000) throw new IOException("NBT bound exceeded");
            return switch (type) {
                case 1 -> in.readByte(); case 2 -> in.readShort(); case 3 -> in.readInt();
                case 4 -> in.readLong(); case 5 -> in.readFloat(); case 6 -> in.readDouble();
                case 8 -> in.readUTF();
                case 7, 11, 12 -> { in.skipNBytes((long) length() * (type == 7 ? 1 : type == 11 ? 4 : 8)); yield Boolean.FALSE; }
                case 10 -> compound(depth, keep);
                case 9 -> {
                    int element = in.readUnsignedByte();
                    int size = length();
                    List<Object> values = new ArrayList<>();
                    for (int i = 0; i < size; i++) {
                        Object value = payload(element, depth + 1, keep);
                        if (keep) values.add(value);
                    }
                    yield values;
                }
                default -> throw new IOException("Unknown NBT tag");
            };
        }

        int length() throws IOException {
            int size = in.readInt();
            if (size < 0 || size > 1_000_000) throw new IOException("NBT collection bound exceeded");
            return size;
        }
    }
}
