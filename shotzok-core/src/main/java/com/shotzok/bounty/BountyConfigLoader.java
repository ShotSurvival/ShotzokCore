package com.shotzok.bounty;

import com.shotzok.core.OwnerConfigLoader;
import com.shotzok.core.OwnerConfigProfile;
import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.sound.ConfiguredSound;
import com.shotzok.core.sound.ConfiguredSoundAdapter;
import com.shotzok.economy.auction.AuctionButtonConfig;
import com.shotzok.economy.auction.AuctionMessage;
import com.shotzok.economy.auction.AuctionMessageDelivery;
import com.shotzok.economy.auction.AuctionSearchInputConfig;
import com.shotzok.economy.auction.AuctionSearchInputMode;
import com.shotzok.economy.money.CompactMoneyParser;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.config.MoneyConfig;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Loads and validates {@code bounties.yml}.
 *
 * <p>Validation is strict and fails closed: an invalid financial or layout value leaves
 * Bounties disabled rather than guessing, and never takes Money, Auction, Sell or the rest
 * of ShotzokCore down with it. Migration is additive only — missing safe defaults are added,
 * a backup is written first, and an entry the owner deliberately removed is never restored.</p>
 */
public final class BountyConfigLoader {
    public static final String RESOURCE_NAME = "bounties.yml";
    static final int LATEST_CONFIG_VERSION = 2;
    private static final int ACCIDENTALLY_RELEASED_CONFIG_VERSION = 3;

    private final Path file;
    private final OwnerConfigLoader configLoader;

    public BountyConfigLoader(ShotzokCorePlugin plugin) {
        this.file = plugin.getDataFolder().toPath().resolve(RESOURCE_NAME);
        this.configLoader = new OwnerConfigLoader(
                plugin,
                OwnerConfigProfile.BOUNTIES,
                BountyConfigLoader::migrate);
    }

    public Path file() {
        return file;
    }

    /**
     * Loads the configuration and cross-validates it against the authoritative Money limits.
     *
     * <p>A bounty aggregate accumulates, so an aggregate ceiling above the Money transaction
     * or balance ceiling would let players fund a bounty that can never be paid out. That is
     * refused here rather than discovered at settlement time.</p>
     */
    public BountyConfig load(MoneyConfig money) throws IOException {
        Objects.requireNonNull(money, "money");
        return configLoader.loadInitialValidated(yaml -> parse(yaml, money));
    }

    public BountyConfig load() throws IOException {
        return configLoader.loadInitialValidated(yaml -> parse(yaml, null));
    }

    private BountyConfig parse(YamlConfiguration yaml, MoneyConfig money)
            throws IOException {
        BountyConfig config = parse(yaml);
        if (money == null) {
            return config;
        }
        MoneyAmount aggregate = config.limits().maximumAggregate();
        if (aggregate.compareTo(money.maximumTransaction()) > 0) {
            throw new IOException("bounties.yml limits.maximum-aggregate ("
                    + aggregate.format() + ") exceeds the Money maximum-transaction ("
                    + money.maximumTransaction().format() + "); such a bounty could never"
                    + " be paid out.");
        }
        if (aggregate.compareTo(money.maximumBalance()) > 0) {
            throw new IOException("bounties.yml limits.maximum-aggregate ("
                    + aggregate.format() + ") exceeds the Money maximum-balance ("
                    + money.maximumBalance().format() + "); such a bounty could never"
                    + " be received.");
        }
        return config;
    }

    private static BountyConfig parse(YamlConfiguration yaml) throws IOException {
        EnumMap<BountyMessageKey, AuctionMessage> messages =
                new EnumMap<>(BountyMessageKey.class);
        for (BountyMessageKey key : BountyMessageKey.values()) {
            messages.put(key, message(yaml, key));
        }
        try {
            return new BountyConfig(
                    bool(yaml, "enabled"),
                    text(yaml, "permissions.use"),
                    text(yaml, "permissions.add"),
                    limits(yaml),
                    policy(yaml),
                    sort(yaml, "gui.default-sort"),
                    bool(yaml, "head-opens-add-flow"),
                    bool(yaml, "notifications.broadcast-placements"),
                    bool(yaml, "notifications.broadcast-payouts"),
                    bool(yaml, "notifications.notify-target"),
                    bool(yaml, "notifications.notify-victim"),
                    text(yaml, "currency-symbol"),
                    gui(yaml),
                    searchInput(yaml),
                    addInput(yaml),
                    sounds(yaml),
                    messages);
        } catch (IllegalArgumentException exception) {
            throw new IOException("Invalid bounties.yml: " + exception.getMessage(), exception);
        }
    }

