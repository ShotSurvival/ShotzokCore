package com.shotzok.economy.shop;

import static org.junit.jupiter.api.Assertions.*;
import com.shotzok.core.StrictYamlConfigLoader;
import com.shotzok.core.message.MessageDelivery;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class MoneyShopConfigTest {
    @BeforeAll static void setup() { PaperRegistryTestBootstrap.install(); }

    @Test void exactCatalogueOrderSlotsAndSimpleLore() throws Exception {
        MoneyShopConfig config = MoneyShopConfig.read(defaults());
        assertEquals(List.of(Material.OBSIDIAN, Material.END_CRYSTAL, Material.RESPAWN_ANCHOR,
                Material.GLOWSTONE, Material.ENDER_PEARL, Material.GOLDEN_APPLE,
                Material.EXPERIENCE_BOTTLE, Material.SHULKER_BOX, Material.ENDER_CHEST),
                config.products().stream().map(MoneyShopConfig.Product::material).toList());
        assertEquals(List.of(9,10,11,12,13,14,15,16,17), config.products().stream().map(MoneyShopConfig.Product::slot).toList());
        assertTrue(config.keyShop().lore().isEmpty());
        assertTrue(config.moneyShop().lore().isEmpty());
        assertTrue(config.increase().lore().isEmpty());
        assertTrue(config.decrease().lore().isEmpty());
        assertEquals("&#80FF00%price%", config.priceLore());
        assertEquals("&8ꜱʜᴏᴘ", config.hubTitle());
        assertEquals("&8ᴍᴏɴᴇʏ ꜱʜᴏᴘ", config.catalogueTitle());
        assertEquals("&8ᴘᴜʀᴄʜᴀꜱᴇ", config.purchaseTitle());
        assertEquals(Material.TRIAL_KEY, config.keyShop().material());
        assertEquals(18, config.back().slot());
        assertTrue(config.back().lore().isEmpty());
        assertTrue(config.cancel().lore().isEmpty());
        assertTrue(config.buy().lore().isEmpty());
        assertEquals(13, config.productSlot());
        assertEquals(4, config.cancel().slot());
        assertEquals(22, config.buy().slot());
        assertEquals(MessageDelivery.ACTION_BAR, config.messages().get("inventory-full").delivery());
        assertEquals("&cfree up inventory space", config.messages().get("inventory-full").text());
    }

    @Test void shippedUnitPricesMatchOwnerRequestedAmounts() throws Exception {
        var yaml = defaults();
        MoneyShopConfig config = MoneyShopConfig.read(yaml);
        assertEquals(List.of("250", "1000", "2500", "250", "50", "1200", "1700", "2000", "4000")
                        .stream().map(MoneyAmount::parse).toList(),
                config.products().stream().map(MoneyShopConfig.Product::unitPrice).toList());
        for (var product : config.products()) {
            assertInstanceOf(Number.class, yaml.get("products." + product.id() + ".price"),
                    "Canonical numeric prices are unquoted");
        }
    }

    @Test void pricesAreExactOwnerValuesWithoutWorthDependency() throws Exception {
        var yaml = defaults();
        yaml.set("products.obsidian.price", "123.45");
        assertEquals(MoneyAmount.parse("123.45"), MoneyShopConfig.read(yaml).products().getFirst().unitPrice());
        yaml.set("products.obsidian.price", 123.45D);
        assertEquals(MoneyAmount.parse("123.45"), MoneyShopConfig.read(yaml).products().getFirst().unitPrice());
        yaml.set("products.obsidian", null);
        assertEquals(8, MoneyShopConfig.read(yaml).products().size());
        assertFalse(yaml.contains("products.obsidian"));
    }

    @Test void nonpositiveFractionalMalformedOrOverflowPricesAreRejected() throws Exception {
        for (String invalid : List.of("0", "-1", "0.001", "NaN", "1e3", "90000000000000")) {
            var yaml = defaults();
            yaml.set("products.obsidian.price", invalid);
            assertThrows(IOException.class, () -> MoneyShopConfig.read(yaml), invalid);
        }
    }

    @Test void overlappingSlotsInvalidSoundAndUnknownDeliveryAreRejected() throws Exception {
        var slots = defaults();
        slots.set("purchase.buy.slot", 13);
        assertThrows(IOException.class, () -> MoneyShopConfig.read(slots));
        var sound = defaults();
        sound.set("sounds.success.pitch", 99);
        assertThrows(IOException.class, () -> MoneyShopConfig.read(sound));
        var message = defaults();
        message.set("messages.inventory-full.delivery", "RAW");
        assertThrows(IOException.class, () -> MoneyShopConfig.read(message));
    }

    static YamlConfiguration defaults() throws Exception {
        try (var source = MoneyShopConfigTest.class.getResourceAsStream("/money-shop.yml")) {
            assertNotNull(source);
            return StrictYamlConfigLoader.parse("money-shop.yml", new String(source.readAllBytes(), StandardCharsets.UTF_8)).yaml();
        }
    }
}
