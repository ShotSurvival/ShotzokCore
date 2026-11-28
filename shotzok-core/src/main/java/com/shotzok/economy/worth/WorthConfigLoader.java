package com.shotzok.economy.worth;

import com.shotzok.core.OwnerConfigLoader;
import com.shotzok.core.OwnerConfigProfile;
import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.sound.ConfiguredSound;
import com.shotzok.core.sound.ConfiguredSoundAdapter;
import com.shotzok.economy.auction.AuctionButtonConfig;
import com.shotzok.economy.auction.AuctionMessageDelivery;
import com.shotzok.economy.auction.AuctionSearchInputConfig;
import com.shotzok.economy.auction.AuctionSearchInputMode;
import java.io.IOException;
import java.time.Duration;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;

final class WorthConfigLoader {
    static final String RESOURCE_NAME = "worth.yml";
    static final int LATEST_CONFIG_VERSION = 2;
    private static final int ACCIDENTALLY_RELEASED_CONFIG_VERSION = 3;
    private final OwnerConfigLoader configLoader;

    WorthConfigLoader(ShotzokCorePlugin plugin) {
        this.configLoader = new OwnerConfigLoader(
                plugin,
                OwnerConfigProfile.WORTH,
                WorthConfigLoader::migrate);
    }

    WorthConfig load() throws IOException {
        return configLoader.loadInitialValidated(WorthConfigLoader::parse);
    }

    private static WorthConfig parse(YamlConfiguration yaml) throws IOException {
        EnumMap<WorthMessageKey, WorthMessage> messages =
                new EnumMap<>(WorthMessageKey.class);
        for (WorthMessageKey key : WorthMessageKey.values()) {
            messages.put(key, message(yaml, key));
        }
        try {
            return new WorthConfig(
                    bool(yaml, "enabled"),
                    text(yaml, "permission"),
                    integer(yaml, "search.maximum-query-length"),
                    aliases(yaml),
                    gui(yaml),
                    searchInput(yaml),
                    sounds(yaml),
                    messages);
        } catch (IllegalArgumentException exception) {
            throw new IOException("Invalid worth.yml: " + exception.getMessage(), exception);
        }
    }

    static WorthSounds sounds(YamlConfiguration yaml) throws IOException {
        ConfiguredSound navigate = configuredSound(yaml, "sounds.navigate");
        return new WorthSounds(
                configuredSound(yaml, "sounds.open"),
                navigate,
                configuredSound(yaml, "sounds.page-next", navigate),
                configuredSound(yaml, "sounds.page-previous", navigate),
                configuredSound(yaml, "sounds.filter", navigate),
                configuredSound(yaml, "sounds.sort", navigate),
                configuredSound(yaml, "sounds.refresh", navigate),
                configuredSound(yaml, "sounds.back", navigate),
                configuredSound(yaml, "sounds.search"),
                configuredSound(yaml, "sounds.success"),
                configuredSound(yaml, "sounds.failure"));
    }

