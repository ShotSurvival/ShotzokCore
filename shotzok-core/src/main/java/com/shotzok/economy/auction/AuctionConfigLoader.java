package com.shotzok.economy.auction;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.OwnerConfigLoader;
import com.shotzok.core.OwnerConfigProfile;
import com.shotzok.core.sound.ConfiguredSound;
import com.shotzok.core.sound.ConfiguredSoundAdapter;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.config.MoneyConfig;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.Material;

public final class AuctionConfigLoader {
    public static final String RESOURCE_NAME = "auction-house.yml";
    static final int LATEST_CONFIG_VERSION = 14;
    private static final int ACCIDENTALLY_RELEASED_CONFIG_VERSION = 15;
    private static final Set<String> LEGACY_SEARCH_ALIASES = Set.of(
            "effi", "efficiency", "prot", "protection",
            "pearls", "pearl", "helmet", "helmets");
    private static final Set<String> VERSION_SEVEN_SEARCH_ALIASES = Set.of(
            "stack", "fullstack", "unbreak");
    private static final String LEGACY_DEFAULT_MAXIMUM_PRICE = "1000000.00";

    private final ShotzokCorePlugin plugin;
    private final Path file;
    private final OwnerConfigLoader configLoader;

    public AuctionConfigLoader(ShotzokCorePlugin plugin) {
        this.plugin = plugin;
        this.file = plugin.getDataFolder().toPath().resolve(RESOURCE_NAME);
        this.configLoader = new OwnerConfigLoader(
                plugin,
                OwnerConfigProfile.AUCTION,
                AuctionConfigLoader::migrate);
    }

    public AuctionConfig load(MoneyConfig money) throws IOException {
        return configLoader.loadInitialValidated(yaml -> parse(yaml, money));
    }

    private AuctionConfig parse(YamlConfiguration yaml, MoneyConfig money)
            throws IOException {
        MoneyAmount minimum = amount(yaml, "limits.minimum-price");
        MoneyAmount maximum = amount(yaml, "limits.maximum-price");
        if (maximum.compareTo(money.maximumTransaction()) > 0
                || maximum.compareTo(money.maximumBalance()) > 0) {
            throw new IOException(
                    "auction-house.yml maximum price exceeds the Money ledger limits.");
        }
        Map<AuctionMessageKey, AuctionMessage> messages =
                new EnumMap<>(AuctionMessageKey.class);
        for (AuctionMessageKey key : AuctionMessageKey.values()) {
            messages.put(key, message(yaml, key));
        }
        try {
            return new AuctionConfig(
                    requiredBoolean(yaml, "enabled"),
                    Duration.ofSeconds(requiredLong(yaml, "listing-duration-seconds")),
                    requiredInt(yaml, "limits.maximum-active-listings"),
                    listingLimitOverrides(yaml),
                    minimum,
                    maximum,
                    requiredInt(yaml, "limits.maximum-serialized-item-bytes"),
                    requiredInt(yaml, "worker.batch-size"),
                    requiredLong(yaml, "worker.interval-ticks"),
                    requiredLong(yaml, "worker.failure-backoff-ticks"),
                    requiredInt(yaml, "worker.shutdown-timeout-millis"),
                    requiredString(yaml, "permissions.use"),
                    requiredString(yaml, "permissions.sell"),
                    requiredString(yaml, "permissions.buy"),
                    requiredString(yaml, "confirmation.title"),
                    requiredInt(yaml, "confirmation.preview-slot"),
                    requiredInt(yaml, "confirmation.confirm-slot"),
                    requiredInt(yaml, "confirmation.cancel-slot"),
                    button(yaml, "confirmation.confirm-item"),
                    button(yaml, "confirmation.cancel-item"),
                    browse(yaml),
                    search(yaml),
                    searchInput(yaml),
                    purchase(yaml),
                    yours(yaml),
                    shulkerPreview(yaml),
                    messages,
                    sounds(yaml),
                    uiText(yaml, plugin.getLogger()),
                    new AuctionRankBenefits(
                            yaml.contains("rank-benefits.permission") ? requiredString(yaml, "rank-benefits.permission")
                                    : AuctionRankBenefits.DEFAULTS.permission(),
                            Duration.ofSeconds(yaml.contains("rank-benefits.listing-duration-seconds")
                                    ? requiredLong(yaml, "rank-benefits.listing-duration-seconds")
                                    : 604800L)));
        } catch (IllegalArgumentException exception) {
            throw new IOException(
                    "Invalid auction-house.yml: " + exception.getMessage(),
                    exception);
        }
    }

