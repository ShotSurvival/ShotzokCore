package com.shotzok.visibility;

import static org.junit.jupiter.api.Assertions.*;
import java.io.IOException;
import java.util.UUID;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class AntiEspViewerTest {
    private AntiEspViewer viewer(double x, double y, double z) {
        return new AntiEspViewer(UUID.randomUUID(), -64, 320, x, y, z, true, 32);
    }
    @Test void sectionsRevealByThreeDimensionalDistanceAndNeverMaskYZero() {
        AntiEspViewer viewer = viewer(0, -16, 0);
        assertFalse(viewer.hideSection(0, -1, 0));
        assertFalse(viewer.hideSection(-1, -2, -1), "negative coordinates use floor division");
        assertTrue(viewer.hideSection(4, -1, 0));
        assertTrue(viewer.hideSection(0, -5, 0));
        assertFalse(viewer.hideSection(100, 0, 100));
        assertTrue(viewer(0, 65, 0).hideSection(0, -1, 0), "standing above a base does not reveal it");
    }
    @Test void entitiesBelowZeroAreHiddenBeyond32BlocksIncludingPlayers() {
        AntiEspViewer viewer = viewer(0, -20, 0);
        assertFalse(viewer.hideEntity(32, -20, 0));
        assertTrue(viewer.hideEntity(33, -20, 0));
        assertFalse(viewer.hideEntity(100, 0, 100));
        assertTrue(viewer(0, 64, 0).hideEntity(0, -10, 0));
    }
    @Test void onlyProtectedViewsOfWorldsBelowYZeroMaskAnything() {
        assertTrue(viewer(0, 64, 0).masksTerrain());
        assertFalse(new AntiEspViewer(UUID.randomUUID(), 0, 256, 0, 64, 0, true, 32).masksTerrain()); // Nether/End
        assertFalse(new AntiEspViewer(UUID.randomUUID(), -64, 320, 0, 64, 0, false, 32).masksTerrain());
    }
    @Test void bypassProducesNoConcealedSectionsOrEntities() {
        AntiEspViewer bypass = new AntiEspViewer(UUID.randomUUID(), -64, 320, 0, 64, 0, false, 32);
        assertTrue(bypass.hiddenSections(100, 100).isEmpty());
        assertFalse(bypass.hideEntity(100, -10, 100));
    }
    @Test void legacyFilesUseDefaultsAndMalformedOptionalSettingsAreRejected() throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        assertEquals(AntiEspConfig.DEFAULTS, AntiEspConfig.parse(yaml));
        for (Object value : new Object[] {5, 0, 3.5D, "4", Double.NaN}) {
            yaml.set("anti-esp.maximum-view-distance-chunks", value);
            assertThrows(IOException.class, () -> AntiEspConfig.parse(yaml));
        }
        yaml.set("anti-esp.maximum-view-distance-chunks", null);
        yaml.set("anti-esp.enabled", "yes");
        assertThrows(IOException.class, () -> AntiEspConfig.parse(yaml));
    }
}
