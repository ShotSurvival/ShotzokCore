package com.shotzok.keyshop.provenance;

import io.papermc.paper.persistence.PersistentDataContainerView;
import java.io.IOException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

public final class KeyShopProvenanceService implements AutoCloseable {
    public static final int CURRENT_VERSION = 1;

    static final NamespacedKey VERSION_KEY =
            new NamespacedKey("shotzokcore", "keyshop_provenance_version");
    static final NamespacedKey PRODUCT_ID_KEY =
            new NamespacedKey("shotzokcore", "keyshop_provenance_product");
    static final NamespacedKey TEMPLATE_FINGERPRINT_KEY =
            new NamespacedKey("shotzokcore", "keyshop_provenance_template");
    static final NamespacedKey SIGNATURE_KEY =
            new NamespacedKey("shotzokcore", "keyshop_provenance_signature");
    /**
     * Epoch milliseconds after which the item is spent. Absent on gear that
     * never expires, which is why an absent tag reads as 0 rather than as a
     * malformed claim.
     */
    static final NamespacedKey EXPIRES_AT_KEY =
            new NamespacedKey("shotzokcore", "keyshop_provenance_expires_at");
    /**
     * Total blocks this item may break before it is spent. Signed, so the
     * ceiling cannot be raised. Absent on gear with no block budget.
     */
    static final NamespacedKey BLOCK_BUDGET_KEY =
            new NamespacedKey("shotzokcore", "keyshop_provenance_block_budget");
    /**
     * Blocks broken so far. Deliberately outside the signature: it changes on
     * every swing, and a signature over a changing value would have to be
     * recomputed on every swing. Editing this tag down extends the tool, which
     * requires the ability to write item NBT - on this server, operator or
     * creative access. Raising the ceiling is not possible, and an item with a
     * tally but no valid signature is never acted on at all.
     */
    static final NamespacedKey BLOCKS_USED_KEY =
            new NamespacedKey("shotzokcore", "keyshop_provenance_blocks_used");

    /** Every tag this service ever writes onto an item. */
    private static final java.util.List<NamespacedKey> PROVENANCE_TAGS = java.util.List.of(
            VERSION_KEY,
            PRODUCT_ID_KEY,
            TEMPLATE_FINGERPRINT_KEY,
            SIGNATURE_KEY,
            EXPIRES_AT_KEY,
            BLOCK_BUDGET_KEY,
            BLOCKS_USED_KEY);

    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final int SECRET_BYTES = 32;

    private final byte[] secret;
    private Map<String, byte[]> currentTemplateFingerprints = Map.of();
    private boolean destroyed;

    KeyShopProvenanceService(byte[] secret) {
        if (secret == null || secret.length != SECRET_BYTES) {
            throw new IllegalArgumentException("The Keyshop provenance secret must contain exactly 32 bytes.");
        }
        this.secret = secret.clone();
    }

    /**
     * Whether key material has ever been established in this directory: the
     * key file or the establishment marker is present. Present-but-damaged
     * material still answers {@code true}, so {@link #loadOrCreate} gets the
     * chance to fail closed on it. Read-only; creates nothing.
     */
    public static boolean established(Path privateDirectory) {
        if (privateDirectory == null) {
            return false;
        }
        Path directory = privateDirectory.toAbsolutePath().normalize();
        return java.nio.file.Files.exists(
                        directory.resolve(KeyShopProvenanceKeyStore.KEY_FILE_NAME),
                        java.nio.file.LinkOption.NOFOLLOW_LINKS)
                || java.nio.file.Files.exists(
                        directory.resolve(KeyShopProvenanceKeyStore.MARKER_FILE_NAME),
                        java.nio.file.LinkOption.NOFOLLOW_LINKS);
    }

    public static KeyShopProvenanceService loadOrCreate(Path privateDirectory) throws IOException {
        byte[] secret = KeyShopProvenanceKeyStore.loadOrCreate(privateDirectory);
        try {
            return new KeyShopProvenanceService(secret);
        } finally {
            Arrays.fill(secret, (byte) 0);
        }
    }

    public void sign(ItemStack stack, String productId) {
        sign(stack, productId, 0L, 0);
    }

    public void sign(ItemStack stack, String productId, long expiresAtMillis) {
        sign(stack, productId, expiresAtMillis, 0);
    }