    private static ConfiguredSound configuredSound(YamlConfiguration yaml, String path)
            throws IOException {
        return ConfiguredSoundAdapter.read(yaml, path);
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

    static void migrate(
            YamlConfiguration yaml,
            YamlConfiguration defaults
    ) throws IOException {
        int version = yaml.isInt("config-version") ? yaml.getInt("config-version") : 1;
        // A previously published JAR bumped Worth to v3 solely to add the
        // optional directional sound leaves. Current decoding already falls
        // back to navigate when those leaves are absent, so accept that exact
        // released marker without rewriting the owner's file.
        if (version == ACCIDENTALLY_RELEASED_CONFIG_VERSION) {
            return;
        }
        if (version < 1 || version > LATEST_CONFIG_VERSION) {
            throw new IOException("Unsupported worth.yml config-version: " + version);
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

    static WorthGuiConfig gui(YamlConfiguration yaml) throws IOException {
        return new WorthGuiConfig(
                text(yaml, "gui.title"),
                integer(yaml, "gui.slots.search"),
                integer(yaml, "gui.slots.filter"),
                integer(yaml, "gui.slots.previous"),
                integer(yaml, "gui.slots.refresh"),
                integer(yaml, "gui.slots.next"),
                integer(yaml, "gui.slots.sort"),
                bool(yaml, "gui.items.filler.enabled"),
                text(yaml, "gui.search-none"),
                text(yaml, "gui.price-lore"),
                button(yaml, "gui.items.filler"),
                button(yaml, "gui.items.search"),
                button(yaml, "gui.items.filter"),
                button(yaml, "gui.items.previous"),
                button(yaml, "gui.items.refresh"),
                button(yaml, "gui.items.next"),
                button(yaml, "gui.items.sort"),
                optionalText(yaml, "gui.search-placeholder",
                        WorthGuiConfig.DEFAULT_SEARCH_PLACEHOLDER),
                optionalText(yaml, "gui.marks.selected",
                        WorthGuiConfig.DEFAULT_SELECTED_MARK),
                optionalText(yaml, "gui.marks.unselected",
                        WorthGuiConfig.DEFAULT_UNSELECTED_MARK));
    }

    private static Map<String, Material> aliases(YamlConfiguration yaml) throws IOException {
        if (!yaml.isConfigurationSection("search.aliases")) {
            throw new IOException("worth.yml search.aliases must be a section.");
        }
        Map<String, Material> result = new LinkedHashMap<>();
        for (String key : yaml.getConfigurationSection("search.aliases").getKeys(false)) {
            String alias = normalize(key);
            String target = text(yaml, "search.aliases." + key)
                    .trim().toUpperCase(Locale.ROOT);
            Material material = Material.matchMaterial(target);
            if (alias.isBlank() || alias.length() > 64 || material == null
                    || !material.isItem() || material.isAir()
                    || result.putIfAbsent(alias, material) != null) {
                throw new IOException("Invalid or duplicate Worth alias: " + key);
            }
        }
        return Map.copyOf(result);
    }

    private static AuctionSearchInputConfig searchInput(YamlConfiguration yaml)
            throws IOException {
        return new AuctionSearchInputConfig(
                mode(yaml, "search-input.modern-java"),
                mode(yaml, "search-input.bedrock"),
                mode(yaml, "search-input.legacy-java"),
                mode(yaml, "search-input.fallback"),
                Duration.ofSeconds(integer(yaml, "search-input.timeout-seconds")),
                text(yaml, "search-input.dialog.title"),
                text(yaml, "search-input.dialog.label"),
                optionalText(yaml, "search-input.dialog.placeholder"),
                text(yaml, "search-input.dialog.cancel"),
                text(yaml, "search-input.dialog.search"),
                integer(yaml, "search-input.dialog.width"),
                text(yaml, "search-input.bedrock-form.title"),
                text(yaml, "search-input.bedrock-form.label"),
                optionalText(yaml, "search-input.bedrock-form.placeholder"),
                text(yaml, "search-input.sign.prompt"),
                optionalText(yaml, "search-input.sign.default-line"));
    }

    private static AuctionSearchInputMode mode(YamlConfiguration yaml, String path)
            throws IOException {
        try {
            return AuctionSearchInputMode.valueOf(text(yaml, path)
                    .trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new IOException("Invalid Worth search input mode: " + path, exception);
        }
    }

    private static WorthMessage message(YamlConfiguration yaml, WorthMessageKey key)
            throws IOException {
        String root = "messages." + key.path();
        AuctionMessageDelivery delivery;
        try {
            delivery = AuctionMessageDelivery.valueOf(
                    text(yaml, root + ".delivery").trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new IOException("Invalid Worth message delivery: " + root, exception);
        }
        return new WorthMessage(text(yaml, root + ".text"), delivery);
    }

    private static AuctionButtonConfig button(YamlConfiguration yaml, String root)
            throws IOException {
        Material material = Material.matchMaterial(text(yaml, root + ".material"));
        if (material == null) {
            throw new IOException("Unknown Worth GUI material: " + root);
        }
        if (!yaml.isList(root + ".lore")) {
            throw new IOException("Worth GUI lore must be a list: " + root);
        }
        List<String> lore = yaml.getStringList(root + ".lore");
        return new AuctionButtonConfig(material, text(yaml, root + ".name"), lore);
    }

    private static boolean bool(YamlConfiguration yaml, String path) throws IOException {
        if (!yaml.isBoolean(path)) {
            throw new IOException("Worth config value must be boolean: " + path);
        }
        return yaml.getBoolean(path);
    }

    private static int integer(YamlConfiguration yaml, String path) throws IOException {
        if (!yaml.isInt(path)) {
            throw new IOException("Worth config value must be an integer: " + path);
        }
        return yaml.getInt(path);
    }

    private static double decimal(YamlConfiguration yaml, String path) throws IOException {
        if (!yaml.isDouble(path) && !yaml.isInt(path) && !yaml.isLong(path)) {
            throw new IOException("Worth config value must be a number: " + path);
        }
        return yaml.getDouble(path);
    }

    private static String text(YamlConfiguration yaml, String path) throws IOException {
        if (!yaml.isString(path) || yaml.getString(path).isBlank()) {
            throw new IOException("Worth config value must be nonblank text: " + path);
        }
        return yaml.getString(path);
    }

    private static String optionalText(YamlConfiguration yaml, String path) throws IOException {
        if (!yaml.isString(path)) {
            throw new IOException("Worth config value must be text: " + path);
        }
        return yaml.getString(path);
    }

    /**
     * An optional leaf that is not shipped in worth.yml: absent keeps the
     * code default (today's hardcoded text), so no owner file needs editing.
     */
    static String optionalText(YamlConfiguration yaml, String path, String fallback)
            throws IOException {
        if (!yaml.contains(path)) {
            return fallback;
        }
        if (!yaml.isString(path)) {
            throw new IOException("Worth config value must be text: " + path);
        }
        return yaml.getString(path);
    }

    static String normalize(String input) {
        return input == null ? "" : input.trim().toLowerCase(Locale.ROOT)
                .replace('_', ' ').replace('-', ' ').replaceAll("\\s+", " ");
    }
}
