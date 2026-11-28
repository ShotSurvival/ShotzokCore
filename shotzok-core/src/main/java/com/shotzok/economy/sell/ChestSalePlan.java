package com.shotzok.economy.sell;

import java.io.*;
import java.util.*;
import org.bukkit.Bukkit;
import org.bukkit.block.Chest;
import org.bukkit.inventory.ItemStack;

/** Exact world source, kept in SQLite until the final chunk save is verified. */
final class ChestSalePlan {
    record Position(UUID world, int x, int y, int z) {
        Chest chest() {
            var loaded = Objects.requireNonNull(Bukkit.getWorld(world), "Chest world is unavailable");
            if (!(loaded.getBlockAt(x, y, z).getState() instanceof Chest chest)) {
                throw new IllegalStateException("Journaled chest is missing");
            }
            return chest;
        }
    }

    final List<Position> positions;
    final ItemStack[] before;
    final ItemStack[] after;

    ChestSalePlan(List<Position> positions, ItemStack[] before, ItemStack[] after) {
        if (positions.isEmpty() || positions.size() > 2 || new HashSet<>(positions).size() != positions.size()
                || before.length != positions.size() * 27 || after.length != before.length
                || positions.stream().anyMatch(p -> !p.world().equals(positions.getFirst().world()))) {
            throw new IllegalArgumentException("Invalid chest source");
        }
        this.positions = List.copyOf(positions);
        this.before = cloneItems(before);
        this.after = cloneItems(after);
    }

    static ItemStack[] cloneItems(ItemStack[] items) {
        return Arrays.stream(items).map(i -> empty(i) ? null : i.clone()).toArray(ItemStack[]::new);
    }

    static boolean empty(ItemStack item) {
        return item == null || item.getType().isAir() || item.getAmount() <= 0;
    }

    boolean matches(ItemStack[] expected) {
        ItemStack[] current = capture(positions);
        return Arrays.equals(current, expected);
    }

    boolean matchesRecoverableHalves() {
        ItemStack[] current = capture(positions);
        for (int start = 0; start < current.length; start += 27) {
            ItemStack[] half = Arrays.copyOfRange(current, start, start + 27);
            if (!Arrays.equals(half, Arrays.copyOfRange(before, start, start + 27))
                    && !Arrays.equals(half, Arrays.copyOfRange(after, start, start + 27))) return false;
        }
        return true;
    }

    static ItemStack[] capture(List<Position> positions) {
        ItemStack[] result = new ItemStack[positions.size() * 27];
        for (int half = 0; half < positions.size(); half++) {
            ItemStack[] contents = positions.get(half).chest().getBlockInventory().getStorageContents();
            if (contents.length != 27) throw new IllegalStateException("Unexpected chest size");
            System.arraycopy(cloneItems(contents), 0, result, half * 27, 27);
        }
        return result;
    }

    byte[] encode() {
        try {
            var bytes = new ByteArrayOutputStream();
            var out = new DataOutputStream(bytes);
            out.writeInt(1);
            out.writeInt(positions.size());
            for (Position p : positions) {
                out.writeLong(p.world().getMostSignificantBits());
                out.writeLong(p.world().getLeastSignificantBits());
                out.writeInt(p.x()); out.writeInt(p.y()); out.writeInt(p.z());
            }
            writeItems(out, before);
            writeItems(out, after);
            out.flush();
            if (bytes.size() > 16 * 1_048_576) throw new IllegalArgumentException("Chest source too large");
            return bytes.toByteArray();
        } catch (IOException failure) { throw new UncheckedIOException(failure); }
    }

    static ChestSalePlan decode(byte[] bytes) {
        if (bytes.length == 0 || bytes.length > 16 * 1_048_576) throw new IllegalArgumentException("Invalid chest source size");
        try (var in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            List<Position> positions = readPositions(in);
            int halves = positions.size();
            ChestSalePlan plan = new ChestSalePlan(positions, readItems(in, halves * 27), readItems(in, halves * 27));
            if (in.read() != -1) throw new IOException("Trailing chest source data");
            return plan;
        } catch (IOException failure) { throw new UncheckedIOException(failure); }
    }

    /**
     * Reads only the journaled positions, so a journal whose item bytes no
     * longer deserialize can still guard exactly its own chest.
     */
    static List<Position> decodePositions(byte[] bytes) {
        if (bytes.length == 0 || bytes.length > 16 * 1_048_576) throw new IllegalArgumentException("Invalid chest source size");
        try (var in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            return List.copyOf(readPositions(in));
        } catch (IOException failure) { throw new UncheckedIOException(failure); }
    }

    private static List<Position> readPositions(DataInputStream in) throws IOException {
        if (in.readInt() != 1) throw new IOException("Unknown chest source version");
        int halves = in.readInt();
        if (halves < 1 || halves > 2) throw new IOException("Invalid chest halves");
        List<Position> positions = new ArrayList<>();
        for (int h = 0; h < halves; h++) positions.add(new Position(
                new UUID(in.readLong(), in.readLong()), in.readInt(), in.readInt(), in.readInt()));
        return positions;
    }

    private static void writeItems(DataOutputStream out, ItemStack[] items) throws IOException {
        for (ItemStack item : items) {
            byte[] bytes = empty(item) ? new byte[0] : item.serializeAsBytes();
            if (bytes.length > SellPreparedItem.MAXIMUM_SERIALIZED_BYTES) throw new IOException("Chest item too large");
            out.writeInt(bytes.length); out.write(bytes);
        }
    }

    private static ItemStack[] readItems(DataInputStream in, int size) throws IOException {
        ItemStack[] items = new ItemStack[size];
        for (int slot = 0; slot < size; slot++) {
            int length = in.readInt();
            if (length < 0 || length > SellPreparedItem.MAXIMUM_SERIALIZED_BYTES) throw new IOException("Invalid item size");
            if (length == 0) continue;
            byte[] item = in.readNBytes(length);
            if (item.length != length) throw new EOFException("Truncated chest item");
            items[slot] = ItemStack.deserializeBytes(item);
        }
        return items;
    }
}
