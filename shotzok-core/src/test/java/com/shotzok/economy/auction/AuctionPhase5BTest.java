package com.shotzok.economy.auction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.ShulkerBox;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class AuctionPhase5BTest {
    private static final Map<String, String> ALIASES = Map.of(
            "effi", "enchantment:minecraft:efficiency",
            "unbreak", "enchantment:minecraft:unbreaking",
            "mend", "enchantment:minecraft:mending",
            "prot", "enchantment:minecraft:protection",
            "pearls", "material:minecraft:ender_pearl",
            "helmet", "category:helmet",
            "pickaxe", "category:pickaxe",
            "stone", "material:minecraft:stone",
            "stack", "quantity:64");

    @BeforeAll
    static void bootstrap() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void shippedBrowseLayoutMatchesTheReviewedProductionAuthority() {
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(
                new InputStreamReader(
                        getClass().getClassLoader().getResourceAsStream("auction-house.yml"),
                        StandardCharsets.UTF_8));

        assertTrue(yaml.getBoolean("enabled"));
        assertEquals(47, yaml.getInt("browse.slots.search"));
        assertEquals(48, yaml.getInt("browse.slots.filter"));
        assertEquals(45, yaml.getInt("browse.slots.previous"));
        assertEquals(49, yaml.getInt("browse.slots.refresh"));
        assertEquals(53, yaml.getInt("browse.slots.next"));
        assertEquals(50, yaml.getInt("browse.slots.yours"));
        assertEquals(51, yaml.getInt("browse.slots.sell"));
        assertEquals(14, yaml.getInt("config-version"));
        assertFalse(yaml.contains("yours.slots.back"));
        assertFalse(yaml.contains("yours.items.back"));
        assertEquals(47, yaml.getInt("yours.slots.filter"));
        assertEquals(45, yaml.getInt("yours.slots.previous"));
        assertEquals(49, yaml.getInt("yours.slots.refresh"));
        assertEquals(53, yaml.getInt("yours.slots.next"));
        assertTrue(yaml.contains("yours.slots.active"));
        assertTrue(yaml.contains("yours.slots.sold"));
        assertTrue(yaml.contains("yours.slots.claimable"));
        assertTrue(yaml.getStringList("yours.items.filter.lore")
                .stream().anyMatch(line -> line.contains("%active%")));
        assertTrue(yaml.getStringList("yours.items.filter.lore")
                .stream().anyMatch(line -> line.contains("%history%")));
        assertTrue(yaml.getStringList("yours.items.filter.lore")
                .stream().anyMatch(line -> line.contains("%claimable%")));
        assertEquals(6, yaml.getInt("limits.maximum-active-listings"));
        assertEquals(
                "shotzokcore.auction.limit.rank",
                yaml.getString("limits.permission-overrides.rank.permission"));
        assertEquals(
                15,
                yaml.getInt(
                        "limits.permission-overrides.rank.maximum-active-listings"));
        assertEquals("None", yaml.getString("browse.search-none"));
        assertTrue(yaml.getStringList("browse.items.search.lore")
                .stream().anyMatch(line -> line.contains("%query%")));
        assertTrue(yaml.getStringList("browse.items.search.lore")
                .stream().anyMatch(line -> line.contains("%query-clear%")));
        assertEquals(
                "&8ᴀᴜᴄᴛɪᴏɴ ʜᴏᴜꜱᴇ [%page%/%pages%]",
                yaml.getString("browse.title"));
        assertEquals(31, yaml.getInt("shulker-preview.back-slot"));
        assertFalse(yaml.getBoolean("browse.items.filler.enabled"));
        assertFalse(yaml.getString("browse.items.filler.name").isBlank());
        assertFalse(yaml.getBoolean("yours.items.filler.enabled"));
        assertFalse(yaml.getString("yours.items.filler.name").isBlank());
        assertFalse(yaml.getBoolean("shulker-preview.filler.enabled"));
        assertFalse(yaml.getString("shulker-preview.filler.name").isBlank());
        assertEquals("DIALOG", yaml.getString("search-input.modern-java"));
        assertEquals("FORM", yaml.getString("search-input.bedrock"));
        assertEquals("SIGN", yaml.getString("search-input.legacy-java"));
        assertEquals("ANVIL", yaml.getString("search-input.fallback"));
        assertFalse(yaml.getBoolean("sounds.open.enabled"));
        for (String cue : List.of(
                "open", "navigate", "search", "confirm",
                "cancel", "success", "failure")) {
            String root = "sounds." + cue;
            assertTrue(yaml.isBoolean(root + ".enabled"));
            assertFalse(yaml.getString(root + ".sound").isBlank());
            assertTrue(yaml.get(root + ".volume") instanceof Number);
            assertTrue(yaml.get(root + ".pitch") instanceof Number);
        }
        assertEquals(
                "&fPrice: &#80FF00%price%",
                yaml.getString("browse.listing-display.lines.price"));
        assertEquals(
                " ",
                yaml.getString("browse.listing-display.lines.worth"));
        assertFalse(yaml.contains("tax"));
        assertFalse(yaml.contains("listing-fee"));

        YamlConfiguration paperPlugin = YamlConfiguration.loadConfiguration(
                new InputStreamReader(
                        getClass().getClassLoader().getResourceAsStream(
                                "paper-plugin.yml"),
                        StandardCharsets.UTF_8));
        assertTrue(paperPlugin.contains(
                "permissions.shotzokcore.auction.limit.rank"));
        assertFalse(paperPlugin.getBoolean(
                "permissions.shotzokcore.auction.limit.rank.default"));
    }

    @Test
    void requiredAdvancedSearchExamplesUseDeterministicAndSemantics() {
        AuctionSearchParser parser = new AuctionSearchParser(64, 8, ALIASES);
        AuctionIndexedListing tool = indexed(
                "minecraft:diamond_pickaxe",
                Set.of("diamond", "pickaxe"),
                Set.of("pickaxe"),
                Map.of("minecraft:efficiency", 5));
        AuctionIndexedListing helmet = indexed(
                "minecraft:diamond_helmet",
                Set.of("diamond", "helmet"),
                Set.of("helmet"),
                Map.of("minecraft:protection", 4));
        AuctionIndexedListing pearls = indexed(
                "minecraft:ender_pearl",
                Set.of("ender", "pearl"),
                Set.of(),
                Map.of());

        assertTrue(parser.parse("effi 5").matches(tool));
        assertTrue(parser.parse("effi").matches(tool));
        assertFalse(parser.parse("effi 5").matches(helmet));
        assertFalse(parser.parse("effi").matches(helmet));
        assertTrue(parser.parse("pearls").matches(pearls));
        assertTrue(parser.parse("prot 4 helmet").matches(helmet));
        assertFalse(parser.parse("prot 4 helmet").matches(tool));
        assertThrows(IllegalArgumentException.class, () -> parser.parse("prot 0"));
        assertThrows(IllegalArgumentException.class, () -> parser.parse("prot 999"));
        assertThrows(IllegalArgumentException.class, () -> parser.parse("x".repeat(65)));
        assertThrows(IllegalArgumentException.class, () -> parser.parse("bad.*"));
    }

    @Test
    void quantityAndCommaSeparatedEnchantmentsUseExactAndSemantics() {
        AuctionSearchParser parser = new AuctionSearchParser(64, 8, ALIASES);
        AuctionIndexedListing stack = indexed(
                "minecraft:stone", 64, Set.of("stone"), Set.of(), Map.of());
        AuctionIndexedListing halfStack = indexed(
                "minecraft:stone", 32, Set.of("stone"), Set.of(), Map.of());
        AuctionIndexedListing maxedPickaxe = indexed(
                "minecraft:diamond_pickaxe",
                1,
                Set.of("diamond", "pickaxe"),
                Set.of("pickaxe"),
                Map.of(
                        "minecraft:efficiency", 5,
                        "minecraft:unbreaking", 3,
                        "minecraft:mending", 1));
        AuctionIndexedListing missingMending = indexed(
                "minecraft:diamond_pickaxe",
                1,
                Set.of("diamond", "pickaxe"),
                Set.of("pickaxe"),
                Map.of("minecraft:efficiency", 5, "minecraft:unbreaking", 3));
        AuctionIndexedItem partialPickaxe = new AuctionIndexedItem(
                "minecraft:diamond_pickaxe",
                1,
                Set.of("diamond", "pickaxe"),
                Set.of("pickaxe"),
                Map.of("minecraft:efficiency", 5, "minecraft:unbreaking", 3));
        AuctionIndexedItem mendingBook = new AuctionIndexedItem(
                "minecraft:enchanted_book",
                1,
                Set.of("enchanted", "book"),
                Set.of(),
                Map.of("minecraft:mending", 1));
        AuctionIndexedListing splitAcrossShulkerItems = indexed(
                "minecraft:shulker_box",
                1,
                Set.of("shulker", "box"),
                Set.of("shulker_box"),
                Map.of(),
                List.of(partialPickaxe, mendingBook));

        assertTrue(parser.parse("stone 64").matches(stack));
        assertTrue(parser.parse("stone stack").matches(stack));
        assertFalse(parser.parse("stone 64").matches(halfStack));
        assertTrue(parser.parse("stone 32").matches(halfStack));
        assertTrue(parser.parse("effi 5, unbreak 3, mend pickaxe")
                .matches(maxedPickaxe));
        assertFalse(parser.parse("effi 5, unbreak 3, mend pickaxe")
                .matches(missingMending));
        assertFalse(parser.parse("effi 5, unbreak 3, mend pickaxe")
                .matches(splitAcrossShulkerItems));
        assertThrows(IllegalArgumentException.class, () -> parser.parse("stone 0"));
        assertThrows(IllegalArgumentException.class, () -> parser.parse(",,,"));
    }

    @Test
    void shulkerContentsAreClonedPaddedAndReadOnlyForPreviewAndIndexing() {
        ItemStack shulkerItem = mock(ItemStack.class);
        BlockStateMeta meta = mock(BlockStateMeta.class);
        ShulkerBox shulker = mock(ShulkerBox.class);
        Inventory stored = mock(Inventory.class);
        ItemStack original = mock(ItemStack.class);
        ItemStack clone = mock(ItemStack.class);
        when(shulkerItem.getItemMeta()).thenReturn(meta);
        when(meta.getBlockState()).thenReturn(shulker);
        when(shulker.getInventory()).thenReturn(stored);
        when(stored.getContents()).thenReturn(new ItemStack[] {original});
        when(original.clone()).thenReturn(clone);

        List<ItemStack> contents = AuctionShulkerContents.read(shulkerItem).orElseThrow();

        assertEquals(27, contents.size());
        assertEquals(clone, contents.getFirst());
        assertNull(contents.get(1));
        assertThrows(UnsupportedOperationException.class, () -> contents.set(0, original));
        verify(original).clone();
    }

    @Test
    void indexMapperIncludesStoredBookEnchantsInsideShulkers() {
        ItemStack outer = mock(ItemStack.class);
        BlockStateMeta outerMeta = mock(BlockStateMeta.class);
        ShulkerBox shulker = mock(ShulkerBox.class);
        Inventory stored = mock(Inventory.class);
        ItemStack originalBook = mock(ItemStack.class);
        ItemStack book = mock(ItemStack.class);
        EnchantmentStorageMeta bookMeta = mock(EnchantmentStorageMeta.class);
        Enchantment protection = mock(Enchantment.class);
        AuctionListingSnapshot listing = mock(AuctionListingSnapshot.class);
        UUID listingId = UUID.randomUUID();
        UUID sellerId = UUID.randomUUID();

        when(outer.getType()).thenReturn(Material.PURPLE_SHULKER_BOX);
        when(outer.getAmount()).thenReturn(1);
        when(outer.getEnchantments()).thenReturn(Map.of());
        when(outer.getItemMeta()).thenReturn(outerMeta);
        when(outerMeta.getBlockState()).thenReturn(shulker);
        when(shulker.getInventory()).thenReturn(stored);
        when(stored.getContents()).thenReturn(new ItemStack[] {originalBook});
        when(originalBook.clone()).thenReturn(book);
        when(book.getType()).thenReturn(Material.ENCHANTED_BOOK);
        when(book.getAmount()).thenReturn(1);
        when(book.getEnchantments()).thenReturn(Map.of());
        when(book.getItemMeta()).thenReturn(bookMeta);
        when(protection.getKey()).thenReturn(new NamespacedKey("minecraft", "protection"));
        when(bookMeta.getStoredEnchants()).thenReturn(Map.of(protection, 4));
        when(listing.listingId()).thenReturn(listingId);
        when(listing.revision()).thenReturn(1);
        when(listing.sellerId()).thenReturn(sellerId);
        when(listing.price()).thenReturn(MoneyAmount.ofCents(100));
        when(listing.sequence()).thenReturn(1L);
        when(listing.createdAt()).thenReturn(Instant.EPOCH.plusMillis(1));

        AuctionIndexedListing indexed = AuctionIndexMapper.map(listing, outer);

        assertEquals(1, indexed.containedItems().size());
        assertEquals(
                4,
                indexed.containedItems().getFirst().enchantments()
                        .get("minecraft:protection"));
    }

    @Test
    void shippedAliasCatalogCoversEnchantmentsCategoriesAndSmpVocabulary() {
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(
                new InputStreamReader(
                        getClass().getClassLoader().getResourceAsStream("auction-house.yml"),
                        StandardCharsets.UTF_8));
        Map<String, String> aliases = new LinkedHashMap<>();
        for (String key : yaml.getConfigurationSection("search.aliases").getKeys(false)) {
            aliases.put(key, yaml.getString("search.aliases." + key));
        }
        AuctionSearchParser parser = new AuctionSearchParser(64, 8, aliases);
        AuctionIndexedListing sword = indexed(
                "minecraft:netherite_sword",
                Set.of("netherite", "sword"),
                Set.of("sword"),
                Map.of("minecraft:sharpness", 5, "minecraft:mending", 1));
        AuctionIndexedListing crossbow = indexed(
                "minecraft:crossbow",
                Set.of("crossbow"),
                Set.of("crossbow"),
                Map.of("minecraft:quick_charge", 3));
        AuctionIndexedListing blastProtectionHelmet = indexed(
                "minecraft:diamond_helmet",
                Set.of("diamond", "helmet"),
                Set.of("helmet"),
                Map.of("minecraft:blast_protection", 4));
        AuctionIndexedListing gapple = indexed(
                "minecraft:enchanted_golden_apple",
                Set.of("enchanted", "golden", "apple"),
                Set.of(),
                Map.of());
        AuctionIndexedItem protectionBook = new AuctionIndexedItem(
                "minecraft:enchanted_book",
                1,
                Set.of("enchanted", "book"),
                Set.of(),
                Map.of("minecraft:protection", 4));
        AuctionIndexedListing shulker = indexed(
                "minecraft:purple_shulker_box",
                1,
                Set.of("purple", "shulker", "box"),
                Set.of("shulker_box"),
                Map.of(),
                List.of(protectionBook));

        assertTrue(aliases.size() >= 150);
        assertTrue(parser.parse("sharp 5 swords").matches(sword));
        assertTrue(parser.parse("mending").matches(sword));
        assertTrue(parser.parse("mend 1 netherite sword").matches(sword));
        assertTrue(parser.parse("blastprot").matches(blastProtectionHelmet));
        assertTrue(parser.parse("blastprot 4").matches(blastProtectionHelmet));
        assertFalse(parser.parse("blastprot 1").matches(blastProtectionHelmet));
        assertTrue(parser.parse("qc 3 crossbows").matches(crossbow));
        assertTrue(parser.parse("egapple").matches(gapple));
        assertTrue(parser.parse("prot 4 shulkers").matches(shulker));
        assertFalse(parser.parse("prot 3 shulkers").matches(shulker));
        assertFalse(parser.parse("sharp 4 swords").matches(sword));
    }

    @Test
    void indexSortsStablyAndReplaceDropsStaleRows() {
        AuctionSearchIndex index = new AuctionSearchIndex(45);
        AuctionIndexedListing cheap = indexed(
                "minecraft:ender_pearl", Set.of("pearl"), Set.of(), Map.of(), 100, 1);
        AuctionIndexedListing expensive = indexed(
                "minecraft:ender_pearl", Set.of("pearl"), Set.of(), Map.of(), 900, 2);
        index.replace(List.of(expensive, cheap));
        AuctionSearchQuery all = new AuctionSearchQuery("", List.of());

        assertEquals(cheap.listingId(),
                index.query(all, AuctionListingSort.LOWEST_PRICE).getFirst().listingId());
        assertEquals(expensive.listingId(),
                index.query(all, AuctionListingSort.HIGHEST_PRICE).getFirst().listingId());
        index.remove(cheap.listingId());
        assertEquals(1, index.size());
        index.replace(List.of());
        assertEquals(0, index.size());
    }

    @Test
    void listingPresentationPreservesLoreAndAppendsApprovedFourLinesToClone() {
        ItemStack source = mock(ItemStack.class);
        ItemStack shown = mock(ItemStack.class);
        ItemMeta shownMeta = mock(ItemMeta.class);
        PersistentDataContainer data = mock(PersistentDataContainer.class);
        when(source.clone()).thenReturn(shown);
        when(shown.getItemMeta()).thenReturn(shownMeta);
        when(shownMeta.hasLore()).thenReturn(true);
        when(shownMeta.lore()).thenReturn(List.of(Component.text("Genuine lore")));
        when(shownMeta.getPersistentDataContainer()).thenReturn(data);
        AuctionItemPresentation presentation = new AuctionItemPresentation(
                new NamespacedKey("shotzokcore", "sell_ui_control"),
                listingDisplayConfig(AuctionWorthUnavailablePolicy.N_A));

        assertEquals(
                shown,
                presentation.listing(
                        source,
                        new AuctionItemPresentation.ListingDisplay(
                                MoneyAmount.parse("3000.00"),
                                "Arcticz",
                                "23h 55m 7s",
                                java.util.Optional.of(MoneyAmount.parse("9.00")))));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Component>> loreCaptor = ArgumentCaptor.forClass(List.class);
        verify(shownMeta).lore(loreCaptor.capture());
        List<Component> shownLore = loreCaptor.getValue();

        assertNotNull(shownLore);
        assertEquals(5, shownLore.size());
        List<String> plain = shownLore.stream()
                .map(PlainTextComponentSerializer.plainText()::serialize)
                .toList();
        assertEquals(
                List.of(
                        "Genuine lore",
                        "Price: $3K",
                        "Seller: Arcticz",
                        "Time Left: 23h 55m 7s",
                        "Worth: $9"),
                plain);
        assertTrue(shownLore.get(1).children().stream()
                .anyMatch(child -> net.kyori.adventure.text.format.NamedTextColor.GREEN
                        .equals(child.color())));
        assertTrue(plain.stream().noneMatch(line -> line.contains("~")));
        verify(shown).setItemMeta(shownMeta);
        verify(source, never()).setItemMeta(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void unavailableWorthPolicyUsesConfiguredNaOrOmitsOnlyWorthLine() {
        ItemStack source = mock(ItemStack.class);
        ItemStack shown = mock(ItemStack.class);
        ItemMeta shownMeta = mock(ItemMeta.class);
        PersistentDataContainer data = mock(PersistentDataContainer.class);
        when(source.clone()).thenReturn(shown);
        when(shown.getItemMeta()).thenReturn(shownMeta);
        when(shownMeta.hasLore()).thenReturn(false);
        when(shownMeta.getPersistentDataContainer()).thenReturn(data);
        AuctionItemPresentation.ListingDisplay values =
                new AuctionItemPresentation.ListingDisplay(
                        MoneyAmount.parse("1.00"),
                        "Arcticz",
                        "0s",
                        java.util.Optional.empty());

        AuctionItemPresentation na = new AuctionItemPresentation(
                new NamespacedKey("shotzokcore", "sell_ui_control"),
                listingDisplayConfig(AuctionWorthUnavailablePolicy.N_A));
        na.listing(source, values);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Component>> naCaptor = ArgumentCaptor.forClass(List.class);
        verify(shownMeta).lore(naCaptor.capture());
        assertEquals(
                "Worth: N/A",
                PlainTextComponentSerializer.plainText().serialize(
                        naCaptor.getValue().getLast()));

        org.mockito.Mockito.reset(shownMeta);
        when(shown.getItemMeta()).thenReturn(shownMeta);
        when(shownMeta.hasLore()).thenReturn(false);
        when(shownMeta.getPersistentDataContainer()).thenReturn(data);
        AuctionItemPresentation omit = new AuctionItemPresentation(
                new NamespacedKey("shotzokcore", "sell_ui_control"),
                listingDisplayConfig(AuctionWorthUnavailablePolicy.OMIT));
        omit.listing(source, values);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Component>> omitCaptor = ArgumentCaptor.forClass(List.class);
        verify(shownMeta).lore(omitCaptor.capture());
        assertEquals(3, omitCaptor.getValue().size());
        assertTrue(omitCaptor.getValue().stream()
                .map(PlainTextComponentSerializer.plainText()::serialize)
                .noneMatch(line -> line.startsWith("Worth:")));
    }

    @Test
    void blankTemplatesOmitEveryConfiguredListingLine() {
        ItemStack source = mock(ItemStack.class);
        ItemStack shown = mock(ItemStack.class);
        ItemMeta shownMeta = mock(ItemMeta.class);
        PersistentDataContainer data = mock(PersistentDataContainer.class);
        when(source.clone()).thenReturn(shown);
        when(shown.getItemMeta()).thenReturn(shownMeta);
        when(shownMeta.hasLore()).thenReturn(true);
        when(shownMeta.lore()).thenReturn(List.of(Component.text("Genuine lore")));
        when(shownMeta.getPersistentDataContainer()).thenReturn(data);
        AuctionListingDisplayConfig base =
                listingDisplayConfig(AuctionWorthUnavailablePolicy.N_A);
        AuctionListingDisplayConfig hidden = new AuctionListingDisplayConfig(
                "",
                "",
                "",
                "",
                base.unknownSeller(),
                base.unavailableWorthPolicy(),
                base.unavailableWorthText(),
                base.countdownRefreshTicks(),
                base.timeSeparator(),
                base.daySuffix(),
                base.hourSuffix(),
                base.minuteSuffix(),
                base.secondSuffix());
        AuctionItemPresentation presentation = new AuctionItemPresentation(
                new NamespacedKey("shotzokcore", "sell_ui_control"), hidden);

        presentation.listing(
                source,
                new AuctionItemPresentation.ListingDisplay(
                        MoneyAmount.parse("3000.00"),
                        "Arcticz",
                        "23h 55m 7s",
                        java.util.Optional.of(MoneyAmount.parse("9.00"))));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Component>> loreCaptor = ArgumentCaptor.forClass(List.class);
        verify(shownMeta).lore(loreCaptor.capture());
        assertEquals(
                List.of("Genuine lore"),
                loreCaptor.getValue().stream()
                        .map(PlainTextComponentSerializer.plainText()::serialize)
                        .toList());
    }

    private static AuctionListingDisplayConfig listingDisplayConfig(
            AuctionWorthUnavailablePolicy policy
    ) {
        return new AuctionListingDisplayConfig(
                "<white>Price: <green>%price%",
                "<white>Seller: <green>%seller%",
                "<white>Time Left: <green>%time_left%",
                "<white>Worth: <green>%worth%",
                "Unknown seller",
                policy,
                "N/A",
                20L,
                " ",
                "d",
                "h",
                "m",
                "s");
    }

    @Test
    void capacityPlanUsesPartialStacksAndFailsWithoutEnoughRoom() {
        PlayerInventory inventory = mock(PlayerInventory.class);
        ItemStack partial = mock(ItemStack.class);
        ItemStack delivered = mock(ItemStack.class);
        ItemStack replacement = mock(ItemStack.class);
        when(delivered.getType()).thenReturn(Material.ENDER_PEARL);
        when(delivered.getAmount()).thenReturn(1);
        when(delivered.getMaxStackSize()).thenReturn(16);
        when(partial.getType()).thenReturn(Material.ENDER_PEARL);
        when(partial.getAmount()).thenReturn(15);
        when(partial.getMaxStackSize()).thenReturn(16);
        when(partial.isSimilar(delivered)).thenReturn(true);
        when(partial.clone()).thenReturn(replacement);
        when(replacement.clone()).thenReturn(replacement);
        ItemStack[] storage = new ItemStack[36];
        storage[0] = partial;
        when(inventory.getStorageContents()).thenReturn(storage);

        AuctionInventoryPlan plan = AuctionInventoryPlan.create(inventory, delivered);
        assertNotNull(plan);
        plan.apply(inventory);
        verify(replacement).setAmount(16);
        verify(inventory).setItem(anyInt(), org.mockito.ArgumentMatchers.eq(replacement));

        ItemStack[] full = new ItemStack[36];
        ItemStack stone = mock(ItemStack.class);
        when(stone.getType()).thenReturn(Material.STONE);
        when(stone.isSimilar(delivered)).thenReturn(false);
        java.util.Arrays.fill(full, stone);
        when(inventory.getStorageContents()).thenReturn(full);
        assertNull(AuctionInventoryPlan.create(inventory, delivered));
    }

    private static AuctionIndexedListing indexed(
            String material,
            Set<String> tokens,
            Set<String> categories,
            Map<String, Integer> enchantments
    ) {
        return indexed(material, 1, tokens, categories, enchantments, 100, 1);
    }

    private static AuctionIndexedListing indexed(
            String material,
            int quantity,
            Set<String> tokens,
            Set<String> categories,
            Map<String, Integer> enchantments
    ) {
        return indexed(material, quantity, tokens, categories, enchantments, 100, 1);
    }

    private static AuctionIndexedListing indexed(
            String material,
            Set<String> tokens,
            Set<String> categories,
            Map<String, Integer> enchantments,
            long cents,
            long sequence
    ) {
        return indexed(material, 1, tokens, categories, enchantments, cents, sequence);
    }

    private static AuctionIndexedListing indexed(
            String material,
            int quantity,
            Set<String> tokens,
            Set<String> categories,
            Map<String, Integer> enchantments,
            long cents,
            long sequence
    ) {
        return new AuctionIndexedListing(
                UUID.nameUUIDFromBytes((material + sequence).getBytes(StandardCharsets.UTF_8)),
                1,
                UUID.nameUUIDFromBytes(("seller" + sequence).getBytes(StandardCharsets.UTF_8)),
                MoneyAmount.ofCents(cents),
                sequence,
                Instant.ofEpochMilli(sequence),
                material,
                quantity,
                tokens,
                categories,
                enchantments,
                List.of());
    }

    private static AuctionIndexedListing indexed(
            String material,
            int quantity,
            Set<String> tokens,
            Set<String> categories,
            Map<String, Integer> enchantments,
            List<AuctionIndexedItem> containedItems
    ) {
        return new AuctionIndexedListing(
                UUID.nameUUIDFromBytes((material + "contents").getBytes(StandardCharsets.UTF_8)),
                1,
                UUID.nameUUIDFromBytes("seller-contents".getBytes(StandardCharsets.UTF_8)),
                MoneyAmount.ofCents(100),
                1,
                Instant.EPOCH.plusMillis(1),
                material,
                quantity,
                tokens,
                categories,
                enchantments,
                containedItems);
    }
}
