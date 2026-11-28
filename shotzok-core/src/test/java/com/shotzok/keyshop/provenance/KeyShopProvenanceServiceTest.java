package com.shotzok.keyshop.provenance;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class KeyShopProvenanceServiceTest {
    private static final NamespacedKey CUSTOM_KEY =
            new NamespacedKey("shotzokcore", "test_component");
    private static final NamespacedKey SECOND_CUSTOM_KEY =
            new NamespacedKey("shotzokcore", "second_test_component");

    @Test
    void semanticSerializationMapOrderDoesNotChangeTheTemplateFingerprint() {
        TestItemStack first = new TestItemStack(
                Material.NETHERITE_SWORD,
                1,
                "same-components".getBytes(StandardCharsets.UTF_8));
        first.data().set(CUSTOM_KEY, PersistentDataType.STRING, "first");
        first.data().set(SECOND_CUSTOM_KEY, PersistentDataType.INTEGER, 2);
        TestItemStack reordered = new TestItemStack(
                Material.NETHERITE_SWORD,
                1,
                "same-components".getBytes(StandardCharsets.UTF_8));
        reordered.data().set(SECOND_CUSTOM_KEY, PersistentDataType.INTEGER, 2);
        reordered.data().set(CUSTOM_KEY, PersistentDataType.STRING, "first");

        assertArrayEquals(
                KeyShopCanonicalCodec.templateFingerprint(first),
                KeyShopCanonicalCodec.templateFingerprint(reordered));
    }

    /*
     * Golden value computed with the codec as it shipped on 1.21.11, before
     * the data version was pinned. If this changes, every Keyshop item in
     * circulation stops verifying.
     */
    private static final String GOLDEN_1_21_11_FINGERPRINT =
            "5afe7d3f6147e4c87f30a72f5add6eb5498ee1cdc8883d7bbd6fc47f45b540ba";

    private static TestItemStack dataVersionedItem(Object dataVersion) {
        TestItemStack stack = new TestItemStack(
                Material.NETHERITE_AXE,
                1,
                "mythic-axe-components".getBytes(StandardCharsets.UTF_8));
        stack.data().set(CUSTOM_KEY, PersistentDataType.STRING, "pinned");
        stack.putSerializedValue("DataVersion", dataVersion);
        stack.putSerializedValue("schema_version", 1);
        return stack;
    }

    @Test
    void pinningTheDataVersionLeavesTodaysFingerprintsByteIdentical() {
        assertEquals(
                GOLDEN_1_21_11_FINGERPRINT,
                java.util.HexFormat.of().formatHex(
                        KeyShopCanonicalCodec.templateFingerprint(
                                dataVersionedItem(4671))));
    }

    @Test
    void aMinecraftUpgradeAloneDoesNotInvalidateIssuedGear() {
        TestItemStack issued = dataVersionedItem(4671);
        try (KeyShopProvenanceService service =
                     new KeyShopProvenanceService(secret((byte) 53))) {
            service.sign(issued, "mythic_axe_prime", 1_900_000_000_000L);

            // The same item as a newer server serializes it: only the
            // running server's data version differs.
            TestItemStack upgraded = issued.clone();
            upgraded.putSerializedValue("DataVersion", 4790);
            assertTrue(service.verify(upgraded, "mythic_axe_prime"));
            assertEquals(1_900_000_000_000L, service.expiresAt(upgraded).orElseThrow());
            assertArrayEquals(
                    KeyShopCanonicalCodec.templateFingerprint(issued),
                    KeyShopCanonicalCodec.templateFingerprint(upgraded));

            // Anything else about the item is still bound.
            TestItemStack changed = upgraded.clone();
            changed.setComponentPayload("renamed".getBytes(StandardCharsets.UTF_8));
            assertFalse(service.verify(changed));
        }
    }

    @Test
    void anItemWithoutADataVersionEntryIsNotGivenOne() {
        TestItemStack plain = new TestItemStack(
                Material.NETHERITE_AXE,
                1,
                "mythic-axe-components".getBytes(StandardCharsets.UTF_8));
        TestItemStack versioned = plain.clone();
        versioned.putSerializedValue("DataVersion", 4671);

        assertFalse(Arrays.equals(
                KeyShopCanonicalCodec.templateFingerprint(plain),
                KeyShopCanonicalCodec.templateFingerprint(versioned)));
    }

    @Test
    void exactSignedTemplateVerifiesAndAmountIsNormalized() {
        TestItemStack stack = new TestItemStack(
                Material.GOLDEN_APPLE,
                1,
                "name+lore+model+components".getBytes(StandardCharsets.UTF_8));
        stack.data().set(CUSTOM_KEY, PersistentDataType.STRING, "immutable-value");
        byte[] originalPayload = stack.componentPayload();

        try (KeyShopProvenanceService service =
                     new KeyShopProvenanceService(secret((byte) 11))) {
            service.sign(stack, "golden_apples");

            assertTrue(service.verify(stack));
            assertTrue(service.verify(stack, "golden_apples"));
            stack.setAmount(64);
            assertTrue(service.verify(stack));
            assertArrayEquals(originalPayload, stack.componentPayload());
            assertTrue(stack.data().has(CUSTOM_KEY, PersistentDataType.STRING));
        }
    }

    @Test
    void everyImmutableTemplateMutationInvalidatesTheSignature() {
        TestItemStack original = new TestItemStack(
                Material.DIAMOND_PICKAXE,
                1,
                "original-components".getBytes(StandardCharsets.UTF_8));
        original.data().set(CUSTOM_KEY, PersistentDataType.STRING, "original-pdc");

        try (KeyShopProvenanceService service =
                     new KeyShopProvenanceService(secret((byte) 17))) {
            service.sign(original, "diamond_pickaxe");
            assertTrue(service.verify(original));

            TestItemStack changedComponents = original.clone();
            changedComponents.setComponentPayload("renamed-or-relored".getBytes(StandardCharsets.UTF_8));
            assertFalse(service.verify(changedComponents));

            TestItemStack changedMaterial = original.clone();
            changedMaterial.setType(Material.NETHERITE_PICKAXE);
            assertFalse(service.verify(changedMaterial));

            TestItemStack changedPdc = original.clone();
            changedPdc.data().set(CUSTOM_KEY, PersistentDataType.STRING, "tampered");
            assertFalse(service.verify(changedPdc));

            TestItemStack removedPdc = original.clone();
            removedPdc.data().remove(CUSTOM_KEY);
            assertFalse(service.verify(removedPdc));
        }
    }

    @Test
    void forgedMalformedAndStaleClaimsAreRejected() {
        TestItemStack signed = new TestItemStack(
                Material.NETHERITE_SWORD,
                1,
                "signed-template".getBytes(StandardCharsets.UTF_8));
        try (KeyShopProvenanceService service =
                     new KeyShopProvenanceService(secret((byte) 23))) {
            service.sign(signed, "netherite_sword");

            TestItemStack copiedToDifferentItem = signed.clone();
            copiedToDifferentItem.setComponentPayload(
                    "different-template".getBytes(StandardCharsets.UTF_8));
            assertFalse(service.verify(copiedToDifferentItem));

            TestItemStack wrongProduct = signed.clone();
            wrongProduct.data().set(
                    KeyShopProvenanceService.PRODUCT_ID_KEY,
                    PersistentDataType.STRING,
                    "diamond_pickaxe");
            assertFalse(service.verify(wrongProduct));

            TestItemStack wrongVersion = signed.clone();
            wrongVersion.data().set(
                    KeyShopProvenanceService.VERSION_KEY,
                    PersistentDataType.INTEGER,
                    2);
            assertFalse(service.verify(wrongVersion));

            TestItemStack wrongSignature = signed.clone();
            byte[] signature = wrongSignature.data().get(
                    KeyShopProvenanceService.SIGNATURE_KEY,
                    PersistentDataType.BYTE_ARRAY);
            signature[0] ^= 0x40;
            wrongSignature.data().set(
                    KeyShopProvenanceService.SIGNATURE_KEY,
                    PersistentDataType.BYTE_ARRAY,
                    signature);
            assertFalse(service.verify(wrongSignature));

            TestItemStack staleTemplate = new TestItemStack(
                    Material.NETHERITE_SWORD,
                    1,
                    "new-config-template".getBytes(StandardCharsets.UTF_8));
            assertFalse(service.verify(signed, "netherite_sword", staleTemplate));
            assertTrue(service.verify(signed, "netherite_sword", unsignedTemplateOf(signed)));

            service.replaceCurrentTemplates(
                    Map.of("netherite_sword", unsignedTemplateOf(signed)));
            assertTrue(service.verifyCurrent(signed));
            service.replaceCurrentTemplates(Map.of("netherite_sword", staleTemplate));
            assertFalse(service.verifyCurrent(signed));
            service.replaceCurrentTemplates(Map.of());
            assertFalse(service.verifyCurrent(signed));
        }
    }

    @Test
    void differentSecretAndClosedServiceFailClosed() {
        TestItemStack stack = new TestItemStack(
                Material.GOLDEN_APPLE,
                8,
                "keyshop-golden-apples".getBytes(StandardCharsets.UTF_8));
        KeyShopProvenanceService issuer =
                new KeyShopProvenanceService(secret((byte) 31));
        issuer.sign(stack, "golden_apples");

        try (KeyShopProvenanceService attacker =
                     new KeyShopProvenanceService(secret((byte) 32))) {
            assertFalse(attacker.verify(stack));
        }
        issuer.close();
        assertFalse(issuer.verify(stack));
        assertThrows(
                IllegalStateException.class,
                () -> issuer.sign(stack, "golden_apples"));
    }

    @Test
    void oversizedOrAirTemplatesCannotBeSigned() {
        try (KeyShopProvenanceService service =
                     new KeyShopProvenanceService(secret((byte) 41))) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> service.sign(
                            new TestItemStack(Material.AIR, 1, new byte[]{1}),
                            "air"));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> service.sign(
                            new TestItemStack(
                                    Material.STONE,
                                    1,
                                    new byte[KeyShopCanonicalCodec.MAX_SERIALIZED_TEMPLATE_BYTES + 1]),
                            "oversized"));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> service.sign(
                            new TestItemStack(
                                    Material.NETHERITE_SWORD,
                                    64,
                                    new byte[]{1}),
                            "impossible_sword_stack"));
        }
    }

    @Test
    void aggregateSemanticSerializationIsBoundedDuringEncoding() {
        TestItemStack oversizedAggregate = new TestItemStack(
                Material.STONE,
                1,
                new byte[] {1});
        byte[] fragment = new byte[8_192];
        for (int index = 0; index < 129; index++) {
            oversizedAggregate.putSerializedValue(
                    "aggregate-" + index,
                    fragment.clone());
        }

        try (KeyShopProvenanceService service =
                     new KeyShopProvenanceService(secret((byte) 43))) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> service.sign(oversizedAggregate, "aggregate_limit"));
            assertFalse(service.verify(oversizedAggregate));
        }
    }

    @Test
    void durableKeyReloadPreservesVerification(@TempDir Path temporaryDirectory) throws IOException {
        Path privateDirectory = temporaryDirectory.resolve("private");
        TestItemStack stack = new TestItemStack(
                Material.NETHERITE_SWORD,
                1,
                "persistent-secret".getBytes(StandardCharsets.UTF_8));
        try (KeyShopProvenanceService first =
                     KeyShopProvenanceService.loadOrCreate(privateDirectory)) {
            first.sign(stack, "netherite_sword");
        }
        try (KeyShopProvenanceService reloaded =
                     KeyShopProvenanceService.loadOrCreate(privateDirectory)) {
            assertTrue(reloaded.verify(stack));
        }
    }

    @Test
    void missingOrTruncatedEstablishedKeyFailsClosed(@TempDir Path temporaryDirectory)
            throws IOException {
        Path privateDirectory = temporaryDirectory.resolve("private");
        try (KeyShopProvenanceService ignored =
                     KeyShopProvenanceService.loadOrCreate(privateDirectory)) {
            // Establish the key and marker.
        }
        Path key = privateDirectory.resolve(KeyShopProvenanceKeyStore.KEY_FILE_NAME);
        byte[] established = Files.readAllBytes(key);

        Files.delete(key);
        assertThrows(
                IOException.class,
                () -> KeyShopProvenanceService.loadOrCreate(privateDirectory));

        Files.write(key, Arrays.copyOf(established, 1));
        assertThrows(
                IOException.class,
                () -> KeyShopProvenanceService.loadOrCreate(privateDirectory));
        Arrays.fill(established, (byte) 0);
    }

    @Test
    void existingEmptyPrivateDirectoryCannotSilentlyRotateTheKey(
            @TempDir Path temporaryDirectory
    ) throws IOException {
        Path privateDirectory = temporaryDirectory.resolve("private");
        Files.createDirectory(privateDirectory);

        assertThrows(
                IOException.class,
                () -> KeyShopProvenanceService.loadOrCreate(privateDirectory));
    }

    private static TestItemStack unsignedTemplateOf(TestItemStack signed) {
        TestItemStack template = signed.clone();
        template.data().remove(KeyShopProvenanceService.VERSION_KEY);
        template.data().remove(KeyShopProvenanceService.PRODUCT_ID_KEY);
        template.data().remove(KeyShopProvenanceService.TEMPLATE_FINGERPRINT_KEY);
        template.data().remove(KeyShopProvenanceService.SIGNATURE_KEY);
        template.setAmount(1);
        return template;
    }

    @Test
    void gearWithoutAnExpirySignsExactlyAsItDidBeforeExpiriesExisted() {
        /*
         * Every mythic item already in a player's inventory was signed without
         * an expiry. If that payload changed shape, all of them would stop
         * verifying at once - and the visible symptom is only that they quietly
         * become unsellable, which nobody reports for days.
         */
        byte[] fingerprint = new byte[32];
        Arrays.fill(fingerprint, (byte) 7);

        assertArrayEquals(
                KeyShopCanonicalCodec.signaturePayload(1, "mythic_axe", fingerprint),
                KeyShopCanonicalCodec.signaturePayload(1, "mythic_axe", fingerprint, 0L));
    }

    @Test
    void anExpiryIsBoundIntoTheSignatureAndSurvivesARoundTrip() {
        TestItemStack stack = new TestItemStack(
                Material.NETHERITE_PICKAXE,
                1,
                "timed-gear".getBytes(StandardCharsets.UTF_8));
        long expiry = 1_900_000_000_000L;

        try (KeyShopProvenanceService service =
                     new KeyShopProvenanceService(secret((byte) 41))) {
            service.sign(stack, "mythic_pickaxe_prime", expiry);

            assertTrue(service.verify(stack, "mythic_pickaxe_prime"));
            assertEquals(expiry, service.expiresAt(stack).orElseThrow());
            assertTrue(service.expired(stack, expiry));
            assertTrue(service.expired(stack, expiry + 1));
            assertFalse(service.expired(stack, expiry - 1));
        }
    }

    @Test
    void gearWithoutABlockBudgetSignsExactlyAsItDidBeforeBudgetsExisted() {
        // Same contract as the expiry suffix: an item that uses neither
        // optional field must produce the original payload byte for byte, or
        // every mythic item in circulation stops verifying at once.
        byte[] fingerprint = new byte[32];
        Arrays.fill(fingerprint, (byte) 7);

        assertArrayEquals(
                KeyShopCanonicalCodec.signaturePayload(1, "mythic_axe", fingerprint),
                KeyShopCanonicalCodec.signaturePayload(
                        1, "mythic_axe", fingerprint, 0L, 0));
        // Expiry-only items keep the payload they had before budgets existed.
        assertArrayEquals(
                KeyShopCanonicalCodec.signaturePayload(
                        1, "mythic_axe", fingerprint, 99L),
                KeyShopCanonicalCodec.signaturePayload(
                        1, "mythic_axe", fingerprint, 99L, 0));
    }

    @Test
    void anExpiryAndABudgetAreDistinguishableFromEachOther() {
        /*
         * Each optional field carries its own domain tag, so "expires at 3500"
         * and "budget of 3500" can never collide into the same signed bytes.
         */
        byte[] fingerprint = new byte[32];
        Arrays.fill(fingerprint, (byte) 3);

        assertFalse(Arrays.equals(
                KeyShopCanonicalCodec.signaturePayload(
                        1, "mythic_pickaxe", fingerprint, 3500L, 0),
                KeyShopCanonicalCodec.signaturePayload(
                        1, "mythic_pickaxe", fingerprint, 0L, 3500)));
    }

    @Test
    void aBlockBudgetIsBoundIntoTheSignatureAndCountsDown() {
        TestItemStack stack = new TestItemStack(
                Material.NETHERITE_PICKAXE,
                1,
                "budgeted-gear".getBytes(StandardCharsets.UTF_8));

        try (KeyShopProvenanceService service =
                     new KeyShopProvenanceService(secret((byte) 51))) {
            service.sign(stack, "mythic_pickaxe_prime", 0L, 3);

            assertTrue(service.verify(stack, "mythic_pickaxe_prime"));
            assertEquals(3, service.blockBudget(stack).orElseThrow());
            assertEquals(0, service.blocksUsed(stack));
            // A budgeted item with no expiry must never look time-expired.
            assertFalse(service.expired(stack, Long.MAX_VALUE));

            assertEquals(1, service.recordBlockBroken(stack));
            assertFalse(service.spent(stack, 0L));
            assertEquals(2, service.recordBlockBroken(stack));
            assertFalse(service.spent(stack, 0L));
            assertEquals(3, service.recordBlockBroken(stack));
            assertTrue(service.spent(stack, 0L));

            // Saturates rather than overflowing past the signed ceiling.
            assertEquals(3, service.recordBlockBroken(stack));
            assertTrue(service.verify(stack, "mythic_pickaxe_prime"));
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {3500, Integer.MAX_VALUE})
    void maximumStoredTallyCannotOverflowAndReviveSpentGear(int budget) {
        TestItemStack stack = new TestItemStack(Material.NETHERITE_PICKAXE, 1,
                "budgeted-gear".getBytes(StandardCharsets.UTF_8));
        try (KeyShopProvenanceService service = new KeyShopProvenanceService(secret((byte) 52))) {
            service.sign(stack, "chunk_destroyer", 0L, budget);
            stack.data().set(KeyShopProvenanceService.BLOCKS_USED_KEY,
                    PersistentDataType.INTEGER, Integer.MAX_VALUE);
            assertTrue(service.spent(stack, 0L));
            assertEquals(budget, service.recordBlockBroken(stack));
            assertTrue(service.spent(stack, 0L));
            assertTrue(service.verify(stack));
        }
    }

    @Test
    void vanillaDurabilityCannotStopBudgetedGearBeingSpent() {
        TestItemStack stack = new TestItemStack(
                Material.NETHERITE_PICKAXE,
                1,
                "budgeted-gear".getBytes(StandardCharsets.UTF_8));

        try (KeyShopProvenanceService service =
                     new KeyShopProvenanceService(secret((byte) 52))) {
            service.sign(stack, "chunk_destroyer", 0L, 2);

            // Vanilla applies durability while the independently tracked block
            // budget is consumed. Damage must not invalidate provenance and
            // leave a genuine pickaxe stuck at "0 blocks left".
            stack.setDamageForTest(37);
            assertTrue(service.verify(stack));
            assertEquals(1, service.recordBlockBroken(stack));
            stack.setDamageForTest(38);
            assertEquals(2, service.recordBlockBroken(stack));
            assertTrue(service.spent(stack, 0L));
        }
    }

    @Test
    void spendingBlocksNeverInvalidatesTheSignature() {
        /*
         * The whole reason the tally sits outside the signature. If it were
         * signed, the first swing would change the item's own claim and the
         * pickaxe would silently stop being sellable and listable halfway
         * through its life.
         */
        TestItemStack stack = new TestItemStack(
                Material.NETHERITE_PICKAXE,
                1,
                "budgeted-gear".getBytes(StandardCharsets.UTF_8));

        try (KeyShopProvenanceService service =
                     new KeyShopProvenanceService(secret((byte) 53))) {
            service.sign(stack, "mythic_pickaxe_prime", 0L, 3500);
            byte[] fingerprintBefore =
                    KeyShopCanonicalCodec.templateFingerprint(stack);

            for (int block = 0; block < 100; block++) {
                service.recordBlockBroken(stack);
            }

            assertEquals(100, service.blocksUsed(stack));
            assertTrue(service.verify(stack, "mythic_pickaxe_prime"));
            // The tally is stripped from the fingerprint, so a part-used
            // pickaxe still matches the catalogue template it came from.
            assertArrayEquals(
                    fingerprintBefore,
                    KeyShopCanonicalCodec.templateFingerprint(stack));
        }
    }

    @Test
    void raisingTheBudgetCeilingBreaksTheWholeClaim() {
        TestItemStack stack = new TestItemStack(
                Material.NETHERITE_PICKAXE,
                1,
                "budgeted-gear".getBytes(StandardCharsets.UTF_8));

        try (KeyShopProvenanceService service =
                     new KeyShopProvenanceService(secret((byte) 59))) {
            service.sign(stack, "mythic_pickaxe_prime", 0L, 3500);
            assertTrue(service.verify(stack, "mythic_pickaxe_prime"));

            // The ceiling is signed, so this is the attack that does not work.
            stack.data().set(
                    KeyShopProvenanceService.BLOCK_BUDGET_KEY,
                    PersistentDataType.INTEGER,
                    1_000_000);
            assertFalse(service.verify(stack, "mythic_pickaxe_prime"));
            assertTrue(service.blockBudget(stack).isEmpty());
            // An item whose claim no longer verifies is never destroyed either.
            assertFalse(service.spent(stack, Long.MAX_VALUE));
        }
    }

    @Test
    void aStrippedBudgetBreaksTheClaimRatherThanFreeingTheTool() {
        TestItemStack stack = new TestItemStack(
                Material.NETHERITE_PICKAXE,
                1,
                "budgeted-gear".getBytes(StandardCharsets.UTF_8));

        try (KeyShopProvenanceService service =
                     new KeyShopProvenanceService(secret((byte) 61))) {
            service.sign(stack, "mythic_pickaxe_prime", 0L, 3500);

            stack.data().remove(KeyShopProvenanceService.BLOCK_BUDGET_KEY);

            // Reads as "no budget", which must not also read as "still valid".
            assertFalse(service.verify(stack, "mythic_pickaxe_prime"));
        }
    }

    @Test
    void aBudgetTagOnAnUnsignedItemIsNeverActedOn() {
        /*
         * A player-crafted pickaxe carrying a used-up-looking budget must not
         * be destroyed. This deletes items, so it only ever fires on gear this
         * server provably issued.
         */
        TestItemStack forged = new TestItemStack(
                Material.NETHERITE_PICKAXE,
                1,
                "forged".getBytes(StandardCharsets.UTF_8));
        forged.data().set(
                KeyShopProvenanceService.BLOCK_BUDGET_KEY,
                PersistentDataType.INTEGER,
                10);
        forged.data().set(
                KeyShopProvenanceService.BLOCKS_USED_KEY,
                PersistentDataType.INTEGER,
                10);

        try (KeyShopProvenanceService service =
                     new KeyShopProvenanceService(secret((byte) 67))) {
            assertFalse(service.spent(forged, Long.MAX_VALUE));
            assertTrue(service.blockBudget(forged).isEmpty());
        }
    }

    @Test
    void aToolWithNoBudgetIsNeverChargedForABlock() {
        // recordBlockBroken runs on every block break on the server, so an
        // ordinary pickaxe must leave it immediately and write nothing.
        TestItemStack ordinary = new TestItemStack(
                Material.DIAMOND_PICKAXE,
                1,
                "ordinary".getBytes(StandardCharsets.UTF_8));

        try (KeyShopProvenanceService service =
                     new KeyShopProvenanceService(secret((byte) 71))) {
            assertEquals(0, service.recordBlockBroken(ordinary));
            assertEquals(0, service.blocksUsed(ordinary));
            assertFalse(ordinary.getPersistentDataContainer()
                    .has(KeyShopProvenanceService.BLOCKS_USED_KEY));
        }
    }

    @Test
    void bothLimitsTogetherEndOnWhicheverComesFirst() {
        TestItemStack stack = new TestItemStack(
                Material.NETHERITE_PICKAXE,
                1,
                "both-limits".getBytes(StandardCharsets.UTF_8));
        long expiry = 1_900_000_000_000L;

        try (KeyShopProvenanceService service =
                     new KeyShopProvenanceService(secret((byte) 73))) {
            service.sign(stack, "mythic_pickaxe_prime", expiry, 2);

            assertFalse(service.spent(stack, expiry - 1));
            // Time runs out first while blocks remain.
            assertTrue(service.spent(stack, expiry));

            service.recordBlockBroken(stack);
            service.recordBlockBroken(stack);
            // Blocks run out first while time remains.
            assertTrue(service.spent(stack, expiry - 1));
        }
    }

    @Test
    void editingOrStrippingTheExpiryBreaksTheWholeClaim() {
        TestItemStack stack = new TestItemStack(
                Material.NETHERITE_AXE,
                1,
                "timed-gear".getBytes(StandardCharsets.UTF_8));
        long expiry = 1_900_000_000_000L;

        try (KeyShopProvenanceService service =
                     new KeyShopProvenanceService(secret((byte) 43))) {
            service.sign(stack, "mythic_axe_prime", expiry);
            assertTrue(service.verify(stack));

            // Pushing the deadline out must not buy anyone more time.
            stack.data().set(
                    KeyShopProvenanceService.EXPIRES_AT_KEY,
                    PersistentDataType.LONG,
                    expiry + 86_400_000L);
            assertFalse(service.verify(stack));
            assertTrue(service.expiresAt(stack).isEmpty());

            // Nor may deleting the tag turn timed gear into permanent gear.
            stack.data().remove(KeyShopProvenanceService.EXPIRES_AT_KEY);
            assertFalse(service.verify(stack));
        }
    }

    @Test
    void anExpiryDoesNotChangeWhichTemplateAnItemFingerprintsTo() {
        // The expiry is per purchase; the shop template has none. If it leaked
        // into the fingerprint, a timed item would no longer match its own
        // catalogue entry and verifyCurrent would reject it.
        TestItemStack plain = new TestItemStack(
                Material.NETHERITE_AXE,
                1,
                "same".getBytes(StandardCharsets.UTF_8));
        TestItemStack timed = new TestItemStack(
                Material.NETHERITE_AXE,
                1,
                "same".getBytes(StandardCharsets.UTF_8));
        timed.data().set(
                KeyShopProvenanceService.EXPIRES_AT_KEY,
                PersistentDataType.LONG,
                1_900_000_000_000L);

        assertArrayEquals(
                KeyShopCanonicalCodec.templateFingerprint(plain),
                KeyShopCanonicalCodec.templateFingerprint(timed));
    }

    @Test
    void anUnsignedItemCannotTalkItsWayIntoBeingDestroyed() {
        /*
         * expired() answers a question that deletes a player's item, and it
         * short-circuits on the cheap unsigned tag before verifying, so the
         * fast path must not become a way in. A stack that merely carries a
         * lapsed-looking tag - forged outright, or copied off a real item onto
         * a different one - has to fail the signature and survive.
         */
        long lapsed = 1_800_000_000_000L;
        long now = lapsed + 86_400_000L;

        TestItemStack forged = new TestItemStack(
                Material.NETHERITE_AXE,
                1,
                "forged".getBytes(StandardCharsets.UTF_8));
        forged.data().set(
                KeyShopProvenanceService.EXPIRES_AT_KEY,
                PersistentDataType.LONG,
                lapsed);

        try (KeyShopProvenanceService service =
                     new KeyShopProvenanceService(secret((byte) 47))) {
            assertFalse(service.expired(forged, now));

            // A genuinely signed item with the same lapsed instant does expire,
            // so the check above is proving the signature and not just
            // rejecting everything.
            TestItemStack genuine = new TestItemStack(
                    Material.NETHERITE_AXE,
                    1,
                    "forged".getBytes(StandardCharsets.UTF_8));
            service.sign(genuine, "mythic_axe_prime", lapsed);
            assertTrue(service.expired(genuine, now));

            // Editing the deadline on that genuine item breaks the claim, so it
            // stops being recognised rather than being destroyed early.
            genuine.data().set(
                    KeyShopProvenanceService.EXPIRES_AT_KEY,
                    PersistentDataType.LONG,
                    lapsed - 1L);
            assertFalse(service.expired(genuine, now));
        }
    }

    @Test
    void gearThatNeverExpiresIsNeverDestroyed() {
        TestItemStack permanent = new TestItemStack(
                Material.NETHERITE_PICKAXE,
                1,
                "permanent".getBytes(StandardCharsets.UTF_8));

        try (KeyShopProvenanceService service =
                     new KeyShopProvenanceService(secret((byte) 53))) {
            service.sign(permanent, "netherite_shovel");

            assertTrue(service.verify(permanent));
            assertFalse(service.expired(permanent, Long.MAX_VALUE));
            assertTrue(service.expiresAt(permanent).isEmpty());
        }
    }

    private static byte[] secret(byte value) {
        byte[] secret = new byte[32];
        Arrays.fill(secret, value);
        return secret;
    }

    private static final class TestItemStack extends ItemStack {
        private Material type;
        private int amount;
        private int damage;
        private byte[] componentPayload;
        private final Map<NamespacedKey, Object> tags;
        private final Map<String, Object> additionalSerialization;
        private final PersistentDataContainer data;

        private TestItemStack(Material type, int amount, byte[] componentPayload) {
            this(
                    type,
                    amount,
                    0,
                    componentPayload,
                    new java.util.LinkedHashMap<>(),
                    new java.util.LinkedHashMap<>());
        }

        private TestItemStack(
                Material type,
                int amount,
                int damage,
                byte[] componentPayload,
                Map<NamespacedKey, Object> tags,
                Map<String, Object> additionalSerialization
        ) {
            super();
            this.type = type;
            this.amount = amount;
            this.damage = damage;
            this.componentPayload = componentPayload.clone();
            this.tags = copyTags(tags);
            this.additionalSerialization =
                    copyStringValues(additionalSerialization);
            this.data = statefulData(this.tags);
        }

        @Override
        public Material getType() {
            return type;
        }

        @Override
        public void setType(Material type) {
            this.type = type;
        }

        @Override
        public int getAmount() {
            return amount;
        }

        @Override
        public int getMaxStackSize() {
            return switch (type) {
                case NETHERITE_SWORD, DIAMOND_PICKAXE, NETHERITE_PICKAXE, NETHERITE_AXE -> 1;
                default -> 64;
            };
        }

        @Override
        public void setAmount(int amount) {
            this.amount = amount;
        }

        @Override
        public TestItemStack clone() {
            return new TestItemStack(
                    type,
                    amount,
                    damage,
                    componentPayload,
                    tags,
                    additionalSerialization);
        }

        @Override
        public PersistentDataContainer getPersistentDataContainer() {
            return data;
        }

        @Override
        public boolean editPersistentDataContainer(Consumer<PersistentDataContainer> consumer) {
            consumer.accept(data);
            return true;
        }

        @Override
        public ItemMeta getItemMeta() {
            Damageable meta = mock(Damageable.class);
            when(meta.hasDamage()).thenReturn(damage > 0);
            when(meta.getDamage()).thenAnswer(invocation -> damage);
            doAnswer(invocation -> {
                damage = invocation.getArgument(0, Integer.class);
                return null;
            }).when(meta).setDamage(anyInt());
            return meta;
        }

        @Override
        public boolean setItemMeta(ItemMeta itemMeta) {
            if (itemMeta instanceof Damageable damageable) {
                damage = damageable.getDamage();
            }
            return true;
        }

        @Override
        public byte[] serializeAsBytes() {
            try {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                try (DataOutputStream output = new DataOutputStream(bytes)) {
                    output.writeUTF(type.name());
                    output.writeInt(amount);
                    output.writeInt(damage);
                    output.writeInt(componentPayload.length);
                    output.write(componentPayload);
                    Map<String, Object> sorted = new TreeMap<>();
                    tags.forEach((key, value) -> sorted.put(key.toString(), value));
                    output.writeInt(sorted.size());
                    for (Map.Entry<String, Object> entry : sorted.entrySet()) {
                        output.writeUTF(entry.getKey());
                        writeValue(output, entry.getValue());
                    }
                }
                return bytes.toByteArray();
            } catch (IOException exception) {
                throw new IllegalStateException(exception);
            }
        }

        @Override
        public Map<String, Object> serialize() {
            Map<String, Object> root = new java.util.LinkedHashMap<>();
            root.put("type", type.name());
            root.put("amount", amount);
            root.put("damage", damage);
            root.put("components", componentPayload.clone());
            Map<String, Object> persistentData =
                    new java.util.LinkedHashMap<>();
            tags.forEach((key, value) ->
                    persistentData.put(key.toString(), copyValue(value)));
            root.put("persistent-data", persistentData);
            additionalSerialization.forEach(
                    (key, value) -> root.put(key, copyValue(value)));
            return root;
        }

        private PersistentDataContainer data() {
            return data;
        }

        private byte[] componentPayload() {
            return componentPayload.clone();
        }

        private void setComponentPayload(byte[] componentPayload) {
            this.componentPayload = componentPayload.clone();
        }

        private void setDamageForTest(int damage) {
            this.damage = damage;
        }

        private void putSerializedValue(String key, Object value) {
            additionalSerialization.put(key, copyValue(value));
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static PersistentDataContainer statefulData(Map<NamespacedKey, Object> values) {
        PersistentDataContainer data = mock(PersistentDataContainer.class);
        doAnswer(invocation -> {
            NamespacedKey key = invocation.getArgument(0);
            Object value = invocation.getArgument(2);
            values.put(key, copyValue(value));
            return null;
        }).when(data).set(any(NamespacedKey.class), any(PersistentDataType.class), any());
        doAnswer(invocation -> {
            values.remove(invocation.getArgument(0, NamespacedKey.class));
            return null;
        }).when(data).remove(any(NamespacedKey.class));
        when(data.has(any(NamespacedKey.class))).thenAnswer(
                invocation -> values.containsKey(invocation.getArgument(0, NamespacedKey.class)));
        when(data.has(any(NamespacedKey.class), any(PersistentDataType.class))).thenAnswer(
                invocation -> values.containsKey(invocation.getArgument(0, NamespacedKey.class)));
        when(data.get(any(NamespacedKey.class), any(PersistentDataType.class))).thenAnswer(
                invocation -> copyValue(values.get(
                        invocation.getArgument(0, NamespacedKey.class))));
        when(data.getKeys()).thenAnswer(invocation -> Set.copyOf(values.keySet()));
        when(data.isEmpty()).thenAnswer(invocation -> values.isEmpty());
        when(data.getSize()).thenAnswer(invocation -> values.size());
        return data;
    }

    private static Map<NamespacedKey, Object> copyTags(Map<NamespacedKey, Object> source) {
        Map<NamespacedKey, Object> copy = new java.util.LinkedHashMap<>();
        source.forEach((key, value) -> copy.put(key, copyValue(value)));
        return copy;
    }

    private static Map<String, Object> copyStringValues(Map<String, Object> source) {
        Map<String, Object> copy = new java.util.LinkedHashMap<>();
        source.forEach((key, value) -> copy.put(key, copyValue(value)));
        return copy;
    }

    private static Object copyValue(Object value) {
        return value instanceof byte[] bytes ? bytes.clone() : value;
    }

    private static void writeValue(DataOutputStream output, Object value) throws IOException {
        if (value instanceof Integer integer) {
            output.writeByte(1);
            output.writeInt(integer);
        } else if (value instanceof String string) {
            output.writeByte(2);
            output.writeUTF(string);
        } else if (value instanceof byte[] bytes) {
            output.writeByte(3);
            output.writeInt(bytes.length);
            output.write(bytes);
        } else if (value instanceof Byte byteValue) {
            output.writeByte(4);
            output.writeByte(byteValue);
        } else {
            throw new IllegalStateException("Unsupported test PDC value.");
        }
    }
}
