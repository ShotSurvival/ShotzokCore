package com.shotzok.keyshop.provenance;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import io.papermc.paper.persistence.PersistentDataContainerView;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.serialization.ConfigurationSerializable;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;

final class KeyShopCanonicalCodec {
    static final int DIGEST_BYTES = 32;
    static final int MAX_PRODUCT_ID_BYTES = 64;
    static final int MAX_SERIALIZED_TEMPLATE_BYTES = 1_048_576;
    private static final int MAXIMUM_CANONICAL_DEPTH = 32;
    private static final int MAXIMUM_CANONICAL_NODES = 16_384;
    private static final int MAXIMUM_COLLECTION_SIZE = 4_096;
    /** Top-level key Paper's {@code serializeStack} writes the server data version under. */
    static final String DATA_VERSION_KEY = "DataVersion";
    /**
     * Minecraft 1.21.11's data version ({@code world_version} 4671). Every item
     * issued so far was fingerprinted with this value; see
     * {@link #pinDataVersion}. Never change it.
     */
    static final int PINNED_DATA_VERSION = 4671;

    private static final byte[] TEMPLATE_DOMAIN =
            "ShotzokCore\0KeyshopTemplate\0".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] PROVENANCE_DOMAIN =
            "ShotzokCore\0KeyshopProvenance\0".getBytes(StandardCharsets.US_ASCII);
    /**
     * Separates the optional expiry suffix from the fields before it, so a
     * payload carrying an expiry can never be read as one that does not.
     */
    private static final byte[] EXPIRY_DOMAIN =
            "ShotzokCore\0KeyshopExpiry\0".getBytes(StandardCharsets.US_ASCII);
    /**
     * Separates the optional block-budget suffix the same way. Each optional
     * field carries its own domain tag, so "expiry only", "budget only" and
     * "both" are three distinct payloads rather than three readings of one.
     */
    private static final byte[] BLOCK_BUDGET_DOMAIN =
            "ShotzokCore\0KeyshopBlockBudget\0".getBytes(StandardCharsets.US_ASCII);

    private KeyShopCanonicalCodec() {
    }

    static String normalizeProductId(String productId) {
        if (productId == null) {
            throw new IllegalArgumentException("A Keyshop product id is required.");
        }
        String normalized = productId.trim().toLowerCase(java.util.Locale.ROOT);
        byte[] encoded = normalized.getBytes(StandardCharsets.UTF_8);
        if (encoded.length == 0 || encoded.length > MAX_PRODUCT_ID_BYTES
                || !normalized.matches("[a-z0-9][a-z0-9._-]*")) {
            throw new IllegalArgumentException("The Keyshop product id is invalid.");
        }
        return normalized;
    }

    static byte[] templateFingerprint(ItemStack stack) {
        Objects.requireNonNull(stack, "stack");
        Material material = stack.getType();
        if (material == null
                || material == Material.AIR
                || material == Material.CAVE_AIR
                || material == Material.VOID_AIR) {
            throw new IllegalArgumentException("An air stack cannot carry Keyshop provenance.");
        }
        int amount = stack.getAmount();
        int maximumStackSize = stack.getMaxStackSize();
        if (maximumStackSize < 1
                || amount < 1
                || amount > maximumStackSize) {
            throw new IllegalArgumentException(
                    "The Keyshop item amount exceeds the physical Material stack limit.");
        }

        ItemStack canonical = Objects.requireNonNull(
                stack.clone(),
                "The Keyshop item clone is unavailable.");
        canonical.setAmount(1);
        /*
         * Vanilla durability is expected to change while a tool is used. If
         * DAMAGE stayed in the template fingerprint, the first durability hit
         * would make genuine budgeted gear unverifiable; its counter could
         * reach zero, but the fail-closed reaper would then refuse to remove
         * it. Reset only this vanilla-mutable component. Names, lore, enchants,
         * model data, custom data and every other component remain bound.
         */
        ItemMeta canonicalMeta = canonical.getItemMeta();
        if (canonicalMeta instanceof Damageable damageable && damageable.hasDamage()) {
            damageable.setDamage(0);
            if (!canonical.setItemMeta(canonicalMeta)) {
                throw new IllegalArgumentException(
                        "Could not normalize Keyshop item durability.");
            }
        }
        canonical.editPersistentDataContainer(data -> {
            data.remove(KeyShopProvenanceService.VERSION_KEY);
            data.remove(KeyShopProvenanceService.PRODUCT_ID_KEY);
            data.remove(KeyShopProvenanceService.TEMPLATE_FINGERPRINT_KEY);
            data.remove(KeyShopProvenanceService.SIGNATURE_KEY);
            // The expiry is per purchase, not part of the shop template, so an
            // issued timed item must still fingerprint to the same template as
            // the catalogue entry it came from.
            data.remove(KeyShopProvenanceService.EXPIRES_AT_KEY);
            data.remove(KeyShopProvenanceService.BLOCK_BUDGET_KEY);
            /*
             * The tally above all: it changes on every block break, so leaving
             * it in the fingerprint would break the signature on the first
             * swing and quietly make the pickaxe unsellable and unlistable.
             */
            data.remove(KeyShopProvenanceService.BLOCKS_USED_KEY);
        });
        PersistentDataContainerView canonicalData = canonical.getPersistentDataContainer();
        if (canonicalData == null
                || canonicalData.has(KeyShopProvenanceService.VERSION_KEY)
                || canonicalData.has(KeyShopProvenanceService.PRODUCT_ID_KEY)
                || canonicalData.has(KeyShopProvenanceService.TEMPLATE_FINGERPRINT_KEY)
                || canonicalData.has(KeyShopProvenanceService.SIGNATURE_KEY)
                || canonicalData.has(KeyShopProvenanceService.EXPIRES_AT_KEY)
                || canonicalData.has(KeyShopProvenanceService.BLOCK_BUDGET_KEY)
                || canonicalData.has(KeyShopProvenanceService.BLOCKS_USED_KEY)) {
            throw new IllegalArgumentException("Could not canonicalize Keyshop provenance metadata.");
        }

        byte[] serialized = canonicalSerialization(canonical);
        if (serialized == null
                || serialized.length == 0
                || serialized.length > MAX_SERIALIZED_TEMPLATE_BYTES) {
            throw new IllegalArgumentException("The serialized Keyshop item template is invalid.");
        }

        try {
            return sha256(write(out -> {
                out.write(TEMPLATE_DOMAIN);
                out.writeInt(KeyShopProvenanceService.CURRENT_VERSION);
                out.writeInt(serialized.length);
                out.write(serialized);
            }));
        } finally {
            java.util.Arrays.fill(serialized, (byte) 0);
        }
    }

    static byte[] signaturePayload(int version, String productId, byte[] templateFingerprint) {
        return signaturePayload(version, productId, templateFingerprint, 0L, 0);
    }

    static byte[] signaturePayload(
            int version,
            String productId,
            byte[] templateFingerprint,
            long expiresAtMillis
    ) {
        return signaturePayload(
                version, productId, templateFingerprint, expiresAtMillis, 0);
    }

    /**
     * Builds the signed payload, optionally binding an expiry instant to it.
     *
     * <p>An item without an expiry produces exactly the bytes this method
     * produced before expiries existed, so every signature already sitting in a
     * player's inventory still verifies. The provenance version is deliberately
     * not bumped for the same reason: it is hashed into the template
     * fingerprint, so raising it would invalidate every issued item at once.
     *
     * <p>Because the expiry is inside the signature, stripping or editing the
     * expiry tag on an item makes the whole claim fail rather than silently
     * turning a timed item into a permanent one.
     *
     * @param expiresAtMillis epoch milliseconds, or 0 for an item that never
     *                        expires
     * @param blockBudget     total blocks this item may break before it is
     *                        spent, or 0 for an item with no block budget
     */
    static byte[] signaturePayload(
            int version,
            String productId,
            byte[] templateFingerprint,
            long expiresAtMillis,
            int blockBudget
    ) {
        if (version != KeyShopProvenanceService.CURRENT_VERSION) {
            throw new IllegalArgumentException("Unsupported Keyshop provenance version.");
        }
        String normalizedProductId = normalizeProductId(productId);
        if (templateFingerprint == null || templateFingerprint.length != DIGEST_BYTES) {
            throw new IllegalArgumentException("The Keyshop template fingerprint is invalid.");
        }
        if (expiresAtMillis < 0L) {
            throw new IllegalArgumentException("A Keyshop expiry cannot be negative.");
        }
        if (blockBudget < 0) {
            throw new IllegalArgumentException("A Keyshop block budget cannot be negative.");
        }
        return write(out -> {
            out.write(PROVENANCE_DOMAIN);
            out.writeInt(version);
            writeUtf8(out, normalizedProductId);
            out.writeInt(templateFingerprint.length);
            out.write(templateFingerprint);
            if (expiresAtMillis > 0L) {
                out.write(EXPIRY_DOMAIN);
                out.writeLong(expiresAtMillis);
            }
            /*
             * The budget is signed; the running tally deliberately is not. A
             * signature covering a value that changes on every block break
             * would have to be recomputed on every block break, and the item
             * would be a different item each time. Signing the ceiling means
             * the limit itself cannot be raised, which is the part that
             * matters - see BLOCKS_USED_KEY.
             */
            if (blockBudget > 0) {
                out.write(BLOCK_BUDGET_DOMAIN);
                out.writeInt(blockBudget);
            }
        });
    }

    private static byte[] canonicalSerialization(ItemStack stack) {
        Map<String, Object> serialized;
        try {
            serialized = pinDataVersion(stack.serialize());
        } catch (RuntimeException exception) {
            throw new IllegalArgumentException(
                    "Paper could not semantically serialize the Keyshop item.",
                    exception);
        }
        CanonicalBudget budget = new CanonicalBudget();
        byte[] canonical = write(out -> writeCanonical(
                out,
                serialized,
                0,
                budget,
                new IdentityHashMap<>()));
        if (canonical.length == 0
                || canonical.length > MAX_SERIALIZED_TEMPLATE_BYTES) {
            throw new IllegalArgumentException(
                    "The canonical Keyshop item template is invalid or too large.");
        }
        return canonical;
    }

    /**
     * Replaces the running server's data version with the one every issued
     * item was fingerprinted under.
     *
     * <p>Paper's {@code ItemStack#serialize()} goes through
     * {@code CraftMagicNumbers#serializeStack}, which stamps the top-level
     * {@code DataVersion} of <em>the server doing the serializing</em>
     * ({@code NbtUtils.addCurrentDataVersion}), not of the item. Hashed as-is,
     * a Minecraft upgrade alone would change every fingerprint and every
     * Keyshop item and Sell Axe in circulation would stop verifying at once.
     *
     * <p>{@link #PINNED_DATA_VERSION} is exactly the value 1.21.11 writes, as an
     * {@code Integer} like Paper's, so every fingerprint computed today is byte
     * for byte what it was before this pin existed. Only that one top-level
     * entry is touched; the item id, count and every component stay bound. A
     * future version that changes how a component itself serializes can still
     * change fingerprints - that needs a migration, not this pin.
     */
    static Map<String, Object> pinDataVersion(Map<String, Object> serialized) {
        if (serialized == null
                || !(serialized.get(DATA_VERSION_KEY) instanceof Number)) {
            return serialized;
        }
        Map<String, Object> pinned = new java.util.LinkedHashMap<>(serialized);
        pinned.put(DATA_VERSION_KEY, Integer.valueOf(PINNED_DATA_VERSION));
        return pinned;
    }

    private static void writeCanonical(
            DataOutputStream output,
            Object value,
            int depth,
            CanonicalBudget budget,
            IdentityHashMap<Object, Boolean> active
    ) throws IOException {
        if (depth > MAXIMUM_CANONICAL_DEPTH || !budget.claimNode()) {
            throw new IllegalArgumentException(
                    "The Keyshop item template is too structurally complex.");
        }
        if (value == null) {
            output.writeByte(0);
        } else if (value instanceof String string) {
            output.writeByte(1);
            writeBoundedUtf8(output, string);
        } else if (value instanceof Boolean bool) {
            output.writeByte(2);
            output.writeBoolean(bool);
        } else if (value instanceof Byte number) {
            output.writeByte(3);
            output.writeByte(number);
        } else if (value instanceof Short number) {
            output.writeByte(4);
            output.writeShort(number);
        } else if (value instanceof Integer number) {
            output.writeByte(5);
            output.writeInt(number);
        } else if (value instanceof Long number) {
            output.writeByte(6);
            output.writeLong(number);
        } else if (value instanceof Float number) {
            output.writeByte(7);
            output.writeInt(Float.floatToIntBits(number));
        } else if (value instanceof Double number) {
            output.writeByte(8);
            output.writeLong(Double.doubleToLongBits(number));
        } else if (value instanceof byte[] bytes) {
            checkLength(bytes.length);
            output.writeByte(9);
            output.writeInt(bytes.length);
            output.write(bytes);
        } else if (value instanceof int[] integers) {
            checkArrayLength(integers.length, Integer.BYTES);
            output.writeByte(10);
            output.writeInt(integers.length);
            for (int integer : integers) {
                output.writeInt(integer);
            }
        } else if (value instanceof long[] longs) {
            checkArrayLength(longs.length, Long.BYTES);
            output.writeByte(11);
            output.writeInt(longs.length);
            for (long longValue : longs) {
                output.writeLong(longValue);
            }
        } else if (value instanceof Map<?, ?> map) {
            writeMap(output, map, depth, budget, active);
        } else if (value instanceof Collection<?> collection) {
            writeCollection(output, collection, depth, budget, active);
        } else if (value instanceof Object[] array) {
            writeCollection(
                    output,
                    java.util.Arrays.asList(array),
                    depth,
                    budget,
                    active);
        } else if (value instanceof NamespacedKey key) {
            output.writeByte(15);
            writeBoundedUtf8(output, key.toString());
        } else if (value instanceof Key key) {
            output.writeByte(16);
            writeBoundedUtf8(output, key.asString());
        } else if (value instanceof Enum<?> enumValue) {
            output.writeByte(17);
            writeBoundedUtf8(output, enumValue.getDeclaringClass().getName());
            writeBoundedUtf8(output, enumValue.name());
        } else if (value instanceof Component component) {
            output.writeByte(18);
            writeBoundedUtf8(
                    output,
                    GsonComponentSerializer.gson().serialize(component));
        } else if (value instanceof ConfigurationSerializable serializable) {
            if (active.put(value, Boolean.TRUE) != null) {
                throw new IllegalArgumentException(
                        "The Keyshop item serialization contains a cycle.");
            }
            try {
                output.writeByte(19);
                writeBoundedUtf8(output, value.getClass().getName());
                writeCanonical(
                        output,
                        serializable.serialize(),
                        depth + 1,
                        budget,
                        active);
            } finally {
                active.remove(value);
            }
        } else {
            throw new IllegalArgumentException(
                    "Unsupported Keyshop item serialization value: "
                            + value.getClass().getName());
        }
    }

    private static void writeMap(
            DataOutputStream output,
            Map<?, ?> map,
            int depth,
            CanonicalBudget budget,
            IdentityHashMap<Object, Boolean> active
    ) throws IOException {
        if (map.size() > MAXIMUM_COLLECTION_SIZE
                || active.put(map, Boolean.TRUE) != null) {
            throw new IllegalArgumentException(
                    "The Keyshop item serialization map is invalid or cyclic.");
        }
        try {
            TreeMap<String, Object> sorted = new TreeMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String key)
                        || sorted.putIfAbsent(key, entry.getValue()) != null) {
                    throw new IllegalArgumentException(
                            "The Keyshop item serialization has an invalid map key.");
                }
            }
            output.writeByte(12);
            output.writeInt(sorted.size());
            for (Map.Entry<String, Object> entry : sorted.entrySet()) {
                writeBoundedUtf8(output, entry.getKey());
                writeCanonical(
                        output,
                        entry.getValue(),
                        depth + 1,
                        budget,
                        active);
            }
        } finally {
            active.remove(map);
        }
    }

    private static void writeCollection(
            DataOutputStream output,
            Collection<?> collection,
            int depth,
            CanonicalBudget budget,
            IdentityHashMap<Object, Boolean> active
    ) throws IOException {
        if (collection.size() > MAXIMUM_COLLECTION_SIZE
                || active.put(collection, Boolean.TRUE) != null) {
            throw new IllegalArgumentException(
                    "The Keyshop item serialization collection is invalid or cyclic.");
        }
        try {
            output.writeByte(collection instanceof java.util.Set<?> ? 14 : 13);
            output.writeInt(collection.size());
            if (collection instanceof java.util.Set<?>) {
                List<byte[]> elements = new ArrayList<>(collection.size());
                long aggregateBytes = 0L;
                for (Object element : collection) {
                    byte[] encoded = write(nested -> writeCanonical(
                            nested,
                            element,
                            depth + 1,
                            budget,
                            active));
                    aggregateBytes = Math.addExact(
                            aggregateBytes,
                            Integer.BYTES + (long) encoded.length);
                    if (aggregateBytes > MAX_SERIALIZED_TEMPLATE_BYTES) {
                        throw new IllegalArgumentException(
                                "The canonical Keyshop item template is too large.");
                    }
                    elements.add(encoded);
                }
                elements.sort(KeyShopCanonicalCodec::compareUnsigned);
                for (byte[] element : elements) {
                    output.writeInt(element.length);
                    output.write(element);
                }
            } else {
                for (Object element : collection) {
                    writeCanonical(
                            output,
                            element,
                            depth + 1,
                            budget,
                            active);
                }
            }
        } finally {
            active.remove(collection);
        }
    }

    private static int compareUnsigned(byte[] first, byte[] second) {
        int shared = Math.min(first.length, second.length);
        for (int index = 0; index < shared; index++) {
            int comparison = Integer.compare(
                    Byte.toUnsignedInt(first[index]),
                    Byte.toUnsignedInt(second[index]));
            if (comparison != 0) {
                return comparison;
            }
        }
        return Integer.compare(first.length, second.length);
    }

    private static void checkArrayLength(int length, int bytesPerValue) {
        if (length < 0
                || length > MAXIMUM_COLLECTION_SIZE
                || (long) length * bytesPerValue
                > MAX_SERIALIZED_TEMPLATE_BYTES) {
            throw new IllegalArgumentException(
                    "The Keyshop item serialization array is too large.");
        }
    }

    private static void checkLength(int length) {
        if (length < 0 || length > MAX_SERIALIZED_TEMPLATE_BYTES) {
            throw new IllegalArgumentException(
                    "The Keyshop item serialization value is too large.");
        }
    }

    private static void writeBoundedUtf8(
            DataOutputStream output,
            String value
    ) throws IOException {
        byte[] encoded = value.getBytes(StandardCharsets.UTF_8);
        checkLength(encoded.length);
        output.writeInt(encoded.length);
        output.write(encoded);
    }

    private static byte[] sha256(byte[] value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("SHA-256 is unavailable.", exception);
        }
    }

    private static void writeUtf8(DataOutputStream output, String value) throws IOException {
        byte[] encoded = value.getBytes(StandardCharsets.UTF_8);
        output.writeInt(encoded.length);
        output.write(encoded);
    }

    private static byte[] write(Writer writer) {
        try {
            ByteArrayOutputStream bytes =
                    new BoundedByteArrayOutputStream(
                            MAX_SERIALIZED_TEMPLATE_BYTES);
            try (DataOutputStream output = new DataOutputStream(bytes)) {
                writer.write(output);
            }
            return bytes.toByteArray();
        } catch (IOException exception) {
            throw new IllegalStateException("Could not encode Keyshop provenance.", exception);
        }
    }

    @FunctionalInterface
    private interface Writer {
        void write(DataOutputStream output) throws IOException;
    }

    private static final class BoundedByteArrayOutputStream
            extends ByteArrayOutputStream {
        private final int maximumBytes;

        private BoundedByteArrayOutputStream(int maximumBytes) {
            super(Math.min(maximumBytes, 8_192));
            this.maximumBytes = maximumBytes;
        }

        @Override
        public synchronized void write(int value) {
            requireCapacity(1);
            super.write(value);
        }

        @Override
        public synchronized void write(byte[] value, int offset, int length) {
            Objects.checkFromIndexSize(offset, length, value.length);
            requireCapacity(length);
            super.write(value, offset, length);
        }

        private void requireCapacity(int additionalBytes) {
            if (additionalBytes < 0
                    || (long) count + additionalBytes > maximumBytes) {
                throw new IllegalArgumentException(
                        "The canonical Keyshop item template is too large.");
            }
        }
    }

    private static final class CanonicalBudget {
        private int remainingNodes = MAXIMUM_CANONICAL_NODES;

        private boolean claimNode() {
            return remainingNodes-- > 0;
        }
    }
}