    /**
     * Signs an item, optionally binding the instant it expires and the number
     * of blocks it may break.
     *
     * @param expiresAtMillis epoch milliseconds, or 0 for gear that never
     *                        expires - which signs byte-identically to how it
     *                        did before timed gear existed
     * @param blockBudget     total blocks before the item is spent, or 0 for
     *                        gear with no block budget
     */
    public void sign(
            ItemStack stack,
            String productId,
            long expiresAtMillis,
            int blockBudget
    ) {
        if (stack == null) {
            throw new IllegalArgumentException("A Keyshop item stack is required.");
        }
        if (expiresAtMillis < 0L) {
            throw new IllegalArgumentException("A Keyshop expiry cannot be negative.");
        }
        if (blockBudget < 0) {
            throw new IllegalArgumentException("A Keyshop block budget cannot be negative.");
        }
        String normalizedProductId = KeyShopCanonicalCodec.normalizeProductId(productId);
        byte[] templateFingerprint = KeyShopCanonicalCodec.templateFingerprint(stack);
        byte[] signature = signClaims(
                CURRENT_VERSION,
                normalizedProductId,
                templateFingerprint,
                expiresAtMillis,
                blockBudget);
        boolean persisted = false;
        try {
            stack.editPersistentDataContainer(data -> {
                data.set(VERSION_KEY, PersistentDataType.INTEGER, CURRENT_VERSION);
                data.set(PRODUCT_ID_KEY, PersistentDataType.STRING, normalizedProductId);
                data.set(
                        TEMPLATE_FINGERPRINT_KEY,
                        PersistentDataType.BYTE_ARRAY,
                        templateFingerprint.clone());
                data.set(SIGNATURE_KEY, PersistentDataType.BYTE_ARRAY, signature.clone());
                if (expiresAtMillis > 0L) {
                    data.set(EXPIRES_AT_KEY, PersistentDataType.LONG, expiresAtMillis);
                } else {
                    data.remove(EXPIRES_AT_KEY);
                }
                if (blockBudget > 0) {
                    data.set(BLOCK_BUDGET_KEY, PersistentDataType.INTEGER, blockBudget);
                    // Issued unused; the tally is created here so the tooltip
                    // reads "3500 left" rather than nothing on the first look.
                    data.set(BLOCKS_USED_KEY, PersistentDataType.INTEGER, 0);
                } else {
                    data.remove(BLOCK_BUDGET_KEY);
                    data.remove(BLOCKS_USED_KEY);
                }
            });

            if (!verify(stack, normalizedProductId)) {
                throw new IllegalStateException("Could not persist valid Keyshop item provenance.");
            }
            persisted = true;
        } finally {
            Arrays.fill(templateFingerprint, (byte) 0);
            Arrays.fill(signature, (byte) 0);
            if (!persisted) {
                removeClaims(stack);
            }
        }
    }

    /**
     * Replaces the exact current direct-item templates accepted by the renamed
     * Keyshop sell exception. Removed or changed products become stale
     * immediately and remain ordinary, non-sellable renamed items.
     */
    public void replaceCurrentTemplates(Map<String, ItemStack> templates) {
        if (templates == null) {
            throw new IllegalArgumentException("Current Keyshop templates are required.");
        }
        Map<String, byte[]> replacement = new LinkedHashMap<>();
        boolean installed = false;
        try {
            for (Map.Entry<String, ItemStack> entry : templates.entrySet()) {
                String productId = KeyShopCanonicalCodec.normalizeProductId(entry.getKey());
                byte[] fingerprint =
                        KeyShopCanonicalCodec.templateFingerprint(entry.getValue());
                if (replacement.putIfAbsent(productId, fingerprint) != null) {
                    Arrays.fill(fingerprint, (byte) 0);
                    throw new IllegalArgumentException(
                            "Duplicate normalized Keyshop product id: " + productId);
                }
            }
            synchronized (this) {
                requireAvailable();
                wipeFingerprints(currentTemplateFingerprints);
                currentTemplateFingerprints = Map.copyOf(replacement);
                installed = true;
            }
        } finally {
            if (!installed) {
                wipeFingerprints(replacement);
            }
        }
    }