    public Path file() {
        return file;
    }

    static void migrate(
            YamlConfiguration yaml,
            YamlConfiguration defaults
    ) throws IOException {
        int version = yaml.isInt("config-version") ? yaml.getInt("config-version") : 1;
        // A previously published JAR bumped Auction to v15 solely to add the
        // optional directional sound leaves. Current decoding already falls
        // back to navigate when those leaves are absent, so accept that exact
        // released marker without rewriting the owner's file.
        if (version == ACCIDENTALLY_RELEASED_CONFIG_VERSION) {
            return;
        }
        if (version > LATEST_CONFIG_VERSION || version < 1) {
            throw new IOException("Unsupported auction-house.yml config-version: " + version);
        }
        if (version == LATEST_CONFIG_VERSION) {
            return;
        }
        if (version == 1) {
            for (String root : List.of(
                    "permissions.buy", "browse", "search", "purchase", "yours")) {
                copyMissing(defaults, yaml, root);
            }
            for (AuctionMessageKey key : AuctionMessageKey.values()) {
                if (!yaml.contains("messages." + key.path())) {
                    copyMissing(defaults, yaml, "messages." + key.path());
                }
            }
        }
        if (version < 3) {
            copyMissing(defaults, yaml, "search-input");
        }
        if (version < 14) {
            // Additive: rank holders get their own out-of-slots message rather
            // than an upsell for the rank they already own.
            copyMissing(
                    defaults,
                    yaml,
                    "messages." + AuctionMessageKey.LIMIT_REACHED_UPGRADED.path());
            for (String cue : List.of("refresh", "purchase", "claim")) {
                copyMissing(defaults, yaml, "sounds." + cue);
            }
        }
        if (version < 15) {
            copyMissing(defaults, yaml, "sounds.page-next");
            copyMissing(defaults, yaml, "sounds.page-previous");
        }
        copyMissing(defaults, yaml, "browse.listing-display");
        copyMissing(defaults, yaml, "browse.items.filler.enabled");
        copyMissing(defaults, yaml, "yours.items.filler.enabled");
        if (version < 6) {
            for (String alias : defaults.getConfigurationSection("search.aliases")
                    .getKeys(false)) {
                // Phase 5 aliases may have been deliberately removed by an owner.
                // Only the newly shipped Phase 8 follow-up catalog is additive.
                if (!LEGACY_SEARCH_ALIASES.contains(alias)) {
                    copyMissing(defaults, yaml, "search.aliases." + alias);
                }
            }
        }
        if (version < 7) {
            for (String alias : VERSION_SEVEN_SEARCH_ALIASES) {
                copyMissing(defaults, yaml, "search.aliases." + alias);
            }
        }
        if (version < 8) {
            copyMissing(defaults, yaml, "shulker-preview");
            if (LEGACY_DEFAULT_MAXIMUM_PRICE.equals(
                    yaml.getString("limits.maximum-price"))) {
                yaml.set(
                        "limits.maximum-price",
                        defaults.getString("limits.maximum-price"));
            }
        }
        if (version < 9) {
            // Only migrate the exact former shipped copy. Owner-customized
            // titles/messages remain untouched and can opt into placeholders.
            if ("<dark_gray>Auction House".equals(yaml.getString("browse.title"))) {
                yaml.set("browse.title", defaults.getString("browse.title"));
            }
            if ("<dark_gray>Your Auctions".equals(yaml.getString("yours.title"))) {
                yaml.set("yours.title", defaults.getString("yours.title"));
            }
            if ("<green>Listing cancelled. Reclaim it in Yours.".equals(
                    yaml.getString("messages.cancelled.text"))) {
                yaml.set(
                        "messages.cancelled.text",
                        defaults.getString("messages.cancelled.text"));
            }
        }
        if (version < 10) {
            copyMissing(defaults, yaml, "browse.search-none");
            // Only replace the exact previously shipped search lore. Owner
            // customizations and deliberately removed lines remain untouched.
            if (List.of("<gray>Search materials and enchantments.").equals(
                    yaml.getStringList("browse.items.search.lore"))) {
                yaml.set(
                        "browse.items.search.lore",
                        defaults.getStringList("browse.items.search.lore"));
            }
        }
        if (version < 11) {
            copyMissing(defaults, yaml, "limits.permission-overrides");
            // Move only the exact former shipped default from 5 to 6. Any
            // owner-customized listing limit remains untouched.
            if (yaml.getInt("limits.maximum-active-listings") == 5) {
                yaml.set(
                        "limits.maximum-active-listings",
                        defaults.getInt("limits.maximum-active-listings"));
            }
        }
        if (version < 12) {
            migrateLegacySound(yaml, defaults, "open", false);
            migrateLegacySound(yaml, defaults, "success", true);
            migrateLegacySound(yaml, defaults, "failure", true);
            for (String event : List.of("navigate", "search", "confirm", "cancel")) {
                copyMissing(defaults, yaml, "sounds." + event);
            }
        }
        if (version < 13) {
            migrateYoursFilter(yaml, defaults);
        }
        yaml.set("config-version", LATEST_CONFIG_VERSION);
    }

