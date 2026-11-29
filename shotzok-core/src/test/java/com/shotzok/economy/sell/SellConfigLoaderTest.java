package com.shotzok.economy.sell;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.money.MoneyAmount;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Arrays;
import java.util.logging.Logger;
import org.bukkit.Material;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SellConfigLoaderTest {
    @TempDir
    Path temporaryDirectory;

    @BeforeAll
    static void installPaperRegistry() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void firstLoadGeneratesACompleteDeterministicCatalogueFromThePackagedTemplate() throws Exception {
        SellConfigLoader loader = new SellConfigLoader(plugin(temporaryDirectory));

        SellConfig config = loader.load();

        List<Material> required = SellConfigLoader.itemMaterials();
        assertTrue(required.stream().noneMatch(Material::isLegacy));
        assertEquals(
                Arrays.stream(Material.values())
                        .filter(material -> !material.isLegacy())
                        .filter(Material::isItem)
                        .filter(material -> material != Material.AIR)
                        .count(),
                required.size());
        assertEquals(required.size(), config.prices().unitPrices().size());
        assertTrue(config.prices().unitPrices().keySet().containsAll(required));
        assertEquals(MoneyAmount.parse("3.00"), config.prices().unitPrice(Material.SEA_PICKLE));
        assertEquals(MoneyAmount.parse("9.00"), config.prices().unitPrice(Material.BAMBOO));
        assertEquals(MoneyAmount.parse("10000.00"), config.prices().unitPrice(Material.ELYTRA));
        assertEquals(MoneyAmount.parse("250000.00"), config.prices().unitPrice(Material.DRAGON_EGG));
        assertEquals(MoneyAmount.parse("35.00"), config.prices().unitPrice(Material.STRIPPED_OAK_LOG));
        assertEquals(MoneyAmount.parse("40.00"), config.prices().unitPrice(Material.STRIPPED_CHERRY_LOG));
        assertEquals(MoneyAmount.parse("2.00"), config.prices().unitPrice(Material.ACACIA_BOAT));
        assertTrue(config.prices().fingerprint().matches("[0-9a-f]{64}"));
        assertEquals(
                SellMessageDelivery.ACTION_BAR,
                config.successMessage().delivery());
        assertEquals("&8ᴘʟᴀᴄᴇ ɪᴛᴇᴍꜱ ʜᴇʀᴇ ᴛᴏ ꜱᴇʟʟ", config.title());
        assertEquals("&a+%total%", config.successMessage().text());
        assertEquals(
                config.prices().fingerprint(),
                loader.load().prices().fingerprint());

        String generated = Files.readString(loader.file(), StandardCharsets.UTF_8);
        List<String> generatedMaterialNames = generated.lines()
                .filter(line -> line.matches(
                        "  [A-Z0-9_]+: \"[0-9]+(?:\\.[0-9]{1,2})?\""))
                .map(line -> line.substring(2, line.indexOf(':')))
                .toList();
        // Every item this server has, plus every 26.x item (some may belong
        // to a newer release than this API), once each and alphabetically.
        java.util.TreeSet<String> expectedMaterialNames = new java.util.TreeSet<>(Minecraft26Items.ADDED);
        required.forEach(material -> expectedMaterialNames.add(material.name()));
        assertEquals(List.copyOf(expectedMaterialNames), generatedMaterialNames);
    }

    @Test
    void catalogueGenerationAcceptsLfCrlfAndNoFinalNewlineTemplates()
            throws Exception {
        String packaged;
        try (InputStream input = packagedTemplate()) {
            packaged = new String(
                    input.readAllBytes(),
                    StandardCharsets.UTF_8)
                    .replace("\r\n", "\n")
                    .replace('\r', '\n');
        }
        List<String> variants = List.of(
                packaged,
                packaged.replace("\n", "\r\n"),
                packaged.replaceFirst("\\n+\\z", ""));
        for (int index = 0; index < variants.size(); index++) {
            Path dataFolder = Files.createDirectory(
                    temporaryDirectory.resolve("line-ending-" + index));
            String template = variants.get(index);
            ShotzokCorePlugin plugin = plugin(dataFolder);
            when(plugin.getResource(SellConfigLoader.RESOURCE_NAME))
                    .thenAnswer(ignored -> new ByteArrayInputStream(
                            template.getBytes(StandardCharsets.UTF_8)));

            SellConfig loaded = new SellConfigLoader(plugin).load();

            assertEquals(
                    SellConfigLoader.itemMaterials().size(),
                    loaded.prices().unitPrices().size());
        }
    }

    @Test
    void malformedPackagedSeedIsRejectedWithoutCreatingAnOwnerCatalogue()
            throws Exception {
        String packaged;
        try (InputStream input = packagedTemplate()) {
            packaged = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        ShotzokCorePlugin plugin = plugin(temporaryDirectory);
        when(plugin.getResource(SellConfigLoader.RESOURCE_NAME))
                .thenAnswer(ignored -> new ByteArrayInputStream(packaged
                        .replace("  SEA_PICKLE: \"3.00\"", "  SEA_PICKLE: 3.00")
                        .getBytes(StandardCharsets.UTF_8)));
        SellConfigLoader loader = new SellConfigLoader(plugin);

        IOException failure = assertThrows(IOException.class, loader::load);

        assertTrue(failure.getMessage().contains(
                "Invalid packaged sell.yml default price entry"));
        assertFalse(Files.exists(loader.file()));
    }

    @Test
    void existingOwnerCatalogueIsNotRewrittenFromChangedPackagedDefaults()
            throws Exception {
        SellConfigLoader initial = generatedLoader();
        String ownerPrice = Files.readString(initial.file(), StandardCharsets.UTF_8)
                .replace("  SEA_PICKLE: \"3.00\"", "  SEA_PICKLE: \"7.00\"");
        Files.writeString(initial.file(), ownerPrice, StandardCharsets.UTF_8);
        byte[] before = Files.readAllBytes(initial.file());

        ShotzokCorePlugin changedPlugin = plugin(temporaryDirectory);
        when(changedPlugin.getResource(SellConfigLoader.RESOURCE_NAME))
                .thenAnswer(ignored -> {
                    try (InputStream input = packagedTemplate()) {
                        String changed = new String(input.readAllBytes(), StandardCharsets.UTF_8)
                                .replace("  SEA_PICKLE: \"3.00\"", "  SEA_PICKLE: \"999.00\"");
                        return new ByteArrayInputStream(changed.getBytes(StandardCharsets.UTF_8));
                    }
                });

        SellConfig loaded = new SellConfigLoader(changedPlugin).load();

        assertEquals(MoneyAmount.parse("7.00"), loaded.prices().unitPrice(Material.SEA_PICKLE));
        assertArrayEquals(before, Files.readAllBytes(initial.file()));
    }

    @Test
    void versionOneAddsDirectionalHistorySoundsOnceAndPreservesOwnerText()
            throws Exception {
        SellConfigLoader loader = generatedLoader();
        String old = Files.readString(loader.file(), StandardCharsets.UTF_8)
                .replace("config-version: " + SellConfigLoader.LATEST_CONFIG_VERSION + "\n", "")
                .replace("  SEA_PICKLE: \"3.00\"", "  SEA_PICKLE: \"7.00\"")
                .replace("# SOUNDS", "# Owner comment stays\n# SOUNDS");
        old = removeSound(old, "history-page-next");
        old = removeSound(old, "history-page-previous");
        Files.writeString(loader.file(), old, StandardCharsets.UTF_8);

        SellConfig migrated = loader.load();

        String migratedRaw = Files.readString(loader.file(), StandardCharsets.UTF_8);
        assertTrue(migratedRaw.contains("config-version: " + SellConfigLoader.LATEST_CONFIG_VERSION));
        assertTrue(migratedRaw.contains("  history-page-next:"));
        assertTrue(migratedRaw.contains("  history-page-previous:"));
        assertTrue(migratedRaw.contains("# Owner comment stays"));
        assertTrue(migratedRaw.contains("  SEA_PICKLE: \"7.00\""));
        assertEquals(MoneyAmount.parse("7.00"),
                migrated.prices().unitPrice(Material.SEA_PICKLE));
        try (var backups = Files.list(temporaryDirectory
                .resolve("backups").resolve("configs"))) {
            assertTrue(backups.findAny().isPresent());
        }

        byte[] once = Files.readAllBytes(loader.file());
        loader.load();
        assertArrayEquals(once, Files.readAllBytes(loader.file()));

        String ownerDeleted = removeSound(
                Files.readString(loader.file(), StandardCharsets.UTF_8),
                "history-page-next");
        Files.writeString(loader.file(), ownerDeleted, StandardCharsets.UTF_8);
        byte[] deleted = Files.readAllBytes(loader.file());
        loader.load();
        assertArrayEquals(deleted, Files.readAllBytes(loader.file()));
    }

    @Test
    void malformedYamlAndMalformedPriceSyntaxAreRejected() throws Exception {
        SellConfigLoader loader = generatedLoader();
        String valid = Files.readString(loader.file(), StandardCharsets.UTF_8);

        Files.writeString(
                loader.file(),
                valid.replace("enabled: true", "enabled: ["),
                StandardCharsets.UTF_8);
        IOException malformedYaml = assertThrows(IOException.class, loader::load);
        assertTrue(malformedYaml.getMessage().contains("malformed"));

        Files.writeString(loader.file(), valid, StandardCharsets.UTF_8);
        String material = firstMaterialName();
        Files.writeString(
                loader.file(),
                valid.replace(priceLine(material), "  " + material + ": 0.01"),
                StandardCharsets.UTF_8);
        IOException malformedPrice = assertThrows(IOException.class, loader::load);
        assertTrue(malformedPrice.getMessage().contains("Invalid sell.yml price entry for " + material));
    }

    @Test
    void versionTwoAddsMinecraft26ItemsWithBundledPricesAndKeepsOwnerPrices() throws Exception {
        SellConfigLoader loader = generatedLoader();
        String old = versionTwoWithoutMinecraft26Items(Files.readString(loader.file(), StandardCharsets.UTF_8))
                .replace("  SEA_PICKLE: \"3.00\"", "  SEA_PICKLE: \"7.00\"");
        assertFalse(old.contains("  POPLAR_LOG:"));
        Files.writeString(loader.file(), old, StandardCharsets.UTF_8);

        SellConfig migrated = loader.load();

        String migratedRaw = Files.readString(loader.file(), StandardCharsets.UTF_8);
        assertTrue(migratedRaw.contains("config-version: " + SellConfigLoader.LATEST_CONFIG_VERSION));
        assertTrue(migratedRaw.contains(priceLine("POPLAR_LOG")));
        assertTrue(migratedRaw.contains(priceLine("CINNABAR_BRICKS")));
        assertEquals(MoneyAmount.parse("7.00"), migrated.prices().unitPrice(Material.SEA_PICKLE));
        // GOLDEN_DANDELION is the one 26.x item every supported release has;
        // POPLAR_LOG and CINNABAR_BRICKS are written even where this API
        // does not have them yet, so a later server update finds them.
        assertEquals(MoneyAmount.parse("0.25"), migrated.prices().unitPrice(Material.GOLDEN_DANDELION));
        try (var backups = Files.list(temporaryDirectory.resolve("backups").resolve("configs"))) {
            assertTrue(backups.findAny().isPresent());
        }
    }

    @Test
    void freshCatalogueKeepsBundledPricesForEveryMinecraft26Item() throws Exception {
        SellConfigLoader loader = generatedLoader();
        String generated = Files.readString(loader.file(), StandardCharsets.UTF_8);

        for (String item : Minecraft26Items.ADDED) {
            assertTrue(generated.contains(priceLine(item) + "\n"), item);
        }
        // The file loads on this API whether or not it has every 26.x item.
        assertEquals(SellConfigLoader.itemMaterials().size(), loader.load().prices().unitPrices().size());
    }

    @Test
    void versionTwoMigrationNeverRestoresAnOlderItemTheOwnerRemoved() throws Exception {
        SellConfigLoader loader = generatedLoader();
        String old = versionTwoWithoutMinecraft26Items(Files.readString(loader.file(), StandardCharsets.UTF_8))
                .replace(priceLine("ACACIA_BOAT") + "\n", "");
        Files.writeString(loader.file(), old, StandardCharsets.UTF_8);
        byte[] before = Files.readAllBytes(loader.file());

        IOException failure = assertThrows(IOException.class, loader::load);

        assertTrue(failure.getMessage().contains("ACACIA_BOAT"), failure.getMessage());
        assertArrayEquals(before, Files.readAllBytes(loader.file()));
    }

    @Test
    void missingPricesMappingAndMissingMaterialAreRejected() throws Exception {
        SellConfigLoader loader = generatedLoader();
        String valid = Files.readString(loader.file(), StandardCharsets.UTF_8);

        Files.writeString(
                loader.file(),
                valid.replace("prices:\n", "catalogue:\n"),
                StandardCharsets.UTF_8);
        IOException missingMapping = assertThrows(IOException.class, loader::load);
        assertTrue(missingMapping.getMessage().contains("Missing sell.yml prices mapping"));

        String material = firstMaterialName();
        Files.writeString(
                loader.file(),
                valid.replace(priceLine(material) + "\n", ""),
                StandardCharsets.UTF_8);
        IOException missingMaterial = assertThrows(IOException.class, loader::load);
        assertTrue(missingMaterial.getMessage().contains("required material prices"));
        assertTrue(missingMaterial.getMessage().contains("Owner-removed entries are not restored"));
    }

    @Test
    void priceBeyondMoneyHardMaximumIsRejected() throws Exception {
        SellConfigLoader loader = generatedLoader();
        String valid = Files.readString(loader.file(), StandardCharsets.UTF_8);
        String material = firstMaterialName();
        Files.writeString(
                loader.file(),
                valid.replace(priceLine(material), "  " + material + ": \"90000000000000.01\""),
                StandardCharsets.UTF_8);

        IOException failure = assertThrows(IOException.class, loader::load);

        assertTrue(failure.getMessage().contains("Invalid sell.yml price for " + material));
        assertTrue(failure.getCause() instanceof IllegalArgumentException);
    }

    @Test
    void ownerRemovedEntryIsNeitherRestoredNorOtherwiseRewritten() throws Exception {
        SellConfigLoader loader = generatedLoader();
        String material = firstMaterialName();
        String ownerManaged = Files.readString(loader.file(), StandardCharsets.UTF_8)
                .replace(priceLine(material) + "\n", "");
        Files.writeString(loader.file(), ownerManaged, StandardCharsets.UTF_8);
        byte[] before = Files.readAllBytes(loader.file());

        IOException failure = assertThrows(IOException.class, loader::load);

        assertTrue(failure.getMessage().contains("Owner-removed entries are not restored"));
        assertArrayEquals(before, Files.readAllBytes(loader.file()));
        assertFalse(Files.readString(loader.file(), StandardCharsets.UTF_8)
                .contains(priceLine(material)));
    }

    @Test
    void messageDeliverySupportsAllModesAndLegacyStrings() throws Exception {
        SellConfigLoader loader = generatedLoader();
        String valid = Files.readString(loader.file(), StandardCharsets.UTF_8);
        String successBlock = """
          success:
            text: "&a+%total%"
            delivery: ACTION_BAR
        """;

        Files.writeString(
                loader.file(),
                valid.replace(successBlock, """
                  success:
                    text: "&a+%total%"
                    delivery: CHAT
                """),
                StandardCharsets.UTF_8);
        assertEquals(SellMessageDelivery.CHAT, loader.load().successMessage().delivery());

        Files.writeString(
                loader.file(),
                valid.replace(successBlock, """
                  success:
                    text: "&a+%total%"
                    delivery: DISABLED
                """),
                StandardCharsets.UTF_8);
        assertEquals(SellMessageDelivery.DISABLED, loader.load().successMessage().delivery());

        Files.writeString(
                loader.file(),
                valid.replace(successBlock,
                        "  success: \"<green>Legacy %total%\"\n"),
                StandardCharsets.UTF_8);
        SellMessage legacy = loader.load().successMessage();
        assertEquals("<green>Legacy %total%", legacy.text());
        assertEquals(SellMessageDelivery.ACTION_BAR, legacy.delivery());
    }

    @Test
    void missingDeliveryUsesLegacyFallbackButMalformedAndUnknownFailClosed() throws Exception {
        SellConfigLoader loader = generatedLoader();
        String valid = Files.readString(loader.file(), StandardCharsets.UTF_8);
        String delivery = "    delivery: ACTION_BAR\n";

        Files.writeString(
                loader.file(),
                valid.replaceFirst(
                        java.util.regex.Pattern.quote(delivery),
                        ""),
                StandardCharsets.UTF_8);
        assertEquals(
                SellMessageDelivery.ACTION_BAR,
                loader.load().playerOnlyMessage().delivery());

        Files.writeString(
                loader.file(),
                valid.replaceFirst(
                        java.util.regex.Pattern.quote(delivery),
                        "    delivery: 42\n"),
                StandardCharsets.UTF_8);
        assertThrows(IOException.class, loader::load);

        Files.writeString(
                loader.file(),
                valid.replaceFirst(
                        java.util.regex.Pattern.quote(delivery),
                        "    delivery: LOUD\n"),
                StandardCharsets.UTF_8);
        assertThrows(IOException.class, loader::load);
    }

    private SellConfigLoader generatedLoader() throws Exception {
        SellConfigLoader loader = new SellConfigLoader(plugin(temporaryDirectory));
        loader.load();
        return loader;
    }

    private ShotzokCorePlugin plugin(Path dataFolder) {
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        when(plugin.getDataFolder()).thenReturn(dataFolder.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(plugin.getResource(SellConfigLoader.RESOURCE_NAME))
                .thenAnswer(ignored -> packagedTemplate());
        return plugin;
    }

    private InputStream packagedTemplate() throws IOException {
        InputStream resource = SellConfigLoaderTest.class
                .getClassLoader()
                .getResourceAsStream(SellConfigLoader.RESOURCE_NAME);
        if (resource == null) {
            throw new IOException("Packaged sell.yml test resource is missing.");
        }
        return resource;
    }

    private String firstMaterialName() {
        return SellConfigLoader.itemMaterials().stream()
                .map(Material::name)
                .min(Comparator.naturalOrder())
                .orElseThrow();
    }

    /** The material's price line exactly as the bundled sell.yml ships it. */
    private String priceLine(String material) throws IOException {
        String template;
        try (InputStream input = packagedTemplate()) {
            template = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        java.util.regex.Matcher line = java.util.regex.Pattern.compile(
                "(?m)^  " + java.util.regex.Pattern.quote(material) + ": \"[0-9.]+\"$").matcher(template);
        assertTrue(line.find(), material + " has no bundled price");
        return line.group();
    }

    /** A pre-26.x sell.yml: version 2 and none of the items Minecraft 26.x added. */
    private String versionTwoWithoutMinecraft26Items(String current) {
        String old = current.replace(
                "config-version: " + SellConfigLoader.LATEST_CONFIG_VERSION + "\n", "config-version: 2\n");
        for (String name : Minecraft26Items.ADDED) {
            old = old.replaceFirst("(?m)^  " + name + ": \"[0-9.]+\"\\R", "");
        }
        return old;
    }

    private static String removeSound(String raw, String event) {
        return raw.replaceFirst(
                "(?m)^  " + java.util.regex.Pattern.quote(event)
                        + ":\\R(?:    .*\\R){4}",
                "");
    }
}
