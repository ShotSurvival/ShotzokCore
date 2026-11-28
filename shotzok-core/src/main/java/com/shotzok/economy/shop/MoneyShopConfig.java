package com.shotzok.economy.shop;

import com.shotzok.core.message.ConfiguredMessage;
import com.shotzok.core.message.ConfiguredMessageAdapter;
import com.shotzok.core.message.MessageDelivery;
import com.shotzok.core.sound.ConfiguredSound;
import com.shotzok.core.sound.ConfiguredSoundAdapter;
import com.shotzok.economy.money.MoneyAmount;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;

record MoneyShopConfig(boolean enabled, String permission, String reloadPermission, String currencySymbol,
                       String hubTitle, Button keyShop, Button moneyShop,
                       String catalogueTitle, Button back, String priceLore, List<Product> products,
                       String purchaseTitle, int productSlot, Button cancel, Button buy,
                       Button increase, Button decrease, List<Step> steps,
                       Map<String, ConfiguredMessage> messages, Map<String, ConfiguredSound> sounds) {
    static final int SIZE = 27;
    static final List<Integer> DELTAS = List.of(1, 8, 16, 32);
    static final List<String> MESSAGE_KEYS = List.of("player-only", "no-permission", "unavailable", "usage",
            "inventory-full", "insufficient-funds", "busy", "success", "recovery-hold", "reloaded", "reload-failed");

    static MoneyShopConfig read(ConfigurationSection yaml) throws IOException {
        if (integer(yaml, "config-version") != 1 || !yaml.isBoolean("enabled")) {
            throw new IOException("Unsupported or malformed money-shop.yml version/enabled.");
        }
        Button keyShop = button(yaml, "hub.key-shop", true);
        Button moneyShop = button(yaml, "hub.money-shop", true);
        unique(List.of(keyShop.slot(), moneyShop.slot()));
        Button back = button(yaml, "catalogue.back", true);
        List<Integer> catalogueSlots = new ArrayList<>(List.of(back.slot()));
        List<Product> products = new ArrayList<>();
        ConfigurationSection catalogue = yaml.getConfigurationSection("products");
        if (catalogue == null) throw new IOException("Missing products mapping.");
        for (String id : catalogue.getKeys(false)) {
            String path = "products." + id;
            Material material = material(yaml, path + ".material");
            MoneyAmount price;
            try {
                price = MoneyAmount.parse(String.valueOf(yaml.get(path + ".price")));
                if (!price.isPositive()) throw new IllegalArgumentException();
                MoneyAmount.ofCents(Math.multiplyExact(price.cents(), ShopQuantity.MAX));
            } catch (RuntimeException exception) {
                throw new IOException("Invalid positive unit price: " + path, exception);
            }
            int slot = slot(yaml, path + ".slot");
            catalogueSlots.add(slot);
            products.add(new Product(id, material, text(yaml, path + ".name"), slot, price));
        }
        unique(catalogueSlots);
        int productSlot = slot(yaml, "purchase.item-slot");
        Button cancel = button(yaml, "purchase.cancel", true);
        Button buy = button(yaml, "purchase.buy", true);
        List<Integer> purchaseSlots = new ArrayList<>(List.of(productSlot, cancel.slot(), buy.slot()));
        List<Step> steps = new ArrayList<>();
        for (int delta : DELTAS) {
            int plus = slot(yaml, "purchase.steps." + delta + ".plus-slot");
            int minus = slot(yaml, "purchase.steps." + delta + ".minus-slot");
            purchaseSlots.add(plus);
            purchaseSlots.add(minus);
            steps.add(new Step(delta, plus, minus));
        }
        unique(purchaseSlots);
        Map<String, ConfiguredMessage> messages = new HashMap<>();
        for (String key : MESSAGE_KEYS) {
            messages.put(key, ConfiguredMessageAdapter.read(yaml, "messages." + key, MessageDelivery.ACTION_BAR));
        }
        Map<String, ConfiguredSound> sounds = new HashMap<>();
        for (String key : List.of("open", "navigate", "adjust", "success", "failure")) {
            sounds.put(key, ConfiguredSoundAdapter.read(yaml, "sounds." + key));
        }
        return new MoneyShopConfig(yaml.getBoolean("enabled"), text(yaml, "permissions.use"),
                text(yaml, "permissions.reload"), text(yaml, "currency-symbol"), text(yaml, "hub.title"),
                keyShop, moneyShop, text(yaml, "catalogue.title"), back, text(yaml, "catalogue.price-lore"),
                List.copyOf(products), text(yaml, "purchase.title"), productSlot, cancel, buy,
                button(yaml, "purchase.increase", false), button(yaml, "purchase.decrease", false),
                List.copyOf(steps), Map.copyOf(messages), Map.copyOf(sounds));
    }

    private static Button button(ConfigurationSection yaml, String path, boolean hasSlot) throws IOException {
        Object rawLore = yaml.get(path + ".lore");
        if (!(rawLore instanceof List<?> lore) || lore.stream().anyMatch(value -> !(value instanceof String))) {
            throw new IOException("Expected string-list lore: " + path);
        }
        return new Button(hasSlot ? slot(yaml, path + ".slot") : -1, material(yaml, path + ".material"),
                text(yaml, path + ".name"), lore.stream().map(String.class::cast).toList());
    }

    private static Material material(ConfigurationSection yaml, String path) throws IOException {
        Material result = Material.getMaterial(text(yaml, path));
        if (result == null || !result.isItem() || result.isAir()) throw new IOException("Invalid item material: " + path);
        return result;
    }

    private static String text(ConfigurationSection yaml, String path) throws IOException {
        if (!yaml.isString(path)) throw new IOException("Expected text: " + path);
        return yaml.getString(path);
    }

    private static int integer(ConfigurationSection yaml, String path) throws IOException {
        if (!yaml.isInt(path)) throw new IOException("Expected integer: " + path);
        return yaml.getInt(path);
    }

    private static int slot(ConfigurationSection yaml, String path) throws IOException {
        int result = integer(yaml, path);
        if (result < 0 || result >= SIZE) throw new IOException("Slot must be 0..26: " + path);
        return result;
    }

    private static void unique(List<Integer> slots) throws IOException {
        Set<Integer> used = new HashSet<>();
        for (int slot : slots) if (!used.add(slot)) throw new IOException("Overlapping shop GUI slot: " + slot);
    }

    record Button(int slot, Material material, String name, List<String> lore) { }
    record Product(String id, Material material, String name, int slot, MoneyAmount unitPrice) { }
    record Step(int amount, int plusSlot, int minusSlot) { }
}