    private static void migrateYoursFilter(
            YamlConfiguration yaml,
            YamlConfiguration defaults
    ) {
        boolean formerShippedSlots = yaml.getInt("yours.slots.back") == 46
                && yaml.getInt("yours.slots.active") == 47
                && yaml.getInt("yours.slots.sold") == 48
                && yaml.getInt("yours.slots.claimable") == 49
                && yaml.getInt("yours.slots.refresh") == 50
                && yaml.getInt("yours.slots.previous") == 51
                && yaml.getInt("yours.slots.next") == 52;
        if (formerShippedSlots) {
            yaml.set("yours.slots.filter", defaults.getInt("yours.slots.filter"));
            yaml.set("yours.slots.previous", defaults.getInt("yours.slots.previous"));
            yaml.set("yours.slots.refresh", defaults.getInt("yours.slots.refresh"));
            yaml.set("yours.slots.next", defaults.getInt("yours.slots.next"));
        } else if (!yaml.contains("yours.slots.filter")) {
            int formerActive = yaml.getInt("yours.slots.active", -1);
            yaml.set(
                    "yours.slots.filter",
                    formerActive >= 45 && formerActive <= 53
                            ? formerActive : defaults.getInt("yours.slots.filter"));
        }
        copyMissing(defaults, yaml, "yours.items.filter");
    }

    private static void migrateLegacySound(
            YamlConfiguration yaml,
            YamlConfiguration defaults,
            String event,
            boolean enabled
    ) {
        String root = "sounds." + event;
        if (yaml.isString(root)) {
            String legacy = yaml.getString(root);
            yaml.set(root, null);
            yaml.set(root + ".enabled", enabled);
            yaml.set(root + ".sound", legacy);
        }
        copyMissing(defaults, yaml, root);
    }

