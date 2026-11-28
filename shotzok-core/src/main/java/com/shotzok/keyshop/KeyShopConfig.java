package com.shotzok.keyshop;

import com.shotzok.keyshop.expiry.KeyShopExpiryFormatter;
import com.shotzok.keyshop.expiry.KeyShopExpiryLineConfig;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

public final class KeyShopConfig {
    private final YamlConfiguration config;

    public KeyShopConfig(YamlConfiguration config) {
        this.config = config;
    }

    public String currency() {
        return stringValue("currency", "keys");
    }

    public int metaPriority() {
        return config.getInt("luckperms.meta-priority", 90);
    }

    public String nameColorMetaKey() {
        return stringValue("luckperms.name-color-meta-key", "shotzok-name-color");
    }

    public String activeColorPermission() {
        return stringValue("luckperms.active-color-permission", "shotzok.keyshop.active.color.");
    }

    public String activeSuffixPermission() {
        return stringValue("luckperms.active-suffix-permission", "shotzok.keyshop.active.suffix.");
    }

    public boolean timedKeyRewardEnabled() {
        return bool("timed-key-reward.enabled", true);
    }

    public String timedKeyRewardPermission() {
        return stringValue("timed-key-reward.permission", "shotzokcore.keyshop.minute-key");
    }

    public int timedKeyRewardIntervalSeconds() {
        return Math.max(1, integer("timed-key-reward.interval-seconds", 60));
    }

    public double timedKeyRewardAmount() {
        return Math.max(0D, decimal("timed-key-reward.amount", 1D));
    }

    public boolean canonicalPresentation() {
        return config.isString("messages.purchased.delivery");
    }

    /**
     * The countdown line shown on gear bought with {@code expires-after-hours}.
     *
     * <p>A format the owner has broken (no {@code %time%}, or absurdly long)
     * falls back to the shipped default rather than taking the packet module
     * down, matching how every other value in this class behaves. The caller
     * reports the substitution; see {@link #expiryLineFormatConfigured()}.
     */
    public KeyShopExpiryLineConfig expiryLine() {
        boolean enabled = bool("timed-gear.expiry-line.enabled", true);
        KeyShopExpiryLineConfig fallback = KeyShopExpiryLineConfig.defaults();
        String format = expiryLineFormatConfigured();
        String blockFormat = blockLineFormatConfigured();
        KeyShopExpiryFormatter.Units units = expiryUnits();
        try {
            return new KeyShopExpiryLineConfig(enabled, format, blockFormat, units);
        } catch (IllegalArgumentException exception) {
            // Each line falls back on its own, so one broken format does not
            // silently take the other one down with it.
            String safeFormat = format;
            try {
                new KeyShopExpiryLineConfig(enabled, format, fallback.blockFormat());
            } catch (IllegalArgumentException broken) {
                safeFormat = fallback.format();
            }
            String safeBlockFormat = blockFormat;
            try {
                new KeyShopExpiryLineConfig(enabled, fallback.format(), blockFormat);
            } catch (IllegalArgumentException broken) {
                safeBlockFormat = fallback.blockFormat();
            }
            return new KeyShopExpiryLineConfig(enabled, safeFormat, safeBlockFormat, units);
        }
    }

    /** The raw configured format, so a caller can tell a fallback happened. */
    public String expiryLineFormatConfigured() {
        return stringValue(
                "timed-gear.expiry-line.format",
                KeyShopExpiryLineConfig.defaults().format());
    }

    /** The raw configured remaining-blocks format, for the same reason. */
    public String blockLineFormatConfigured() {
        return stringValue(
                "timed-gear.block-line.format",
                KeyShopExpiryLineConfig.defaults().blockFormat());
    }

    /**
     * The unit suffixes of the countdown, {@code timed-gear.expiry-line.units}
     * {@code .day/.hour/.minute/.second}; each falls back to the shipped
     * {@code d/h/m/s} on its own.
     */
    public KeyShopExpiryFormatter.Units expiryUnits() {
        KeyShopExpiryFormatter.Units defaults = KeyShopExpiryFormatter.Units.DEFAULT;
        String root = "timed-gear.expiry-line.units.";
        return new KeyShopExpiryFormatter.Units(
                stringValue(root + "day", defaults.day()),
                stringValue(root + "hour", defaults.hour()),
                stringValue(root + "minute", defaults.minute()),
                stringValue(root + "second", defaults.second()));
    }

    public String string(String path, String fallback) {
        return stringValue(path, fallback);
    }

    public List<String> stringList(String path) {
        return config.getStringList(path);
    }

    public boolean bool(String path, boolean fallback) {
        return config.getBoolean(path, fallback);
    }

    public int integer(String path, int fallback) {
        return config.getInt(path, fallback);
    }

    public double decimal(String path, double fallback) {
        return config.getDouble(path, fallback);
    }

    public Material material(String path, Material fallback) {
        return materialValue(stringValue(path, fallback.name()), fallback);
    }

    public List<KeyShopItem> colors() {
        return items("colors", KeyShopCategory.COLOR);
    }

