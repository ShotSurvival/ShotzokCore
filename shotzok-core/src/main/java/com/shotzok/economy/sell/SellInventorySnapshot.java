package com.shotzok.economy.sell;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

/** Exact, bounded serialization of the 36 storage/hotbar slots visible in a chest. */
public final class SellInventorySnapshot {
    public static final int SLOT_COUNT = 36;
    public static final int MAXIMUM_ENCODED_BYTES = 8 * 1_048_576;
    private static final int VERSION = 1;

    private final List<byte[]> slots;
    private final byte[] encoded;

    private SellInventorySnapshot(List<byte[]> slots) {
        if (slots.size() != SLOT_COUNT) {
            throw new IllegalArgumentException("Native sell snapshot must contain 36 slots.");
        }
        List<byte[]> copied = new ArrayList<>(SLOT_COUNT);
        for (byte[] slot : slots) {
            byte[] value = slot == null ? null : slot.clone();
            if (value != null && (value.length == 0
                    || value.length > SellPreparedItem.MAXIMUM_SERIALIZED_BYTES)) {
                throw new IllegalArgumentException("Native sell slot exceeds its bound.");
            }
            copied.add(value);
        }
        this.slots = java.util.Collections.unmodifiableList(copied);
        this.encoded = encodeSlots(this.slots);
        if (encoded.length > MAXIMUM_ENCODED_BYTES) {
            throw new IllegalArgumentException("Native sell inventory exceeds its bound.");
        }
    }

    public static SellInventorySnapshot capture(PlayerInventory inventory) {
        Objects.requireNonNull(inventory, "inventory");
        List<byte[]> slots = new ArrayList<>(SLOT_COUNT);
        for (int slot = 0; slot < SLOT_COUNT; slot++) {
            ItemStack stack = inventory.getItem(slot);
            slots.add(empty(stack) ? null : stack.serializeAsBytes());
        }
        return new SellInventorySnapshot(slots);
    }

    static SellInventorySnapshot empty() {
        return new SellInventorySnapshot(
                java.util.Collections.nCopies(SLOT_COUNT, null));
    }

    public static SellInventorySnapshot decode(byte[] encoded) {
        Objects.requireNonNull(encoded, "encoded");
        if (encoded.length == 0 || encoded.length > MAXIMUM_ENCODED_BYTES) {
            throw new IllegalArgumentException("Native sell snapshot size is invalid.");
        }
        try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(encoded))) {
            if (input.readInt() != VERSION || input.readInt() != SLOT_COUNT) {
                throw new IllegalArgumentException("Native sell snapshot version is invalid.");
            }
            List<byte[]> slots = new ArrayList<>(SLOT_COUNT);
            for (int slot = 0; slot < SLOT_COUNT; slot++) {
                int length = input.readInt();
                if (length == -1) {
                    slots.add(null);
                } else {
                    if (length < 1 || length > SellPreparedItem.MAXIMUM_SERIALIZED_BYTES) {
                        throw new IllegalArgumentException("Native sell slot length is invalid.");
                    }
                    byte[] value = input.readNBytes(length);
                    if (value.length != length) {
                        throw new IllegalArgumentException("Native sell snapshot is truncated.");
                    }
                    slots.add(value);
                }
            }
            if (input.read() != -1) {
                throw new IllegalArgumentException("Native sell snapshot has trailing bytes.");
            }
            SellInventorySnapshot result = new SellInventorySnapshot(slots);
            if (!java.security.MessageDigest.isEqual(result.encoded, encoded)) {
                throw new IllegalArgumentException("Native sell snapshot is not canonical.");
            }
            return result;
        } catch (IOException exception) {
            throw new IllegalArgumentException("Native sell snapshot cannot be decoded.", exception);
        }
    }

    public byte[] encoded() {
        return encoded.clone();
    }

    public byte[] sha256() {
        return SellPayloadCodec.sha256(encoded);
    }

    public boolean matches(PlayerInventory inventory) {
        return java.security.MessageDigest.isEqual(
                encoded, capture(inventory).encoded);
    }

    public List<ItemStack> items() {
        List<ItemStack> result = new ArrayList<>();
        for (byte[] slot : slots) {
            if (slot != null) {
                result.add(ItemStack.deserializeBytes(slot));
            }
        }
        return result;
    }

    /** All 36 journaled slots in order, {@code null} where the slot was empty. */
    public List<ItemStack> slotItems() {
        List<ItemStack> result = new ArrayList<>(SLOT_COUNT);
        for (byte[] slot : slots) {
            result.add(slot == null ? null : ItemStack.deserializeBytes(slot));
        }
        return java.util.Collections.unmodifiableList(result);
    }

    /**
     * Rewrites all 36 slots from the journal. This recreates every journaled
     * item, so it is only safe once every one of them is known to be present
     * in what is being overwritten, or known to be lost (crash recovery).
     */
    public void restore(PlayerInventory inventory) {
        Objects.requireNonNull(inventory, "inventory");
        for (int slot = 0; slot < SLOT_COUNT; slot++) {
            byte[] value = slots.get(slot);
            inventory.setItem(slot, value == null ? null : ItemStack.deserializeBytes(value));
        }
    }

    private static byte[] encodeSlots(List<byte[]> slots) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream output = new DataOutputStream(bytes)) {
                output.writeInt(VERSION);
                output.writeInt(SLOT_COUNT);
                for (byte[] slot : slots) {
                    if (slot == null) {
                        output.writeInt(-1);
                    } else {
                        output.writeInt(slot.length);
                        output.write(slot);
                    }
                }
            }
            return bytes.toByteArray();
        } catch (IOException exception) {
            throw new IllegalStateException("In-memory native sell encoding failed.", exception);
        }
    }

    private static boolean empty(ItemStack stack) {
        return stack == null || stack.getType() == org.bukkit.Material.AIR;
    }
}
