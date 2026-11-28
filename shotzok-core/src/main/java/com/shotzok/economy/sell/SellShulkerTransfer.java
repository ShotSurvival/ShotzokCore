package com.shotzok.economy.sell;

import io.papermc.paper.datacomponent.DataComponentTypes;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.NamespacedKey;
import org.bukkit.block.ShulkerBox;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/** Lossless shulker split/reassembly primitives for the native Sell saga. */
final class SellShulkerTransfer {
    private static final byte MARKER_VERSION = 1;
    private static final int SHULKER_SIZE = 27;
    private static final int REMAINDER_MARKER_BYTES = 1 + 16 + 16;
    private static final int CONTENT_MARKER_BYTES = REMAINDER_MARKER_BYTES + 1;

    private final NamespacedKey remainderKey;
    private final NamespacedKey contentKey;

    SellShulkerTransfer(NamespacedKey remainderKey, NamespacedKey contentKey) {
        this.remainderKey = Objects.requireNonNull(remainderKey, "remainderKey");
        this.contentKey = Objects.requireNonNull(contentKey, "contentKey");
    }

    boolean isShulker(ItemStack item) {
        return item != null
                && !item.getType().isAir()
                && item.getType().name().endsWith("SHULKER_BOX");
    }

    /** Returns a fixed 27-slot clone, or empty when the item is not a shulker. */
    Optional<List<ItemStack>> contents(ItemStack item) {
        Objects.requireNonNull(item, "item");
        if (!isShulker(item)) {
            return Optional.empty();
        }
        if (item.getAmount() != 1 || item.hasData(DataComponentTypes.CONTAINER_LOOT)) {
            throw new IllegalArgumentException("Unsafe shulker amount or unresolved loot table.");
        }
        if (!(item.getItemMeta() instanceof BlockStateMeta meta)
                || !(meta.getBlockState() instanceof ShulkerBox shulker)) {
            throw new IllegalArgumentException("Shulker item has no readable block state.");
        }
        ItemStack[] stored = shulker.getInventory().getStorageContents();
        List<ItemStack> result = new ArrayList<>(SHULKER_SIZE);
        for (int slot = 0; slot < SHULKER_SIZE; slot++) {
            ItemStack content = slot < stored.length ? stored[slot] : null;
            result.add(empty(content) ? null : content.clone());
        }
        return Optional.of(Collections.unmodifiableList(result));
    }

    ItemStack remainder(
            ItemStack original,
            List<ItemStack> retained,
            UUID sessionId,
            UUID groupId
    ) {
        ItemStack result = withContents(original, retained);
        setMarker(result, remainderKey, encode(sessionId, groupId, -1));
        return result;
    }

    ItemStack escrowContent(
            ItemStack original,
            UUID sessionId,
            UUID groupId,
            int shulkerSlot
    ) {
        if (empty(original) || shulkerSlot < 0 || shulkerSlot >= SHULKER_SIZE) {
            throw new IllegalArgumentException("Invalid shulker escrow content.");
        }
        ItemStack result = original.clone();
        setMarker(result, contentKey, encode(sessionId, groupId, shulkerSlot));
        return result;
    }

    Optional<Marker> remainderMarker(ItemStack item) {
        return marker(item, remainderKey, false);
    }

    Optional<Marker> contentMarker(ItemStack item) {
        return marker(item, contentKey, true);
    }

    ItemStack stripRemainderMarker(ItemStack item) {
        return stripMarker(item, remainderKey);
    }

    ItemStack stripContentMarker(ItemStack item) {
        return stripMarker(item, contentKey);
    }

    ItemStack restoreContent(ItemStack remainder, int slot, ItemStack content) {
        if (slot < 0 || slot >= SHULKER_SIZE || empty(content)) {
            throw new IllegalArgumentException("Invalid shulker restore content.");
        }
        List<ItemStack> current = new ArrayList<>(contents(remainder).orElseThrow());
        if (!empty(current.get(slot))) {
            throw new IllegalArgumentException("Shulker restore slot is already occupied.");
        }
        current.set(slot, content.clone());
        return withContents(remainder, current);
    }