    public List<KeyShopItem> suffixes() {
        return items("suffixes", KeyShopCategory.SUFFIX);
    }

    public List<KeyShopItem> gear() {
        return items("gear", KeyShopCategory.GEAR);
    }

    public List<KeyShopItem> featured() {
        List<KeyShopItem> items = new ArrayList<>();
        items.addAll(colors().stream().filter(KeyShopItem::featured).toList());
        items.addAll(suffixes().stream().filter(KeyShopItem::featured).toList());
        items.addAll(gear().stream().filter(KeyShopItem::featured).toList());
        return items;
    }

    private List<KeyShopItem> items(String path, KeyShopCategory category) {
        ConfigurationSection section = config.getConfigurationSection(path);
        if (section == null) {
            return List.of();
        }
        List<KeyShopItem> items = new ArrayList<>();
        int index = 0;
        for (String id : section.getKeys(false)) {
            String itemPath = path + "." + id;
            Material material = materialValue(
                    stringValue(itemPath + ".material", Material.NAME_TAG.name()),
                    Material.NAME_TAG);
            Map<String, Integer> enchantments = enchantments(
                    itemPath + ".enchantments");
            KeyShopArmorTrimSpec armorTrim = armorTrim(itemPath + ".trim");
            List<String> commands = config.getStringList(itemPath + ".commands");
            List<String> itemLore = config.getStringList(itemPath + ".item-lore");
            boolean hideEnchantments = config.getBoolean(
                    itemPath + ".hide-enchantments", false);
            int expiresAfterHours = Math.max(0, config.getInt(
                    itemPath + ".expires-after-hours", 0));
            int expiresAfterBlocks = Math.max(0, config.getInt(
                    itemPath + ".expires-after-blocks", 0));
            int amount = Math.max(1, config.getInt(itemPath + ".amount", 1));
            boolean safeVanillaDefault = category == KeyShopCategory.GEAR
                    && stackableMaterial(material, amount)
                    && enchantments.isEmpty()
                    && !armorTrim.configured()
                    && commands.isEmpty()
                    && itemLore.isEmpty()
                    && !hideEnchantments
                    && expiresAfterHours == 0
                    && expiresAfterBlocks == 0;
            items.add(new KeyShopItem(
                    category,
                    id,
                    stringValue(itemPath + ".name", id),
                    material,
                    Math.max(0D, config.getDouble(itemPath + ".price", 0D)),
                    stringValue(itemPath + ".value", ""),
                    stringValue(itemPath + ".permission", "shotzok.keyshop." + category.name().toLowerCase() + "." + id),
                    config.getInt(itemPath + ".slot", fallbackShopSlot(index++)),
                    config.getBoolean(itemPath + ".featured", false),
                    config.getBoolean(itemPath + ".still-buyable", true),
                    amount,
                    enchantments,
                    armorTrim,
                    commands,
                    itemLore,
                    hideEnchantments,
                    expiresAfterHours,
                    expiresAfterBlocks,
                    config.getBoolean(
                            itemPath + ".stack-with-vanilla",
                            safeVanillaDefault)
            ));
        }
        return items;
    }

    static boolean stackableMaterial(Material material, int amount) {
        int maximum = material.getMaxStackSize();
        // Paper's pure unit-test registry has no item data and reports zero.
        // A live server always supplies a positive maximum; the amount guard
        // keeps legacy inference limited to actual multi-item commodities when
        // registry data is unavailable.
        return maximum > 1 || (maximum == 0 && amount > 1);
    }

    private Map<String, Integer> enchantments(String path) {
        ConfigurationSection section = config.getConfigurationSection(path);
        if (section == null) {
            return Map.of();
        }
        Map<String, Integer> enchantments = new LinkedHashMap<>();
        for (String key : section.getKeys(false)) {
            int level = section.getInt(key, 0);
            if (level > 0) {
                enchantments.put(key, level);
            }
        }
        return enchantments;
    }

    private KeyShopArmorTrimSpec armorTrim(String path) {
        if (!config.contains(path)) {
            return KeyShopArmorTrimSpec.none();
        }
        ConfigurationSection section = config.getConfigurationSection(path);
        if (section == null) {
            // Preserve the fact that malformed owner input was present so the
            // secure item builder rejects it instead of silently ignoring it.
            return new KeyShopArmorTrimSpec("__invalid_config__", "");
        }
        return new KeyShopArmorTrimSpec(
                stringValue(path + ".pattern", ""),
                stringValue(path + ".material", ""));
    }

    private int fallbackShopSlot(int index) {
        List<Integer> slots = config.getIntegerList("category-menu.item-slots");
        if (!slots.isEmpty() && index < slots.size()) {
            return slots.get(index);
        }
        return 10 + index;
    }

    private Material materialValue(String raw, Material fallback) {
        Material material = Material.matchMaterial(raw == null ? "" : raw);
        return material == null ? fallback : material;
    }

    private String stringValue(String path, String fallback) {
        Object value = config.get(path);
        return value instanceof String string ? string : fallback;
    }
}
