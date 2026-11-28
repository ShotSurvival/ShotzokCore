package com.shotzok.core.gui;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class GuiSlotOrHiddenTest {
    @Test void minusOneMeansHiddenAndEverythingElseMustFitTheInventory() {
        var yaml = new YamlConfiguration();
        yaml.set("hidden", -1); yaml.set("inside", 26); yaml.set("below", -2); yaml.set("outside", 27); yaml.set("text", "4");
        assertDoesNotThrow(() -> GuiConfigValidation.slotOrHidden(yaml, "hidden", 27));
        assertDoesNotThrow(() -> GuiConfigValidation.slotOrHidden(yaml, "inside", 27));
        assertThrows(IOException.class, () -> GuiConfigValidation.slotOrHidden(yaml, "below", 27));
        assertThrows(IOException.class, () -> GuiConfigValidation.slotOrHidden(yaml, "outside", 27));
        assertThrows(IOException.class, () -> GuiConfigValidation.slotOrHidden(yaml, "text", 27));
        assertThrows(IOException.class, () -> GuiConfigValidation.slot(yaml, "hidden", 27), "plain slot still rejects -1");
    }

    @Test void vanishTogglesAcceptMinusOneToHideThem() throws Exception {
        var yaml = new YamlConfiguration();
        yaml.set("menu.combat-toggle.slot", -1); yaml.set("menu.vanish-toggle.slot", -1);
        assertDoesNotThrow(() -> com.shotzok.core.StaffSecurityConfigValidation.vanish(yaml));
        yaml.set("menu.build-toggle.slot", 99);
        assertThrows(IOException.class, () -> com.shotzok.core.StaffSecurityConfigValidation.vanish(yaml));
    }
}
