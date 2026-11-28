package com.shotzok.core.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ConfiguredGuiItemAdapterTest {
    @BeforeAll
    static void bootstrap() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void validatesCommonFieldsAndAppliesLoreEmptyContract() throws Exception {
        YamlConfiguration yaml = item();
        ConfiguredGuiItem configured = ConfiguredGuiItemAdapter.read(
                yaml, "item", 54, false);

        assertEquals(45, configured.slot());
        assertEquals(Material.ARROW, configured.material());
        assertEquals(List.of("", " ", "&7Back"), configured.lore());
        assertEquals(2, configured.renderedLore(Map.of()).size());
        assertEquals(
                " ",
                PlainTextComponentSerializer.plainText().serialize(
                        configured.renderedLore(Map.of()).getFirst()));
    }

    @Test
    void rejectsUnsafeSlotMaterialLoreAndFieldSpecificEmptyName()
            throws Exception {
        YamlConfiguration slot = item();
        slot.set("item.slot", 54);
        assertThrows(IOException.class,
                () -> ConfiguredGuiItemAdapter.read(slot, "item", 54, false));

        YamlConfiguration material = item();
        material.set("item.material", "NOT_AN_ITEM");
        assertThrows(IOException.class,
                () -> ConfiguredGuiItemAdapter.read(material, "item", 54, false));

        YamlConfiguration lore = item();
        lore.set("item.lore", List.of("valid", 7));
        assertThrows(IOException.class,
                () -> ConfiguredGuiItemAdapter.read(lore, "item", 54, false));

        YamlConfiguration name = item();
        name.set("item.name", "");
        assertThrows(IOException.class,
                () -> ConfiguredGuiItemAdapter.read(name, "item", 54, false));
        assertEquals(
                "",
                ConfiguredGuiItemAdapter.read(name, "item", 54, true).name());
    }

    private static YamlConfiguration item() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("item.slot", 45);
        yaml.set("item.material", "ARROW");
        yaml.set("item.name", "&eBack");
        yaml.set("item.lore", List.of("", " ", "&7Back"));
        return yaml;
    }
}