    ItemStack withContents(ItemStack source, List<ItemStack> contents) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(contents, "contents");
        if (contents.size() != SHULKER_SIZE) {
            throw new IllegalArgumentException("Shulker contents must contain exactly 27 slots.");
        }
        ItemStack result = source.clone();
        if (!(result.getItemMeta() instanceof BlockStateMeta meta)
                || !(meta.getBlockState() instanceof ShulkerBox shulker)) {
            throw new IllegalArgumentException("Shulker item has no writable block state.");
        }
        ItemStack[] replacement = new ItemStack[SHULKER_SIZE];
        for (int slot = 0; slot < SHULKER_SIZE; slot++) {
            ItemStack item = contents.get(slot);
            replacement[slot] = empty(item) ? null : item.clone();
        }
        shulker.getInventory().setStorageContents(replacement);
        meta.setBlockState(shulker);
        if (!result.setItemMeta(meta)) {
            throw new IllegalArgumentException("Shulker block state could not be applied.");
        }
        return result;
    }

    private Optional<Marker> marker(
            ItemStack item,
            NamespacedKey key,
            boolean slotRequired
    ) {
        if (empty(item)) {
            return Optional.empty();
        }
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return Optional.empty();
        }
        byte[] encoded = meta.getPersistentDataContainer().get(
                key, PersistentDataType.BYTE_ARRAY);
        if (encoded == null) {
            return Optional.empty();
        }
        int expected = slotRequired ? CONTENT_MARKER_BYTES : REMAINDER_MARKER_BYTES;
        if (encoded.length != expected) {
            throw new IllegalArgumentException("Malformed Sell shulker marker.");
        }
        ByteBuffer buffer = ByteBuffer.wrap(encoded);
        if (buffer.get() != MARKER_VERSION) {
            throw new IllegalArgumentException("Unsupported Sell shulker marker.");
        }
        UUID sessionId = new UUID(buffer.getLong(), buffer.getLong());
        UUID groupId = new UUID(buffer.getLong(), buffer.getLong());
        int slot = slotRequired ? Byte.toUnsignedInt(buffer.get()) : -1;
        if (slotRequired && slot >= SHULKER_SIZE) {
            throw new IllegalArgumentException("Sell shulker marker slot is invalid.");
        }
        return Optional.of(new Marker(sessionId, groupId, slot));
    }

    private ItemStack stripMarker(ItemStack item, NamespacedKey key) {
        Objects.requireNonNull(item, "item");
        ItemStack result = item.clone();
        ItemMeta meta = result.getItemMeta();
        if (meta == null) {
            throw new IllegalArgumentException("Sell shulker marker has no item meta.");
        }
        meta.getPersistentDataContainer().remove(key);
        if (!result.setItemMeta(meta)) {
            throw new IllegalArgumentException("Sell shulker marker could not be removed.");
        }
        return result;
    }

    private void setMarker(ItemStack item, NamespacedKey key, byte[] value) {
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            throw new IllegalArgumentException("Sell shulker item has no item meta.");
        }
        PersistentDataContainer data = meta.getPersistentDataContainer();
        data.set(key, PersistentDataType.BYTE_ARRAY, value);
        if (!item.setItemMeta(meta)) {
            throw new IllegalArgumentException("Sell shulker marker could not be applied.");
        }
    }

    private byte[] encode(UUID sessionId, UUID groupId, int slot) {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(groupId, "groupId");
        ByteBuffer buffer = ByteBuffer.allocate(
                slot < 0 ? REMAINDER_MARKER_BYTES : CONTENT_MARKER_BYTES);
        buffer.put(MARKER_VERSION);
        buffer.putLong(sessionId.getMostSignificantBits());
        buffer.putLong(sessionId.getLeastSignificantBits());
        buffer.putLong(groupId.getMostSignificantBits());
        buffer.putLong(groupId.getLeastSignificantBits());
        if (slot >= 0) {
            buffer.put((byte) slot);
        }
        return buffer.array();
    }

    private static boolean empty(ItemStack item) {
        return item == null || item.getType().isAir() || item.getAmount() <= 0;
    }

    record Marker(UUID sessionId, UUID groupId, int slot) {
        Marker {
            Objects.requireNonNull(sessionId, "sessionId");
            Objects.requireNonNull(groupId, "groupId");
        }
    }
}