    // -------------------------------------------------------------------------------------
    // Sections
    // -------------------------------------------------------------------------------------

    private static BountyLimits limits(YamlConfiguration yaml) throws IOException {
        return new BountyLimits(
                money(yaml, "limits.minimum-contribution"),
                money(yaml, "limits.maximum-contribution"),
                money(yaml, "limits.maximum-aggregate"),
                integer(yaml, "limits.maximum-indexed-bounties"),
                integer(yaml, "limits.maximum-query-length"));
    }

    private static BountyPolicy policy(YamlConfiguration yaml) throws IOException {
        return new BountyPolicy(
                bool(yaml, "policy.allow-self-claim"),
                bool(yaml, "policy.allow-alt-claims"),
                bool(yaml, "policy.no-killer-pays-victim"),
                Duration.ofSeconds(integer(yaml, "policy.last-attacker-window-seconds")),
                bool(yaml, "policy.attribution.direct"),
                bool(yaml, "policy.attribution.projectiles"),
                bool(yaml, "policy.attribution.indirect"));
    }

    private static BountyGuiConfig gui(YamlConfiguration yaml) throws IOException {
        Material head = material(yaml, "gui.head.material");
        if (!yaml.isList("gui.head.lore")) {
            throw new IOException("bounties.yml gui.head.lore must be a list.");
        }
        return new BountyGuiConfig(
                text(yaml, "gui.title"),
                integer(yaml, "gui.slots.filter"),
                integer(yaml, "gui.slots.search"),
                integer(yaml, "gui.slots.previous"),
                integer(yaml, "gui.slots.refresh"),
                integer(yaml, "gui.slots.next"),
                integer(yaml, "gui.slots.add"),
                bool(yaml, "gui.filler.enabled"),
                optionalText(yaml, "gui.search-none"),
                optionalText(yaml, "gui.selected-marker"),
                optionalText(yaml, "gui.unselected-marker"),
                head,
                text(yaml, "gui.head.name"),
                yaml.getStringList("gui.head.lore"),
                button(yaml, "gui.filler"),
                button(yaml, "gui.filter"),
                button(yaml, "gui.search"),
                button(yaml, "gui.previous"),
                button(yaml, "gui.refresh"),
                button(yaml, "gui.next"),
                button(yaml, "gui.add"));
    }

    private static AuctionSearchInputConfig searchInput(YamlConfiguration yaml)
            throws IOException {
        return new AuctionSearchInputConfig(
                mode(yaml, "search-input.modern-java"),
                mode(yaml, "search-input.bedrock"),
                mode(yaml, "search-input.legacy-java"),
                mode(yaml, "search-input.fallback"),
                Duration.ofSeconds(integer(yaml, "search-input.timeout-seconds")),
                text(yaml, "search-input.dialog-title"),
                text(yaml, "search-input.dialog-label"),
                optionalText(yaml, "search-input.dialog-placeholder"),
                text(yaml, "search-input.dialog-cancel"),
                text(yaml, "search-input.dialog-search"),
                integer(yaml, "search-input.dialog-width"),
                text(yaml, "search-input.bedrock-title"),
                text(yaml, "search-input.bedrock-label"),
                optionalText(yaml, "search-input.bedrock-placeholder"),
                text(yaml, "search-input.sign-prompt"),
                optionalText(yaml, "search-input.sign-default"));
    }