    /**
     * Whether the stack carries any Keyshop provenance tag at all, genuine or
     * not. A presence check only - no serialization, hashing or HMAC - so it is
     * cheap enough for anvil/grindstone/smithing prepare events.
     *
     * <p>It is not an authenticity check and must never authorize anything. It
     * answers "is this stack claiming to be Keyshop gear", which is exactly
     * the set of items that must either verify or be refused: an anvil edit
     * or a cleared name leaves the tags behind while breaking the signature.
     * An unreadable container answers {@code true}, so callers fail closed.
     */
    public static boolean carriesProvenanceTags(ItemStack stack) {
        if (stack == null) {
            return false;
        }
        try {
            if (stack.getType().isAir()) {
                return false;
            }
            PersistentDataContainerView data = stack.getPersistentDataContainer();
            if (data == null) {
                return false;
            }
            for (NamespacedKey key : PROVENANCE_TAGS) {
                if (data.has(key)) {
                    return true;
                }
            }
            return false;
        } catch (RuntimeException exception) {
            return true;
        }
    }

    public boolean verify(ItemStack stack) {
        return verifiedClaims(stack).isPresent();
    }

    public boolean verifyCurrent(ItemStack stack) {
        Claims claims = verifiedClaims(stack).orElse(null);
        if (claims == null) {
            return false;
        }
        byte[] current;
        synchronized (this) {
            if (destroyed) {
                return false;
            }
            byte[] stored = currentTemplateFingerprints.get(claims.productId());
            current = stored == null ? null : stored.clone();
        }
        if (current == null) {
            return false;
        }
        try {
            return MessageDigest.isEqual(claims.templateFingerprint(), current);
        } finally {
            Arrays.fill(current, (byte) 0);
        }
    }

    public boolean verify(ItemStack stack, String expectedProductId) {
        String normalizedExpected;
        try {
            normalizedExpected = KeyShopCanonicalCodec.normalizeProductId(expectedProductId);
        } catch (IllegalArgumentException exception) {
            return false;
        }
        return verifiedClaims(stack)
                .map(claims -> claims.productId().equals(normalizedExpected))
                .orElse(false);
    }

    public boolean verify(ItemStack stack, String expectedProductId, ItemStack currentTemplate) {
        String normalizedExpected;
        byte[] currentFingerprint;
        try {
            normalizedExpected = KeyShopCanonicalCodec.normalizeProductId(expectedProductId);
            currentFingerprint = KeyShopCanonicalCodec.templateFingerprint(currentTemplate);
        } catch (IllegalArgumentException | NullPointerException exception) {
            return false;
        }
        return verifiedClaims(stack)
                .map(claims -> claims.productId().equals(normalizedExpected)
                        && MessageDigest.isEqual(claims.templateFingerprint(), currentFingerprint))
                .orElse(false);
    }

    /**
     * Returns a bounded, non-secret reason for a failed template-registration
     * self-test. This intentionally exposes no item payload, claim, signature,
     * or secret material.
     */
    public VerificationStatus verificationStatus(
            ItemStack stack,
            String expectedProductId,
            ItemStack currentTemplate
    ) {
        if (stack == null || currentTemplate == null || isDestroyed()) {
            return VerificationStatus.UNAVAILABLE;
        }
        Claims claims = readClaims(stack).orElse(null);
        if (claims == null) {
            return VerificationStatus.MALFORMED_CLAIMS;
        }
        String normalizedExpected;
        byte[] expectedSignature;
        byte[] actualFingerprint;
        byte[] currentFingerprint;
        try {
            normalizedExpected =
                    KeyShopCanonicalCodec.normalizeProductId(expectedProductId);
            expectedSignature = signClaims(
                    claims.version(),
                    claims.productId(),
                    claims.templateFingerprint(),
                    claims.expiresAtMillis(),
                    claims.blockBudget());
            actualFingerprint = KeyShopCanonicalCodec.templateFingerprint(stack);
            currentFingerprint =
                    KeyShopCanonicalCodec.templateFingerprint(currentTemplate);
        } catch (IllegalArgumentException | IllegalStateException | NullPointerException exception) {
            return VerificationStatus.INVALID_TEMPLATE;
        }
        try {
            if (!MessageDigest.isEqual(expectedSignature, claims.signature())) {
                return VerificationStatus.SIGNATURE_MISMATCH;
            }
            if (!MessageDigest.isEqual(
                    actualFingerprint,
                    claims.templateFingerprint())) {
                return VerificationStatus.ITEM_FINGERPRINT_MISMATCH;
            }
            if (!claims.productId().equals(normalizedExpected)) {
                return VerificationStatus.PRODUCT_ID_MISMATCH;
            }
            if (!MessageDigest.isEqual(
                    currentFingerprint,
                    claims.templateFingerprint())) {
                return VerificationStatus.CURRENT_TEMPLATE_MISMATCH;
            }
            return VerificationStatus.VALID;
        } finally {
            Arrays.fill(expectedSignature, (byte) 0);
            Arrays.fill(actualFingerprint, (byte) 0);
            Arrays.fill(currentFingerprint, (byte) 0);
        }
    }

