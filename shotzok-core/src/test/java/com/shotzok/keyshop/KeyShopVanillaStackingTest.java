package com.shotzok.keyshop;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.function.BiFunction;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

final class KeyShopVanillaStackingTest {
    @BeforeAll
    static void installPaperRegistry() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void shippedCommoditiesProduceExactVanillaStacks() throws Exception {
        KeyShopConfig config = new KeyShopConfig(bundled());
        @SuppressWarnings("unchecked")
        BiFunction<Material, Integer, ItemStack> factory =
                mock(BiFunction.class);
        KeyShopService service = new KeyShopService(
                mock(JavaPlugin.class), config, null, factory);

        for (String id : java.util.List.of(
                "TNT", "end_crystal", "obsidian", "goldenapple")) {
            KeyShopItem product = config.gear().stream()
                    .filter(item -> item.id().equals(id))
                    .findFirst()
                    .orElseThrow();
            ItemStack ordinaryStack = mock(ItemStack.class);
            when(factory.apply(product.material(), product.amount()))
                    .thenReturn(ordinaryStack);
            ItemStack delivered = service.gearStack(product);
            assertTrue(product.stackWithVanilla(), id);
            assertSame(ordinaryStack, delivered, id);
            verify(factory).apply(product.material(), product.amount());
        }
    }

    @Test
    void legacyConfigInfersOnlyPlainStackableCommodities() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("gear.blocks.name", "Blocks");
        yaml.set("gear.blocks.material", "OBSIDIAN");
        yaml.set("gear.blocks.amount", 16);
        yaml.set("gear.tool.name", "Tool");
        yaml.set("gear.tool.material", "DIAMOND_PICKAXE");
        yaml.set("gear.enchanted.name", "Enchanted Apples");
        yaml.set("gear.enchanted.material", "GOLDEN_APPLE");
        yaml.set("gear.enchanted.enchantments.unbreaking", 1);

        KeyShopConfig config = new KeyShopConfig(yaml);

        assertTrue(config.gear().get(0).stackWithVanilla());
        assertFalse(config.gear().get(1).stackWithVanilla());
        assertFalse(config.gear().get(2).stackWithVanilla());
    }

    @Test
    void customizedGearStillRequiresProvenance() throws Exception {
        KeyShopConfig config = new KeyShopConfig(bundled());
        KeyShopService service = new KeyShopService(
                mock(JavaPlugin.class), config, null);
        KeyShopItem sword = config.gear().stream()
                .filter(item -> item.material() == Material.NETHERITE_SWORD)
                .findFirst()
                .orElseThrow();

        assertFalse(sword.stackWithVanilla());
        assertThrows(IllegalStateException.class,
                () -> service.gearStack(sword));
    }

    private static YamlConfiguration bundled() throws Exception {
        try (InputStream input = KeyShopVanillaStackingTest.class
                .getClassLoader().getResourceAsStream("keyshop.yml")) {
            if (input == null) {
                throw new IllegalStateException(
                        "Bundled keyshop config is missing.");
            }
            return YamlConfiguration.loadConfiguration(
                    new InputStreamReader(input, StandardCharsets.UTF_8));
        }
    }
}