    private static List<AuctionListingLimitOverride> listingLimitOverrides(
            YamlConfiguration yaml
    ) throws IOException {
        String root = "limits.permission-overrides";
        if (!yaml.isConfigurationSection(root)) {
            return List.of();
        }
        List<AuctionListingLimitOverride> overrides = new java.util.ArrayList<>();
        for (String id : yaml.getConfigurationSection(root).getKeys(false)) {
            String path = root + "." + id;
            try {
                overrides.add(new AuctionListingLimitOverride(
                        id,
                        requiredString(yaml, path + ".permission"),
                        requiredInt(yaml, path + ".maximum-active-listings")));
            } catch (IllegalArgumentException exception) {
                throw new IOException(
                        "Invalid auction listing-limit override: " + id,
                        exception);
            }
        }
        return List.copyOf(overrides);
    }

    private static void copyMissing(
            YamlConfiguration defaults,
            YamlConfiguration target,
            String root
    ) {
        if (!defaults.isConfigurationSection(root)) {
            if (!target.contains(root)) {
                target.set(root, defaults.get(root));
            }
            return;
        }
        for (String child : defaults.getConfigurationSection(root).getKeys(true)) {
            String path = root + "." + child;
            if (!defaults.isConfigurationSection(path) && !target.contains(path)) {
                target.set(path, defaults.get(path));
            }
        }
    }

    private static AuctionBrowseConfig browse(YamlConfiguration yaml) throws IOException {
        return new AuctionBrowseConfig(
                requiredString(yaml, "browse.title"),
                requiredInt(yaml, "browse.slots.search"),
                requiredInt(yaml, "browse.slots.filter"),
                requiredInt(yaml, "browse.slots.previous"),
                requiredInt(yaml, "browse.slots.refresh"),
                requiredInt(yaml, "browse.slots.next"),
                requiredInt(yaml, "browse.slots.yours"),
                requiredInt(yaml, "browse.slots.sell"),
                sort(requiredString(yaml, "browse.default-sort")),
                listingDisplay(yaml),
                requiredBoolean(yaml, "browse.items.filler.enabled"),
                requiredString(yaml, "browse.search-none"),
                button(yaml, "browse.items.filler"),
                button(yaml, "browse.items.search"),
                button(yaml, "browse.items.filter"),
                button(yaml, "browse.items.previous"),
                button(yaml, "browse.items.refresh"),
                button(yaml, "browse.items.next"),
                button(yaml, "browse.items.yours"),
                button(yaml, "browse.items.sell"));
    }