    private static BountyAddInputConfig addInput(YamlConfiguration yaml) throws IOException {
        return new BountyAddInputConfig(
                mode(yaml, "add-input.modern-java"),
                mode(yaml, "add-input.bedrock"),
                mode(yaml, "add-input.legacy-java"),
                mode(yaml, "add-input.fallback"),
                Duration.ofSeconds(integer(yaml, "add-input.timeout-seconds")),
                text(yaml, "add-input.dialog-title"),
                text(yaml, "add-input.dialog-player-label"),
                optionalText(yaml, "add-input.dialog-player-placeholder"),
                text(yaml, "add-input.dialog-amount-label"),
                optionalText(yaml, "add-input.dialog-amount-placeholder"),
                text(yaml, "add-input.dialog-confirm"),
                text(yaml, "add-input.dialog-cancel"),
                integer(yaml, "add-input.dialog-width"),
                text(yaml, "add-input.bedrock-title"),
                text(yaml, "add-input.bedrock-player-label"),
                optionalText(yaml, "add-input.bedrock-player-placeholder"),
                text(yaml, "add-input.bedrock-amount-label"),
                optionalText(yaml, "add-input.bedrock-amount-placeholder"),
                text(yaml, "add-input.sign-player-prompt"),
                text(yaml, "add-input.sign-amount-prompt"),
                text(yaml, "add-input.anvil-player-title"),
                text(yaml, "add-input.anvil-amount-title"),
                text(yaml, "add-input.confirm-title"),
                integer(yaml, "add-input.slots.confirm"),
                integer(yaml, "add-input.slots.cancel"),
                button(yaml, "add-input.confirm"),
                button(yaml, "add-input.cancel"),
                button(yaml, "add-input.summary"),
                integer(yaml, "add-input.slots.summary"));
    }

    static BountySounds sounds(YamlConfiguration yaml) throws IOException {
        ConfiguredSound navigate = configuredSound(yaml, "sounds.navigate");
        return new BountySounds(
                configuredSound(yaml, "sounds.open"),
                navigate,
                configuredSound(yaml, "sounds.page-next", navigate),
                configuredSound(yaml, "sounds.page-previous", navigate),
                configuredSound(yaml, "sounds.select", navigate),
                configuredSound(yaml, "sounds.filter", navigate),
                configuredSound(yaml, "sounds.refresh", navigate),
                configuredSound(yaml, "sounds.search"),
                configuredSound(yaml, "sounds.confirm"),
                configuredSound(yaml, "sounds.cancel"),
                configuredSound(yaml, "sounds.success"),
                configuredSound(yaml, "sounds.failure"),
                configuredSound(yaml, "sounds.payout"));
    }

    private static ConfiguredSound configuredSound(
            YamlConfiguration yaml,
            String path,
            ConfiguredSound fallback
    ) throws IOException {
        return yaml.contains(path)
                ? ConfiguredSoundAdapter.read(yaml, path)
                : fallback;
    }

    // -------------------------------------------------------------------------------------
    // Migration
    // -------------------------------------------------------------------------------------

    /**
     * Upgrades an older {@code bounties.yml} exactly once.
     *
     * <p>Only leaves that are entirely absent are added, so customised owner text and layout
     * survive untouched and a deliberately deleted entry is never resurrected.</p>
     */
    static void migrate(
            YamlConfiguration yaml,
            YamlConfiguration defaults
    ) throws IOException {
        int version = yaml.isInt("config-version") ? yaml.getInt("config-version") : 1;
        // A previously published JAR bumped Bounties to v3 solely to add the
        // optional directional sound leaves. Current decoding already falls
        // back to navigate when those leaves are absent, so accept that exact
        // released marker without rewriting the owner's file.
        if (version == ACCIDENTALLY_RELEASED_CONFIG_VERSION) {
            return;
        }
        if (version > LATEST_CONFIG_VERSION || version < 1) {
            throw new IOException("Unsupported bounties.yml config-version: " + version);
        }
        if (version == LATEST_CONFIG_VERSION) {
            return;
        }

        if (version < 2) {
            copyMissing(defaults, yaml, "sounds");
        }
        if (version < 3) {
            copyMissing(defaults, yaml, "sounds.page-next");
            copyMissing(defaults, yaml, "sounds.page-previous");
        }
        yaml.set("config-version", LATEST_CONFIG_VERSION);
    }

    /** Adds only leaves that are entirely absent from {@code target}. */
    static void copyMissing(YamlConfiguration defaults, YamlConfiguration target, String root) {
        if (!defaults.isConfigurationSection(root)) {
            if (!target.contains(root)) {
                target.set(root, defaults.get(root));
            }
            return;
        }
        ConfigurationSection section = defaults.getConfigurationSection(root);
        if (section == null) {
            return;
        }
        for (String child : section.getKeys(true)) {
            String path = root + "." + child;
            if (!defaults.isConfigurationSection(path) && !target.contains(path)) {
                target.set(path, defaults.get(path));
            }
        }
    }