    private Optional<Claims> verifiedClaims(ItemStack stack) {
        if (stack == null || isDestroyed()) {
            return Optional.empty();
        }
        Claims claims = readClaims(stack).orElse(null);
        if (claims == null) {
            return Optional.empty();
        }

        byte[] expectedSignature;
        byte[] actualFingerprint;
        try {
            expectedSignature = signClaims(
                    claims.version(),
                    claims.productId(),
                    claims.templateFingerprint(),
                    claims.expiresAtMillis(),
                    claims.blockBudget());
            actualFingerprint = KeyShopCanonicalCodec.templateFingerprint(stack);
        } catch (IllegalArgumentException | IllegalStateException | NullPointerException exception) {
            return Optional.empty();
        }

        try {
            boolean signatureValid =
                    MessageDigest.isEqual(expectedSignature, claims.signature());
            boolean templateValid =
                    MessageDigest.isEqual(actualFingerprint, claims.templateFingerprint());
            return signatureValid & templateValid ? Optional.of(claims) : Optional.empty();
        } finally {
            Arrays.fill(expectedSignature, (byte) 0);
            Arrays.fill(actualFingerprint, (byte) 0);
        }
    }

    private Optional<Claims> readClaims(ItemStack stack) {
        PersistentDataContainerView data;
        try {
            data = stack.getPersistentDataContainer();
        } catch (RuntimeException exception) {
            return Optional.empty();
        }
        if (data == null
                || !data.has(VERSION_KEY, PersistentDataType.INTEGER)
                || !data.has(PRODUCT_ID_KEY, PersistentDataType.STRING)
                || !data.has(TEMPLATE_FINGERPRINT_KEY, PersistentDataType.BYTE_ARRAY)
                || !data.has(SIGNATURE_KEY, PersistentDataType.BYTE_ARRAY)) {
            return Optional.empty();
        }

        Integer version = data.get(VERSION_KEY, PersistentDataType.INTEGER);
        String productId = data.get(PRODUCT_ID_KEY, PersistentDataType.STRING);
        byte[] templateFingerprint = data.get(
                TEMPLATE_FINGERPRINT_KEY,
                PersistentDataType.BYTE_ARRAY);
        byte[] signature = data.get(SIGNATURE_KEY, PersistentDataType.BYTE_ARRAY);
        if (version == null
                || version != CURRENT_VERSION
                || productId == null
                || templateFingerprint == null
                || templateFingerprint.length != KeyShopCanonicalCodec.DIGEST_BYTES
                || signature == null
                || signature.length != KeyShopCanonicalCodec.DIGEST_BYTES) {
            return Optional.empty();
        }

        String normalizedProductId;
        try {
            normalizedProductId = KeyShopCanonicalCodec.normalizeProductId(productId);
        } catch (IllegalArgumentException exception) {
            return Optional.empty();
        }
        if (!productId.equals(normalizedProductId)) {
            return Optional.empty();
        }
        // Absent means "never expires", which is what every item issued before
        // timed gear existed looks like.
        Long expiresAt = data.has(EXPIRES_AT_KEY, PersistentDataType.LONG)
                ? data.get(EXPIRES_AT_KEY, PersistentDataType.LONG)
                : Long.valueOf(0L);
        if (expiresAt == null || expiresAt < 0L) {
            return Optional.empty();
        }
        // Absent means "no block budget", exactly as absent means "never
        // expires": every item issued before either feature existed reads as 0
        // and still verifies against its original signature.
        Integer blockBudget = data.has(BLOCK_BUDGET_KEY, PersistentDataType.INTEGER)
                ? data.get(BLOCK_BUDGET_KEY, PersistentDataType.INTEGER)
                : Integer.valueOf(0);
        if (blockBudget == null || blockBudget < 0) {
            return Optional.empty();
        }
        return Optional.of(new Claims(
                version,
                productId,
                templateFingerprint.clone(),
                signature.clone(),
                expiresAt,
                blockBudget));
    }

