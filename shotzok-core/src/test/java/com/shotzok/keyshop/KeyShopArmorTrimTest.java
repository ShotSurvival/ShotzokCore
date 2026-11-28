package com.shotzok.keyshop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ArmorMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.trim.ArmorTrim;
import org.bukkit.inventory.meta.trim.TrimMaterial;
import org.bukkit.inventory.meta.trim.TrimPattern;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class KeyShopArmorTrimTest {
    @BeforeAll
    static void installPaperRegistry() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void configLoadsOptionalPatternAndMaterialWithoutChangingUntrimmedGear() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("gear.trimmed.name", "Trimmed Chestplate");
        yaml.set("gear.trimmed.material", "NETHERITE_CHESTPLATE");
        yaml.set("gear.trimmed.trim.pattern", "spire");
        yaml.set("gear.trimmed.trim.material", "amethyst");
        yaml.set("gear.plain.name", "Plain Chestplate");
        yaml.set("gear.plain.material", "DIAMOND_CHESTPLATE");

        KeyShopConfig config = new KeyShopConfig(yaml);

        assertEquals(2, config.gear().size());
        KeyShopArmorTrimSpec trimmed = config.gear().get(0).armorTrim();
        assertTrue(trimmed.configured());
        assertEquals("spire", trimmed.pattern());
        assertEquals("amethyst", trimmed.material());
        assertFalse(config.gear().get(1).armorTrim().configured());
    }

    @Test
    void resolvedTrimIsAppliedToArmorMetaUsingNamespacedKeys() {
        ItemStack stack = mock(ItemStack.class);
        ArmorMeta meta = mock(ArmorMeta.class);
        @SuppressWarnings("unchecked")
        Registry<TrimPattern> patterns = mock(Registry.class);
        @SuppressWarnings("unchecked")
        Registry<TrimMaterial> materials = mock(Registry.class);
        TrimPattern pattern = mock(TrimPattern.class);
        TrimMaterial material = mock(TrimMaterial.class);
        when(stack.getItemMeta()).thenReturn(meta);
        when(stack.setItemMeta(meta)).thenReturn(true);
        when(patterns.get(NamespacedKey.minecraft("spire"))).thenReturn(pattern);
        when(materials.get(NamespacedKey.minecraft("amethyst"))).thenReturn(material);

        KeyShopArmorTrims.apply(
                stack,
                new KeyShopArmorTrimSpec("minecraft:spire", "AMETHYST"),
                patterns,
                materials);

        ArgumentCaptor<ArmorTrim> trim = ArgumentCaptor.forClass(ArmorTrim.class);
        verify(meta).setTrim(trim.capture());
        assertSame(pattern, trim.getValue().getPattern());
        assertSame(material, trim.getValue().getMaterial());
        verify(stack).setItemMeta(meta);
    }

    @Test
    void malformedUnknownAndNonArmorTrimDefinitionsFailClosed() {
        ItemStack armor = mock(ItemStack.class);
        ArmorMeta armorMeta = mock(ArmorMeta.class);
        when(armor.getItemMeta()).thenReturn(armorMeta);
        @SuppressWarnings("unchecked")
        Registry<TrimPattern> patterns = mock(Registry.class);
        @SuppressWarnings("unchecked")
        Registry<TrimMaterial> materials = mock(Registry.class);

        assertThrows(
                IllegalArgumentException.class,
                () -> KeyShopArmorTrims.apply(
                        armor,
                        new KeyShopArmorTrimSpec("spire", ""),
                        patterns,
                        materials));
        assertThrows(
                IllegalArgumentException.class,
                () -> KeyShopArmorTrims.apply(
                        armor,
                        new KeyShopArmorTrimSpec("does_not_exist", "amethyst"),
                        patterns,
                        materials));

        ItemStack sword = mock(ItemStack.class);
        when(sword.getItemMeta()).thenReturn(mock(ItemMeta.class));
        assertThrows(
                IllegalArgumentException.class,
                () -> KeyShopArmorTrims.apply(
                        sword,
                        new KeyShopArmorTrimSpec("spire", "amethyst"),
                        patterns,
                        materials));
    }
}