    // -------------------------------------------------------------------------------------
    // Typed accessors
    // -------------------------------------------------------------------------------------

    private static AuctionMessage message(YamlConfiguration yaml, BountyMessageKey key)
            throws IOException {
        String root = "messages." + key.path();
        if (yaml.isString(root)) {
            return new AuctionMessage(text(yaml, root), key.fallback());
        }
        if (!yaml.isConfigurationSection(root)) {
            throw new IOException("Bounty message must be text or text/delivery: " + root);
        }
        String value = text(yaml, root + ".text");
        String raw = yaml.getString(root + ".delivery");
        if (raw == null || raw.isBlank()) {
            throw new IOException("Bounty message delivery is missing: " + root);
        }
        try {
            return new AuctionMessage(
                    value,
                    AuctionMessageDelivery.valueOf(raw.trim().toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException exception) {
            throw new IOException("Invalid Bounty message delivery: " + root, exception);
        }
    }

    private static AuctionButtonConfig button(YamlConfiguration yaml, String root)
            throws IOException {
        if (!yaml.isList(root + ".lore")) {
            throw new IOException("Bounty GUI lore must be a list: " + root);
        }
        return new AuctionButtonConfig(
                material(yaml, root + ".material"),
                text(yaml, root + ".name"),
                yaml.getStringList(root + ".lore"));
    }

    private static Material material(YamlConfiguration yaml, String path) throws IOException {
        Material material = Material.matchMaterial(text(yaml, path));
        if (material == null) {
            throw new IOException("Unknown Bounty GUI material: " + path);
        }
        return material;
    }

    private static BountySort sort(YamlConfiguration yaml, String path) throws IOException {
        try {
            return BountySort.valueOf(text(yaml, path).trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new IOException("Invalid Bounty sort: " + path, exception);
        }
    }

    private static AuctionSearchInputMode mode(YamlConfiguration yaml, String path)
            throws IOException {
        try {
            return AuctionSearchInputMode.valueOf(text(yaml, path).trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new IOException("Invalid Bounty input mode: " + path, exception);
        }
    }

    private static ConfiguredSound configuredSound(YamlConfiguration yaml, String path)
            throws IOException {
        return ConfiguredSoundAdapter.read(yaml, path);
    }

    private static MoneyAmount money(YamlConfiguration yaml, String path) throws IOException {
        String configured = yaml.isString(path)
                ? yaml.getString(path)
                : yaml.isInt(path) || yaml.isLong(path) ? String.valueOf(yaml.get(path)) : null;
        if (configured == null || configured.isBlank()) {
            throw new IOException("Bounty money value must be text or a whole number: " + path);
        }
        try {
            return CompactMoneyParser.parsePositive(configured.trim());
        } catch (IllegalArgumentException exception) {
            throw new IOException("Invalid Bounty money value: " + path, exception);
        }
    }

    private static boolean bool(YamlConfiguration yaml, String path) throws IOException {
        if (!yaml.isBoolean(path)) {
            throw new IOException("Bounty config value must be boolean: " + path);
        }
        return yaml.getBoolean(path);
    }

    private static int integer(YamlConfiguration yaml, String path) throws IOException {
        if (!yaml.isInt(path)) {
            throw new IOException("Bounty config value must be an integer: " + path);
        }
        return yaml.getInt(path);
    }

    private static double decimal(YamlConfiguration yaml, String path) throws IOException {
        if (!yaml.isDouble(path) && !yaml.isInt(path) && !yaml.isLong(path)) {
            throw new IOException("Bounty config value must be a number: " + path);
        }
        return yaml.getDouble(path);
    }

    private static String text(YamlConfiguration yaml, String path) throws IOException {
        if (!yaml.isString(path) || yaml.getString(path).isBlank()) {
            throw new IOException("Bounty config value must be nonblank text: " + path);
        }
        return yaml.getString(path);
    }

    private static String optionalText(YamlConfiguration yaml, String path) throws IOException {
        if (!yaml.isString(path)) {
            throw new IOException("Bounty config value must be text: " + path);
        }
        return yaml.getString(path);
    }

    /** Exposed so tests can assert the shipped resource stays loadable. */
    static List<String> requiredSections() {
        return List.of(
                "permissions", "limits", "policy", "notifications",
                "gui", "search-input", "add-input", "sounds", "messages");
    }
}