    private static AuctionListingDisplayConfig listingDisplay(YamlConfiguration yaml)
            throws IOException {
        String policyRaw = requiredString(
                yaml, "browse.listing-display.worth-unavailable.policy");
        AuctionWorthUnavailablePolicy policy;
        try {
            policy = AuctionWorthUnavailablePolicy.valueOf(
                    policyRaw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new IOException(
                    "Invalid browse.listing-display worth-unavailable policy.",
                    exception);
        }
        try {
            return new AuctionListingDisplayConfig(
                    optionalListingLine(
                            yaml, "browse.listing-display.lines.price"),
                    optionalListingLine(
                            yaml, "browse.listing-display.lines.seller"),
                    optionalListingLine(
                            yaml, "browse.listing-display.lines.time-left"),
                    optionalListingLine(
                            yaml, "browse.listing-display.lines.worth"),
                    requiredString(yaml, "browse.listing-display.unknown-seller"),
                    policy,
                    requiredString(
                            yaml, "browse.listing-display.worth-unavailable.text"),
                    requiredLong(
                            yaml, "browse.listing-display.countdown.refresh-ticks"),
                    requiredNonEmptyString(
                            yaml, "browse.listing-display.countdown.separator"),
                    requiredString(
                            yaml, "browse.listing-display.countdown.day-suffix"),
                    requiredString(
                            yaml, "browse.listing-display.countdown.hour-suffix"),
                    requiredString(
                            yaml, "browse.listing-display.countdown.minute-suffix"),
                    requiredString(
                            yaml, "browse.listing-display.countdown.second-suffix"));
        } catch (IllegalArgumentException exception) {
            throw new IOException(
                    "Invalid browse.listing-display configuration: "
                            + exception.getMessage(),
                    exception);
        }
    }

    private static AuctionSearchConfig search(YamlConfiguration yaml) throws IOException {
        if (!yaml.isConfigurationSection("search.aliases")) {
            throw new IOException("search.aliases must be a section.");
        }
        Map<String, String> aliases = new LinkedHashMap<>();
        for (String alias : yaml.getConfigurationSection("search.aliases").getKeys(false)) {
            String normalized = alias.toLowerCase(Locale.ROOT);
            String target = requiredString(yaml, "search.aliases." + alias)
                    .toLowerCase(Locale.ROOT);
            if (!normalized.matches("[a-z0-9_-]{1,32}")
                    || !target.matches("(?:(?:material|category|enchantment):[a-z0-9_:-]{1,64}|quantity:[1-9][0-9]{0,2})")
                    || aliases.putIfAbsent(normalized, target) != null) {
                throw new IOException("Invalid or duplicate auction search alias: " + alias);
            }
        }
        return new AuctionSearchConfig(
                requiredString(yaml, "search.title"),
                requiredInt(yaml, "search.maximum-query-length"),
                requiredInt(yaml, "search.maximum-tokens"),
                requiredInt(yaml, "search.maximum-indexed-listings"),
                requiredInt(yaml, "search.rebuild-batch-size"),
                aliases,
                button(yaml, "search.input-item"));
    }

    private static AuctionShulkerPreviewConfig shulkerPreview(YamlConfiguration yaml)
            throws IOException {
        try {
            return new AuctionShulkerPreviewConfig(
                    requiredString(yaml, "shulker-preview.title"),
                    requiredInt(yaml, "shulker-preview.back-slot"),
                    requiredBoolean(yaml, "shulker-preview.filler.enabled"),
                    button(yaml, "shulker-preview.filler"),
                    button(yaml, "shulker-preview.back"));
        } catch (IllegalArgumentException exception) {
            throw new IOException(
                    "Invalid shulker-preview configuration: " + exception.getMessage(),
                    exception);
        }
    }

    private AuctionSearchInputConfig searchInput(YamlConfiguration yaml) {
        AuctionSearchInputMode modern = inputMode(
                yaml, "search-input.modern-java", AuctionSearchInputMode.DIALOG);
        AuctionSearchInputMode bedrock = inputMode(
                yaml, "search-input.bedrock", AuctionSearchInputMode.FORM);
        AuctionSearchInputMode legacy = inputMode(
                yaml, "search-input.legacy-java", AuctionSearchInputMode.SIGN);
        AuctionSearchInputMode fallback = inputMode(
                yaml, "search-input.fallback", AuctionSearchInputMode.ANVIL);
        if (modern == AuctionSearchInputMode.FORM) {
            warnInput("modern-java cannot use FORM; using DIALOG.");
            modern = AuctionSearchInputMode.DIALOG;
        }
        if (bedrock == AuctionSearchInputMode.DIALOG) {
            warnInput("bedrock cannot use DIALOG; using FORM.");
            bedrock = AuctionSearchInputMode.FORM;
        }
        if (legacy == AuctionSearchInputMode.DIALOG
                || legacy == AuctionSearchInputMode.FORM) {
            warnInput("legacy-java cannot use DIALOG/FORM; using SIGN.");
            legacy = AuctionSearchInputMode.SIGN;
        }
        if (fallback != AuctionSearchInputMode.ANVIL) {
            warnInput("fallback must be ANVIL; using ANVIL.");
            fallback = AuctionSearchInputMode.ANVIL;
        }
        return new AuctionSearchInputConfig(
                modern,
                bedrock,
                legacy,
                fallback,
                Duration.ofSeconds(safeLong(
                        yaml, "search-input.timeout-seconds", 60, 5, 300)),
                safeInputString(
                        yaml, "search-input.dialog.title", "<dark_gray>Search Auction"),
                safeInputString(yaml, "search-input.dialog.label", "Search"),
                safeOptionalInputString(yaml, "search-input.dialog.placeholder", ""),
                safeInputString(yaml, "search-input.dialog.cancel", "<red>Cancel"),
                safeInputString(yaml, "search-input.dialog.search", "<green>Search"),
                (int) safeLong(yaml, "search-input.dialog.width", 300, 100, 1024),
                safeInputString(
                        yaml, "search-input.bedrock-form.title", "Search Auction"),
                safeInputString(yaml, "search-input.bedrock-form.label", "Search"),
                safeOptionalInputString(
                        yaml, "search-input.bedrock-form.placeholder", ""),
                safeInputString(yaml, "search-input.sign.prompt", "Enter search"),
                safeOptionalInputString(yaml, "search-input.sign.default-line", ""));
    }

    /**
     * Optional display strings with code-level defaults equal to the text that
     * used to be hardcoded. They are not shipped in auction-house.yml, so an
     * absent key is the normal case and stays silent; only a present but
     * unusable value is reported.
     */
    static AuctionUiText uiText(YamlConfiguration yaml, java.util.logging.Logger logger) {
        AuctionUiText defaults = AuctionUiText.DEFAULTS;
        return new AuctionUiText(
                optionalUiText(yaml, logger, AuctionUiText.SELECTED_MARKER_PATH,
                        defaults.selectedMarker()),
                optionalUiText(yaml, logger, AuctionUiText.UNSELECTED_MARKER_PATH,
                        defaults.unselectedMarker()),
                optionalUiText(yaml, logger, AuctionUiText.PURCHASED_CLAIM_PATH,
                        defaults.purchasedClaimLabel()),
                optionalUiText(yaml, logger, AuctionUiText.SELLER_RETURN_CLAIM_PATH,
                        defaults.sellerReturnClaimLabel()));
    }

    private static String optionalUiText(
            YamlConfiguration yaml,
            java.util.logging.Logger logger,
            String path,
            String fallback
    ) {
        if (!yaml.contains(path)) {
            return fallback;
        }
        String value = yaml.isString(path) ? yaml.getString(path) : null;
        if (value == null || value.isBlank() || value.length() > 256) {
            logger.warning(
                    "auction-house.yml " + path + " is invalid; using the built-in default.");
            return fallback;
        }
        return value;
    }

    private AuctionSearchInputMode inputMode(
            YamlConfiguration yaml,
            String path,
            AuctionSearchInputMode fallback
    ) {
        String raw = yaml.getString(path);
        if (raw == null || raw.isBlank()) {
            plugin.getLogger().warning(path + " is missing; using " + fallback + ".");
            return fallback;
        }
        try {
            return AuctionSearchInputMode.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            plugin.getLogger().warning(
                    path + " is invalid; using deterministic fallback " + fallback + ".");
            return fallback;
        }
    }

    private long safeLong(
            YamlConfiguration yaml,
            String path,
            long fallback,
            long minimum,
            long maximum
    ) {
        if ((!yaml.isLong(path) && !yaml.isInt(path))
                || yaml.getLong(path) < minimum || yaml.getLong(path) > maximum) {
            warnInput(path + " is invalid; using " + fallback + ".");
            return fallback;
        }
        return yaml.getLong(path);
    }

    private String safeInputString(
            YamlConfiguration yaml,
            String path,
            String fallback
    ) {
        String value = yaml.getString(path);
        if (value == null || value.isBlank() || value.length() > 256) {
            warnInput(path + " is invalid; using a safe runtime default.");
            return fallback;
        }
        return value;
    }

    private String safeOptionalInputString(
            YamlConfiguration yaml,
            String path,
            String fallback
    ) {
        String value = yaml.getString(path);
        if (value == null || value.length() > 256) {
            warnInput(path + " is invalid; using a safe runtime default.");
            return fallback;
        }
        return value;
    }

    private void warnInput(String warning) {
        plugin.getLogger().warning("Auction adaptive search: " + warning);
    }

    private static AuctionPurchaseGuiConfig purchase(YamlConfiguration yaml)
            throws IOException {
        return new AuctionPurchaseGuiConfig(
                requiredString(yaml, "purchase.title"),
                requiredInt(yaml, "purchase.preview-slot"),
                requiredInt(yaml, "purchase.info-slot"),
                requiredInt(yaml, "purchase.confirm-slot"),
                requiredInt(yaml, "purchase.cancel-slot"),
                button(yaml, "purchase.info-item"),
                button(yaml, "purchase.confirm-item"),
                button(yaml, "purchase.cancel-item"));
    }

    private static AuctionYoursConfig yours(YamlConfiguration yaml) throws IOException {
        return new AuctionYoursConfig(
                requiredString(yaml, "yours.title"),
                requiredInt(yaml, "yours.slots.filter"),
                requiredInt(yaml, "yours.slots.refresh"),
                requiredInt(yaml, "yours.slots.previous"),
                requiredInt(yaml, "yours.slots.next"),
                requiredBoolean(yaml, "yours.items.filler.enabled"),
                button(yaml, "yours.items.filler"),
                button(yaml, "yours.items.filter"),
                button(yaml, "yours.items.refresh"),
                button(yaml, "yours.items.previous"),
                button(yaml, "yours.items.next"));
    }

    private static AuctionListingSort sort(String raw) throws IOException {
        try {
            return AuctionListingSort.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new IOException("Invalid auction sort mode: " + raw, exception);
        }
    }

    private static AuctionButtonConfig button(YamlConfiguration yaml, String path)
            throws IOException {
        String rawMaterial = requiredString(yaml, path + ".material");
        Material material = Material.matchMaterial(rawMaterial);
        if (material == null || !material.isItem() || material.isAir()) {
            throw new IOException("Invalid auction confirmation material: " + path);
        }
        if (!yaml.isList(path + ".lore")) {
            throw new IOException("Auction confirmation lore must be a list: " + path);
        }
        try {
            return new AuctionButtonConfig(
                    material,
                    requiredString(yaml, path + ".name"),
                    yaml.getStringList(path + ".lore"));
        } catch (IllegalArgumentException exception) {
            throw new IOException("Invalid auction confirmation button: " + path, exception);
        }
    }

    private static AuctionSounds sounds(YamlConfiguration yaml) throws IOException {
        ConfiguredSound navigate = configuredSound(yaml, "sounds.navigate");
        return new AuctionSounds(
                configuredSound(yaml, "sounds.open"),
                navigate,
                configuredSound(yaml, "sounds.page-next", navigate),
                configuredSound(yaml, "sounds.page-previous", navigate),
                configuredSound(yaml, "sounds.back", navigate),
                configuredSound(yaml, "sounds.select", navigate),
                configuredSound(yaml, "sounds.filter", navigate),
                configuredSound(yaml, "sounds.refresh"),
                configuredSound(yaml, "sounds.search"),
                configuredSound(yaml, "sounds.confirm"),
                configuredSound(yaml, "sounds.cancel"),
                configuredSound(yaml, "sounds.purchase"),
                configuredSound(yaml, "sounds.claim"),
                configuredSound(yaml, "sounds.success"),
                configuredSound(yaml, "sounds.failure"));
    }

    private static ConfiguredSound configuredSound(YamlConfiguration yaml, String path)
            throws IOException {
        return ConfiguredSoundAdapter.read(yaml, path);
    }

    /**
     * Reads an optional cue, falling back to the one it was split out of.
     *
     * <p>These five all used to be {@code sounds.navigate}. An owner whose
     * auction-house.yml predates them has none of the new paths, and must keep
     * hearing exactly what they heard before rather than losing the cue or
     * failing config validation.
     */
    private static ConfiguredSound configuredSound(
            YamlConfiguration yaml,
            String path,
            ConfiguredSound fallback
    ) throws IOException {
        return yaml.contains(path) ? ConfiguredSoundAdapter.read(yaml, path) : fallback;
    }

    private AuctionMessage message(YamlConfiguration yaml, AuctionMessageKey key)
            throws IOException {
        String path = "messages." + key.path();
        if (yaml.isString(path)) {
            return new AuctionMessage(requiredString(yaml, path), key.fallback());
        }
        if (!yaml.isConfigurationSection(path)) {
            throw new IOException("Auction message must be text or text/delivery: " + path);
        }
        String text = requiredString(yaml, path + ".text");
        String raw = yaml.getString(path + ".delivery");
        if (raw == null || raw.isBlank()) {
            plugin.getLogger().warning(path + ".delivery is missing; using " + key.fallback() + ".");
            return new AuctionMessage(text, key.fallback());
        }
        try {
            return new AuctionMessage(
                    text,
                    AuctionMessageDelivery.valueOf(raw.trim().toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException exception) {
            plugin.getLogger().warning(path + ".delivery is invalid; using " + key.fallback() + ".");
            return new AuctionMessage(text, key.fallback());
        }
    }

    private static MoneyAmount amount(YamlConfiguration yaml, String path)
            throws IOException {
        String raw = requiredString(yaml, path);
        try {
            MoneyAmount amount = MoneyAmount.parse(raw);
            if (!amount.isPositive()) {
                throw new IllegalArgumentException("not positive");
            }
            return amount;
        } catch (IllegalArgumentException exception) {
            throw new IOException(path + " must be a positive exact decimal.", exception);
        }
    }

    private static boolean requiredBoolean(YamlConfiguration yaml, String path)
            throws IOException {
        if (!yaml.isBoolean(path)) {
            throw new IOException("auction-house.yml value must be boolean: " + path);
        }
        return yaml.getBoolean(path);
    }

    private static int requiredInt(YamlConfiguration yaml, String path)
            throws IOException {
        long value = requiredLong(yaml, path);
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            throw new IOException("auction-house.yml integer is out of range: " + path);
        }
        return (int) value;
    }

    private static long requiredLong(YamlConfiguration yaml, String path)
            throws IOException {
        if (!yaml.isLong(path) && !yaml.isInt(path)) {
            throw new IOException("auction-house.yml value must be an integer: " + path);
        }
        return yaml.getLong(path);
    }

    private static double requiredDouble(YamlConfiguration yaml, String path)
            throws IOException {
        if (!yaml.isDouble(path) && !yaml.isInt(path) && !yaml.isLong(path)) {
            throw new IOException("auction-house.yml value must be a number: " + path);
        }
        return yaml.getDouble(path);
    }

    private static String requiredString(YamlConfiguration yaml, String path)
            throws IOException {
        if (!yaml.isString(path)) {
            throw new IOException("auction-house.yml value must be text: " + path);
        }
        String value = yaml.getString(path);
        if (value == null || value.isBlank()) {
            throw new IOException("auction-house.yml value cannot be blank: " + path);
        }
        return value;
    }

    private static String optionalListingLine(
            YamlConfiguration yaml,
            String path
    ) throws IOException {
        if (!yaml.isString(path)) {
            throw new IOException("auction-house.yml value must be text: " + path);
        }
        String value = yaml.getString(path);
        return value == null || value.isBlank() ? "" : value;
    }

    private static String requiredNonEmptyString(
            YamlConfiguration yaml,
            String path
    ) throws IOException {
        if (!yaml.isString(path)) {
            throw new IOException("auction-house.yml value must be text: " + path);
        }
        String value = yaml.getString(path);
        if (value == null || value.isEmpty()) {
            throw new IOException("auction-house.yml value cannot be empty: " + path);
        }
        return value;
    }
}