    private byte[] signClaims(
            int version,
            String productId,
            byte[] templateFingerprint,
            long expiresAtMillis,
            int blockBudget
    ) {
        byte[] key = secretSnapshot();
        byte[] payload = null;
        try {
            payload = KeyShopCanonicalCodec.signaturePayload(
                    version,
                    productId,
                    templateFingerprint,
                    expiresAtMillis,
                    blockBudget);
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(key, HMAC_ALGORITHM));
            return mac.doFinal(payload);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("HMAC-SHA256 is unavailable.", exception);
        } finally {
            Arrays.fill(key, (byte) 0);
            if (payload != null) {
                Arrays.fill(payload, (byte) 0);
            }
        }
    }

    private void removeClaims(ItemStack stack) {
        try {
            stack.editPersistentDataContainer(data -> {
                data.remove(VERSION_KEY);
                data.remove(PRODUCT_ID_KEY);
                data.remove(TEMPLATE_FINGERPRINT_KEY);
                data.remove(SIGNATURE_KEY);
                data.remove(EXPIRES_AT_KEY);
                data.remove(BLOCK_BUDGET_KEY);
                data.remove(BLOCKS_USED_KEY);
            });
        } catch (RuntimeException ignored) {
            // The failed stack is never issued; callers receive the original failure.
        }
    }

    /**
     * The instant this item stops being valid, for verified items only.
     *
     * <p>Empty covers both "never expires" and "not a genuine Keyshop item":
     * an unverified stack must not be able to claim an expiry, and a forged or
     * edited tag fails the signature rather than being believed.
     */
    public java.util.OptionalLong expiresAt(ItemStack stack) {
        Claims claims = verifiedClaims(stack).orElse(null);
        if (claims == null || claims.expiresAtMillis() <= 0L) {
            return java.util.OptionalLong.empty();
        }
        return java.util.OptionalLong.of(claims.expiresAtMillis());
    }

    /**
     * Whether this item is a genuine Keyshop item whose expiry has passed.
     *
     * <p>The cheap check runs first. Verifying costs a full item serialization
     * plus SHA-256 and HMAC, which is far more than can be spent on every slot
     * of every inventory a player opens, so a stack that does not even claim a
     * lapsed expiry is rejected before any of that happens. The answer is
     * unchanged either way: a forged or edited tag still has to survive the
     * signature check below to count as expired.
     */
    public boolean expired(ItemStack stack, long nowMillis) {
        if (!claimsExpiryAtOrBefore(stack, nowMillis)) {
            return false;
        }
        java.util.OptionalLong expiry = expiresAt(stack);
        return expiry.isPresent() && nowMillis >= expiry.getAsLong();
    }

    /**
     * The signed block budget, for verified items only.
     *
     * <p>Empty covers both "no budget" and "not a genuine Keyshop item".
     */
    public java.util.OptionalInt blockBudget(ItemStack stack) {
        Claims claims = verifiedClaims(stack).orElse(null);
        if (claims == null || claims.blockBudget() <= 0) {
            return java.util.OptionalInt.empty();
        }
        return java.util.OptionalInt.of(claims.blockBudget());
    }

    /**
     * Blocks broken so far, clamped to at least 0.
     *
     * <p>Unsigned, so this is read without verifying. Callers must establish
     * separately that the item is genuine before acting on the result; on its
     * own this is a display and bookkeeping value.
     */
    public int blocksUsed(ItemStack stack) {
        if (stack == null || isDestroyed()) {
            return 0;
        }
        try {
            PersistentDataContainerView data = stack.getPersistentDataContainer();
            if (data == null || !data.has(BLOCKS_USED_KEY, PersistentDataType.INTEGER)) {
                return 0;
            }
            Integer used = data.get(BLOCKS_USED_KEY, PersistentDataType.INTEGER);
            return used == null ? 0 : Math.max(0, used);
        } catch (RuntimeException exception) {
            return 0;
        }
    }

    /**
     * Adds one to the tally, saturating at the signed budget.
     *
     * <p>Cheap on purpose: this runs on every block break, so it does not
     * verify. It only writes when the stack already carries a budget tag, and
     * the tag it writes is outside the signature, so the item's provenance is
     * untouched. Whether the resulting item is actually spent - and may
     * therefore be destroyed - is answered by {@link #spent}, which does
     * verify.
     *
     * @return the tally after the increment, or 0 when this stack carries no
     *         block budget at all
     */
    public int recordBlockBroken(ItemStack stack) {
        if (stack == null || isDestroyed()) {
            return 0;
        }
        int budget;
        try {
            PersistentDataContainerView data = stack.getPersistentDataContainer();
            if (data == null || !data.has(BLOCK_BUDGET_KEY, PersistentDataType.INTEGER)) {
                return 0;
            }
            Integer claimed = data.get(BLOCK_BUDGET_KEY, PersistentDataType.INTEGER);
            if (claimed == null || claimed <= 0) {
                return 0;
            }
            budget = claimed;
        } catch (RuntimeException exception) {
            return 0;
        }
        int used = blocksUsed(stack);
        int next = used >= budget ? budget : used + 1;
        try {
            stack.editPersistentDataContainer(data ->
                    data.set(BLOCKS_USED_KEY, PersistentDataType.INTEGER, next));
        } catch (RuntimeException exception) {
            return 0;
        }
        return next;
    }

    /**
     * Whether this item is a genuine Keyshop item that has run out, by either
     * of the two ways a product can be limited.
     *
     * <p>Both cheap pre-filters run before any verification, for the reason
     * given on {@link #expired}: this is called for every slot of every
     * inventory a player opens.
     */
    public boolean spent(ItemStack stack, long nowMillis) {
        if (expired(stack, nowMillis)) {
            return true;
        }
        if (!claimsBudgetExhausted(stack)) {
            return false;
        }
        java.util.OptionalInt budget = blockBudget(stack);
        return budget.isPresent() && blocksUsed(stack) >= budget.getAsInt();
    }

    /**
     * Unverified pre-filter: does this stack claim a budget it has already
     * used up? Never a decision on its own, for the same reason as the expiry
     * pre-filter below.
     */
    private boolean claimsBudgetExhausted(ItemStack stack) {
        if (stack == null || isDestroyed()) {
            return false;
        }
        try {
            PersistentDataContainerView data = stack.getPersistentDataContainer();
            if (data == null || !data.has(BLOCK_BUDGET_KEY, PersistentDataType.INTEGER)) {
                return false;
            }
            Integer budget = data.get(BLOCK_BUDGET_KEY, PersistentDataType.INTEGER);
            return budget != null && budget > 0 && blocksUsed(stack) >= budget;
        } catch (RuntimeException exception) {
            return false;
        }
    }

    /**
     * Unverified pre-filter: does this stack carry an expiry tag that has
     * already lapsed? Never a decision on its own - the tag is attacker-visible
     * and only the signature makes it trustworthy.
     */
    private boolean claimsExpiryAtOrBefore(ItemStack stack, long nowMillis) {
        if (stack == null || isDestroyed()) {
            return false;
        }
        try {
            PersistentDataContainerView data = stack.getPersistentDataContainer();
            if (data == null || !data.has(EXPIRES_AT_KEY, PersistentDataType.LONG)) {
                return false;
            }
            Long claimed = data.get(EXPIRES_AT_KEY, PersistentDataType.LONG);
            return claimed != null && claimed > 0L && nowMillis >= claimed;
        } catch (RuntimeException exception) {
            return false;
        }
    }

    private static void wipeFingerprints(Map<String, byte[]> fingerprints) {
        fingerprints.values().forEach(value -> Arrays.fill(value, (byte) 0));
    }

    private void requireAvailable() {
        if (destroyed) {
            throw new IllegalStateException("Keyshop provenance is no longer available.");
        }
    }

    private synchronized byte[] secretSnapshot() {
        requireAvailable();
        return secret.clone();
    }

    private synchronized boolean isDestroyed() {
        return destroyed;
    }

    @Override
    public synchronized void close() {
        if (!destroyed) {
            Arrays.fill(secret, (byte) 0);
            wipeFingerprints(currentTemplateFingerprints);
            currentTemplateFingerprints = Map.of();
            destroyed = true;
        }
    }

    private record Claims(
            int version,
            String productId,
            byte[] templateFingerprint,
            byte[] signature,
            /** Epoch millis, or 0 when this product never expires. */
            long expiresAtMillis,
            /** Total breakable blocks, or 0 when this product has no budget. */
            int blockBudget
    ) {
    }

    public enum VerificationStatus {
        VALID,
        UNAVAILABLE,
        MALFORMED_CLAIMS,
        INVALID_TEMPLATE,
        SIGNATURE_MISMATCH,
        ITEM_FINGERPRINT_MISMATCH,
        PRODUCT_ID_MISMATCH,
        CURRENT_TEMPLATE_MISMATCH
    }
}
