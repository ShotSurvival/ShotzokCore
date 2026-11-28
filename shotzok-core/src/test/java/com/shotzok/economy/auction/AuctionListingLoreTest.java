package com.shotzok.economy.auction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import com.shotzok.economy.sell.SellPriceSnapshot;
import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.OwnerConfigLoader;
import com.shotzok.core.OwnerConfigProfile;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AuctionListingLoreTest {
    private static final Instant NOW = Instant.parse("2026-07-31T00:00:00Z");

    @TempDir
    Path temporaryDirectory;

    @BeforeAll
    static void bootstrap() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void timeFormattingCoversDaysHoursMinutesSecondsAndClampsExpiry() {
        AuctionListingDisplayConfig config = config(AuctionWorthUnavailablePolicy.N_A);

        assertEquals("0s", AuctionTimeLeftFormatter.format(NOW.minusSeconds(1), NOW, config));
        assertEquals("59s", AuctionTimeLeftFormatter.format(NOW.plusSeconds(59), NOW, config));
        assertEquals("1m 0s", AuctionTimeLeftFormatter.format(NOW.plusSeconds(60), NOW, config));
        assertEquals(
                "1h 0m 0s",
                AuctionTimeLeftFormatter.format(NOW.plusSeconds(3600), NOW, config));
        assertEquals(
                "1d 0h 0m 0s",
                AuctionTimeLeftFormatter.format(NOW.plusSeconds(86_400), NOW, config));
        assertEquals(
                "2d 3h 4m 5s",
                AuctionTimeLeftFormatter.format(
                        NOW.plusSeconds(2 * 86_400L + 3 * 3600L + 4 * 60L + 5L),
                        NOW,
                        config));
    }

    @Test
    void sellerNamesComeOnlyFromBoundedLocalHistoryAndJoinCache() {
        UUID knownId = UUID.randomUUID();
        OfflinePlayer known = mock(OfflinePlayer.class);
        when(known.hasPlayedBefore()).thenReturn(true);
        when(known.getUniqueId()).thenReturn(knownId);
        when(known.getName()).thenReturn("Arcticz");
        Server server = mock(Server.class);
        when(server.getOfflinePlayers()).thenReturn(new OfflinePlayer[] {known});
        when(server.getOnlinePlayers()).thenReturn(java.util.List.of());
        AuctionSellerNameCache cache = new AuctionSellerNameCache(server);

        cache.load();

        assertEquals("Arcticz", cache.resolve(knownId, "Unknown seller"));
        assertEquals("Unknown seller", cache.resolve(UUID.randomUUID(), "Unknown seller"));
        cache.remember(knownId, "RenamedSeller");
        assertEquals("RenamedSeller", cache.resolve(knownId, "Unknown seller"));
        cache.remember(knownId, "<green>Injected");
        assertEquals("RenamedSeller", cache.resolve(knownId, "Unknown seller"));
    }

    @Test
    void worthUsesExactStackAmountFromImmutableSnapshotAndFailsUnavailable() {
        SellPriceSnapshot snapshot = mock(SellPriceSnapshot.class);
        ItemStack stack = mock(ItemStack.class);
        when(stack.getType()).thenReturn(Material.SPRUCE_SIGN);
        when(stack.getAmount()).thenReturn(9);
        when(snapshot.stackValue(Material.SPRUCE_SIGN, 9))
                .thenReturn(MoneyAmount.parse("9.00"));
        AuctionListingWorthResolver resolver =
                new AuctionListingWorthResolver(() -> Optional.of(snapshot));

        Optional<SellPriceSnapshot> captured = resolver.snapshot();

        assertEquals(
                MoneyAmount.parse("9.00"),
                resolver.resolve(captured, stack).orElseThrow());
        verify(snapshot).stackValue(Material.SPRUCE_SIGN, 9);
        assertTrue(new AuctionListingWorthResolver(Optional::<SellPriceSnapshot>empty)
                .resolve(Optional.empty(), stack)
                .isEmpty());
    }

    @Test
    void renderStateUpdatesOnlyWhenDisplayedTextChanges() {
        AuctionListingRenderState state = new AuctionListingRenderState();
        AuctionItemPresentation.ListingDisplay first =
                new AuctionItemPresentation.ListingDisplay(
                        MoneyAmount.parse("3000.00"),
                        "Arcticz",
                        "23h 55m 7s",
                        Optional.of(MoneyAmount.parse("9.00")));
        AuctionItemPresentation.ListingDisplay nextSecond =
                new AuctionItemPresentation.ListingDisplay(
                        first.price(), first.seller(), "23h 55m 6s", first.worth());

        assertTrue(state.update(first));
        assertFalse(state.update(first));
        assertTrue(state.update(nextSecond));
        assertFalse(state.update(nextSecond));
    }

    @Test
    void displayConfigurationRejectsMissingOrderPlaceholdersAndTilde() {
        AuctionListingDisplayConfig valid = config(AuctionWorthUnavailablePolicy.OMIT);
        assertEquals(20L, valid.countdownRefreshTicks());
        org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> new AuctionListingDisplayConfig(
                        "~ %price%",
                        valid.sellerLine(),
                        valid.timeLeftLine(),
                        valid.worthLine(),
                        valid.unknownSeller(),
                        valid.unavailableWorthPolicy(),
                        valid.unavailableWorthText(),
                        valid.countdownRefreshTicks(),
                        valid.timeSeparator(),
                        valid.daySuffix(),
                        valid.hourSuffix(),
                        valid.minuteSuffix(),
                        valid.secondSuffix()));
        org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> new AuctionListingDisplayConfig(
                        valid.priceLine(),
                        valid.sellerLine(),
                        valid.timeLeftLine(),
                        valid.worthLine(),
                        valid.unknownSeller(),
                        valid.unavailableWorthPolicy(),
                        valid.unavailableWorthText(),
                        valid.countdownRefreshTicks(),
                        "~ ",
                        valid.daySuffix(),
                        valid.hourSuffix(),
                        valid.minuteSuffix(),
                        valid.secondSuffix()));
    }

    @Test
    void blankListingLinesAreValidUniversalOmissions() {
        AuctionListingDisplayConfig valid = config(AuctionWorthUnavailablePolicy.N_A);

        AuctionListingDisplayConfig omitted = new AuctionListingDisplayConfig(
                "",
                "",
                "",
                "",
                valid.unknownSeller(),
                valid.unavailableWorthPolicy(),
                valid.unavailableWorthText(),
                valid.countdownRefreshTicks(),
                valid.timeSeparator(),
                valid.daySuffix(),
                valid.hourSuffix(),
                valid.minuteSuffix(),
                valid.secondSuffix());

        assertTrue(omitted.priceLine().isEmpty());
        assertTrue(omitted.sellerLine().isEmpty());
        assertTrue(omitted.timeLeftLine().isEmpty());
        assertTrue(omitted.worthLine().isEmpty());
    }

    @Test
    void loaderAcceptsBlankListingLines() throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString(defaultAuctionConfig());
        yaml.set("browse.listing-display.lines.price", "");
        yaml.set("browse.listing-display.lines.seller", "");
        yaml.set("browse.listing-display.lines.time-left", "");
        yaml.set("browse.listing-display.lines.worth", "");
        var method = AuctionConfigLoader.class.getDeclaredMethod(
                "listingDisplay", YamlConfiguration.class);
        method.setAccessible(true);

        AuctionListingDisplayConfig loaded =
                (AuctionListingDisplayConfig) method.invoke(null, yaml);

        assertTrue(loaded.priceLine().isEmpty());
        assertTrue(loaded.sellerLine().isEmpty());
        assertTrue(loaded.timeLeftLine().isEmpty());
        assertTrue(loaded.worthLine().isEmpty());
    }

    @Test
    void versionThreeMigrationAddsOnlyListingDisplayAndPreservesOwnerValues()
            throws Exception {
        String defaults = defaultAuctionConfig();
        YamlConfiguration old = new YamlConfiguration();
        old.loadFromString(defaults);
        old.set("config-version", 3);
        old.set("browse.listing-display", null);
        old.set("browse.title", "<dark_gray>Owner Auction");
        Path file = temporaryDirectory.resolve(AuctionConfigLoader.RESOURCE_NAME);
        Files.writeString(file, old.saveToString(), StandardCharsets.UTF_8);

        migrate(plugin(defaults), old);
        YamlConfiguration migrated = YamlConfiguration.loadConfiguration(file.toFile());

        assertEquals(14, migrated.getInt("config-version"));
        assertEquals("<dark_gray>Owner Auction", migrated.getString("browse.title"));
        assertEquals(
                "&fPrice: &#80FF00%price%",
                migrated.getString("browse.listing-display.lines.price"));
    }

    @Test
    void versionFourDoesNotRestoreOwnerRemovedListingDisplay() throws Exception {
        String defaults = defaultAuctionConfig();
        YamlConfiguration current = new YamlConfiguration();
        current.loadFromString(defaults);
        current.set("browse.listing-display", null);
        Files.writeString(
                temporaryDirectory.resolve(AuctionConfigLoader.RESOURCE_NAME),
                current.saveToString(),
                StandardCharsets.UTF_8);

        migrate(plugin(defaults), current);

        YamlConfiguration unchanged = YamlConfiguration.loadConfiguration(
                temporaryDirectory.resolve(AuctionConfigLoader.RESOURCE_NAME).toFile());
        assertFalse(unchanged.contains("browse.listing-display"));
    }

    @Test
    void versionFourAddsOnlyFillerTogglesAndBacksUpOnce() throws Exception {
        String defaults = defaultAuctionConfig();
        YamlConfiguration old = new YamlConfiguration();
        old.loadFromString(defaults);
        old.set("config-version", 4);
        old.set("browse.items.filler.enabled", null);
        old.set("yours.items.filler.enabled", null);
        old.set("browse.slots.search", 47);
        old.set("browse.slots.filter", 46);
        Path file = temporaryDirectory.resolve(AuctionConfigLoader.RESOURCE_NAME);
        Files.writeString(file, old.saveToString(), StandardCharsets.UTF_8);

        migrate(plugin(defaults), old);
        YamlConfiguration migrated = YamlConfiguration.loadConfiguration(file.toFile());

        assertEquals(14, migrated.getInt("config-version"));
        assertFalse(migrated.getBoolean("browse.items.filler.enabled"));
        assertFalse(migrated.getBoolean("yours.items.filler.enabled"));
        assertEquals(47, migrated.getInt("browse.slots.search"));
        assertEquals(46, migrated.getInt("browse.slots.filter"));
        try (var backups = Files.list(temporaryDirectory.resolve("backups/configs"))) {
            assertEquals(1L, backups.count());
        }
    }

    @Test
    void versionFiveAddsNewAliasesWithoutRestoringOrOverwritingOwnerAliases()
            throws Exception {
        String defaults = defaultAuctionConfig();
        YamlConfiguration old = new YamlConfiguration();
        old.loadFromString(defaults);
        old.set("config-version", 5);
        old.set("search.aliases.sharp", null);
        old.set("search.aliases.effi", null);
        old.set("search.aliases.mend", "material:minecraft:book");
        old.set("search.aliases.ownerterm", "material:minecraft:diamond");
        Path file = temporaryDirectory.resolve(AuctionConfigLoader.RESOURCE_NAME);
        Files.writeString(file, old.saveToString(), StandardCharsets.UTF_8);

        migrate(plugin(defaults), old);

        YamlConfiguration migrated = YamlConfiguration.loadConfiguration(file.toFile());
        assertEquals(14, migrated.getInt("config-version"));
        assertEquals(
                "enchantment:minecraft:sharpness",
                migrated.getString("search.aliases.sharp"));
        assertFalse(migrated.contains("search.aliases.effi"));
        assertEquals("material:minecraft:book", migrated.getString("search.aliases.mend"));
        assertEquals(
                "material:minecraft:diamond",
                migrated.getString("search.aliases.ownerterm"));
        try (var backups = Files.list(temporaryDirectory.resolve("backups/configs"))) {
            assertEquals(1L, backups.count());
        }
    }

    @Test
    void versionSixAddsOnlyNewSearchAliasesAndPreservesOwnerValues() throws Exception {
        String defaults = defaultAuctionConfig();
        YamlConfiguration old = new YamlConfiguration();
        old.loadFromString(defaults);
        old.set("config-version", 6);
        old.set("search.aliases.stack", null);
        old.set("search.aliases.fullstack", "quantity:32");
        old.set("search.aliases.unbreak", null);
        old.set("search.aliases.sharp", null);
        Path file = temporaryDirectory.resolve(AuctionConfigLoader.RESOURCE_NAME);
        Files.writeString(file, old.saveToString(), StandardCharsets.UTF_8);

        migrate(plugin(defaults), old);

        YamlConfiguration migrated = YamlConfiguration.loadConfiguration(file.toFile());
        assertEquals(14, migrated.getInt("config-version"));
        assertEquals("quantity:64", migrated.getString("search.aliases.stack"));
        assertEquals("quantity:32", migrated.getString("search.aliases.fullstack"));
        assertEquals(
                "enchantment:minecraft:unbreaking",
                migrated.getString("search.aliases.unbreak"));
        assertFalse(migrated.contains("search.aliases.sharp"));
    }

    @Test
    void versionSevenAddsOnlyShulkerPreviewAndPreservesOwnerValues() throws Exception {
        String defaults = defaultAuctionConfig();
        YamlConfiguration old = new YamlConfiguration();
        old.loadFromString(defaults);
        old.set("config-version", 7);
        old.set("shulker-preview", null);
        old.set("limits.maximum-price", "1000000.00");
        old.set("browse.title", "Owner AH");
        old.set("search.aliases.sharp", null);
        Path file = temporaryDirectory.resolve(AuctionConfigLoader.RESOURCE_NAME);
        Files.writeString(file, old.saveToString(), StandardCharsets.UTF_8);

        migrate(plugin(defaults), old);

        YamlConfiguration migrated = YamlConfiguration.loadConfiguration(file.toFile());
        assertEquals(14, migrated.getInt("config-version"));
        assertEquals(31, migrated.getInt("shulker-preview.back-slot"));
        assertEquals("1000000000.00", migrated.getString("limits.maximum-price"));
        assertEquals("Owner AH", migrated.getString("browse.title"));
        assertFalse(migrated.contains("search.aliases.sharp"));
    }

    @Test
    void versionSevenPreservesCustomMaximumAuctionPrice() throws Exception {
        String defaults = defaultAuctionConfig();
        YamlConfiguration old = new YamlConfiguration();
        old.loadFromString(defaults);
        old.set("config-version", 7);
        old.set("limits.maximum-price", "2500000.00");
        Path file = temporaryDirectory.resolve(AuctionConfigLoader.RESOURCE_NAME);
        Files.writeString(file, old.saveToString(), StandardCharsets.UTF_8);

        migrate(plugin(defaults), old);

        YamlConfiguration migrated = YamlConfiguration.loadConfiguration(file.toFile());
        assertEquals("2500000.00", migrated.getString("limits.maximum-price"));
    }

    @Test
    void versionEightMigratesOnlyFormerShippedPagedCopy() throws Exception {
        String defaults = defaultAuctionConfig();
        YamlConfiguration old = new YamlConfiguration();
        old.loadFromString(defaults);
        old.set("config-version", 8);
        old.set("browse.title", "<dark_gray>Auction House");
        old.set("yours.title", "<dark_gray>Your Auctions");
        old.set(
                "messages.cancelled.text",
                "<green>Listing cancelled. Reclaim it in Yours.");
        Path file = temporaryDirectory.resolve(AuctionConfigLoader.RESOURCE_NAME);
        Files.writeString(file, old.saveToString(), StandardCharsets.UTF_8);

        migrate(plugin(defaults), old);

        YamlConfiguration migrated = YamlConfiguration.loadConfiguration(file.toFile());
        assertEquals(14, migrated.getInt("config-version"));
        assertEquals(
                "&8ᴀᴜᴄᴛɪᴏɴ ʜᴏᴜꜱᴇ [%page%/%pages%]",
                migrated.getString("browse.title"));
        assertEquals(
                "&8ʏᴏᴜʀ ɪᴛᴇᴍꜱ [%page%/%pages%]",
                migrated.getString("yours.title"));
        assertEquals(
                "&aListing canceled",
                migrated.getString("messages.cancelled.text"));
    }

    @Test
    void versionNineAddsQuerySearchCopyWithoutOverwritingOtherOwnerValues()
            throws Exception {
        String defaults = defaultAuctionConfig();
        YamlConfiguration old = new YamlConfiguration();
        old.loadFromString(defaults);
        old.set("config-version", 9);
        old.set("browse.search-none", null);
        old.set("browse.items.search.lore",
                java.util.List.of("<gray>Search materials and enchantments."));
        old.set("browse.title", "Owner Auction");
        Path file = temporaryDirectory.resolve(AuctionConfigLoader.RESOURCE_NAME);
        Files.writeString(file, old.saveToString(), StandardCharsets.UTF_8);

        migrate(plugin(defaults), old);

        YamlConfiguration migrated = YamlConfiguration.loadConfiguration(file.toFile());
        assertEquals(14, migrated.getInt("config-version"));
        assertEquals("None", migrated.getString("browse.search-none"));
        assertTrue(migrated.getStringList("browse.items.search.lore")
                .stream().anyMatch(line -> line.contains("%query%")));
        assertEquals("Owner Auction", migrated.getString("browse.title"));
    }

    @Test
    void currentVersionDoesNotRestoreDeletedFillerToggle() throws Exception {
        String defaults = defaultAuctionConfig();
        YamlConfiguration current = new YamlConfiguration();
        current.loadFromString(defaults);
        current.set("browse.items.filler.enabled", null);
        Path file = temporaryDirectory.resolve(AuctionConfigLoader.RESOURCE_NAME);
        Files.writeString(file, current.saveToString(), StandardCharsets.UTF_8);

        migrate(plugin(defaults), current);

        YamlConfiguration unchanged = YamlConfiguration.loadConfiguration(file.toFile());
        assertFalse(unchanged.contains("browse.items.filler.enabled"));
        assertFalse(Files.exists(temporaryDirectory.resolve("backups/configs")));
    }

    @Test
    void versionTenAddsRankLimitAndMovesOnlyFormerDefaultToSix() throws Exception {
        String defaults = defaultAuctionConfig();
        YamlConfiguration old = new YamlConfiguration();
        old.loadFromString(defaults);
        old.set("config-version", 10);
        old.set("limits.maximum-active-listings", 5);
        old.set("limits.permission-overrides", null);
        Path file = temporaryDirectory.resolve(AuctionConfigLoader.RESOURCE_NAME);
        Files.writeString(file, old.saveToString(), StandardCharsets.UTF_8);

        migrate(plugin(defaults), old);

        YamlConfiguration migrated = YamlConfiguration.loadConfiguration(file.toFile());
        assertEquals(14, migrated.getInt("config-version"));
        assertEquals(6, migrated.getInt("limits.maximum-active-listings"));
        assertEquals(
                15,
                migrated.getInt(
                        "limits.permission-overrides.rank.maximum-active-listings"));
    }

    @Test
    void versionTenPreservesCustomizedDefaultListingLimit() throws Exception {
        String defaults = defaultAuctionConfig();
        YamlConfiguration old = new YamlConfiguration();
        old.loadFromString(defaults);
        old.set("config-version", 10);
        old.set("limits.maximum-active-listings", 9);
        old.set("limits.permission-overrides", null);
        Path file = temporaryDirectory.resolve(AuctionConfigLoader.RESOURCE_NAME);
        Files.writeString(file, old.saveToString(), StandardCharsets.UTF_8);

        migrate(plugin(defaults), old);

        YamlConfiguration migrated = YamlConfiguration.loadConfiguration(file.toFile());
        assertEquals(9, migrated.getInt("limits.maximum-active-listings"));
    }

    @Test
    void currentVersionDoesNotRestoreOwnerRemovedRankOverride() throws Exception {
        String defaults = defaultAuctionConfig();
        YamlConfiguration current = new YamlConfiguration();
        current.loadFromString(defaults);
        current.set("limits.permission-overrides", null);
        Path file = temporaryDirectory.resolve(AuctionConfigLoader.RESOURCE_NAME);
        Files.writeString(file, current.saveToString(), StandardCharsets.UTF_8);

        migrate(plugin(defaults), current);

        YamlConfiguration unchanged = YamlConfiguration.loadConfiguration(file.toFile());
        assertFalse(unchanged.contains("limits.permission-overrides"));
        assertFalse(Files.exists(temporaryDirectory.resolve("backups/configs")));
    }

    @Test
    void versionTwelveMigratesFormerYoursTabsToOneFilterAndCompactControls()
            throws Exception {
        String defaults = defaultAuctionConfig();
        YamlConfiguration old = new YamlConfiguration();
        old.loadFromString(defaults);
        old.set("config-version", 12);
        old.set("yours.slots.filter", null);
        old.set("yours.items.filter", null);
        old.set("yours.slots.back", 46);
        old.set("yours.slots.active", 47);
        old.set("yours.slots.sold", 48);
        old.set("yours.slots.claimable", 49);
        old.set("yours.slots.refresh", 50);
        old.set("yours.slots.previous", 51);
        old.set("yours.slots.next", 52);
        old.set("yours.items.active.name", "Owner Active");
        Path file = temporaryDirectory.resolve(AuctionConfigLoader.RESOURCE_NAME);
        Files.writeString(file, old.saveToString(), StandardCharsets.UTF_8);

        migrate(plugin(defaults), old);

        YamlConfiguration migrated = YamlConfiguration.loadConfiguration(file.toFile());
        assertEquals(14, migrated.getInt("config-version"));
        assertEquals(46, migrated.getInt("yours.slots.back"));
        assertEquals(47, migrated.getInt("yours.slots.filter"));
        assertEquals(45, migrated.getInt("yours.slots.previous"));
        assertEquals(49, migrated.getInt("yours.slots.refresh"));
        assertEquals(53, migrated.getInt("yours.slots.next"));
        assertEquals("Owner Active", migrated.getString("yours.items.active.name"));
        assertTrue(migrated.getStringList("yours.items.filter.lore")
                .stream().anyMatch(line -> line.contains("%history%")));
        try (var backups = Files.list(temporaryDirectory.resolve("backups/configs"))) {
            assertEquals(1L, backups.count());
        }
    }

    @Test
    void versionTwelvePreservesCustomYoursNavigationAndReusesActiveSlot()
            throws Exception {
        String defaults = defaultAuctionConfig();
        YamlConfiguration old = new YamlConfiguration();
        old.loadFromString(defaults);
        old.set("config-version", 12);
        old.set("yours.slots.filter", null);
        old.set("yours.items.filter", null);
        old.set("yours.slots.back", 45);
        old.set("yours.slots.active", 46);
        old.set("yours.slots.sold", 47);
        old.set("yours.slots.claimable", 48);
        old.set("yours.slots.refresh", 49);
        old.set("yours.slots.previous", 50);
        old.set("yours.slots.next", 51);
        Path file = temporaryDirectory.resolve(AuctionConfigLoader.RESOURCE_NAME);
        Files.writeString(file, old.saveToString(), StandardCharsets.UTF_8);

        migrate(plugin(defaults), old);

        YamlConfiguration migrated = YamlConfiguration.loadConfiguration(file.toFile());
        assertEquals(14, migrated.getInt("config-version"));
        assertEquals(45, migrated.getInt("yours.slots.back"));
        assertEquals(46, migrated.getInt("yours.slots.filter"));
        assertEquals(49, migrated.getInt("yours.slots.refresh"));
        assertEquals(50, migrated.getInt("yours.slots.previous"));
        assertEquals(51, migrated.getInt("yours.slots.next"));
    }

    private ShotzokCorePlugin plugin(String defaults) {
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        Logger logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        when(plugin.getDataFolder()).thenReturn(temporaryDirectory.toFile());
        when(plugin.getLogger()).thenReturn(logger);
        when(plugin.getResource(AuctionConfigLoader.RESOURCE_NAME))
                .thenAnswer(ignored -> new ByteArrayInputStream(
                        defaults.getBytes(StandardCharsets.UTF_8)));
        return plugin;
    }

    private static void migrate(
            ShotzokCorePlugin plugin,
            YamlConfiguration yaml
    ) throws Exception {
        new OwnerConfigLoader(
                plugin,
                OwnerConfigProfile.AUCTION,
                AuctionConfigLoader::migrate).loadInitial();
    }

    private static String defaultAuctionConfig() throws IOException {
        try (var resource = AuctionListingLoreTest.class.getClassLoader()
                .getResourceAsStream(AuctionConfigLoader.RESOURCE_NAME)) {
            if (resource == null) {
                throw new IOException("Packaged auction-house.yml is missing.");
            }
            return new String(resource.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static AuctionListingDisplayConfig config(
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
}
