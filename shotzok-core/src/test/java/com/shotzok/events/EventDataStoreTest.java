package com.shotzok.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.util.List;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EventDataStoreTest {
    @TempDir
    File temporaryFolder;

    @Test
    void savesAndReloadsPresetWithStableGeneratedId() throws Exception {
        EventDataStore store = new EventDataStore(temporaryFolder, Logger.getAnonymousLogger());
        EventPreset saved = store.savePreset(preset("", "Snow Fight", "snow", "starter"));

        assertEquals("snow-fight", saved.id());

        EventDataStore reloaded = new EventDataStore(temporaryFolder, Logger.getAnonymousLogger());
        reloaded.load();
        EventPreset loaded = reloaded.preset("snow-fight");

        assertNotNull(loaded);
        assertEquals("Snow Fight", loaded.name());
        assertEquals("snow", loaded.themeId());
        assertEquals(List.of("give %player% diamond 2"), loaded.winnerCommands());
    }

    @Test
    void givesDuplicateNamesUniqueIds() throws Exception {
        EventDataStore store = new EventDataStore(temporaryFolder, Logger.getAnonymousLogger());

        assertEquals("arena", store.savePreset(preset("", "Arena", "plains", "starter")).id());
        assertEquals("arena-2", store.savePreset(preset("", "Arena", "desert", "starter")).id());
    }

    @Test
    void refusesToDeleteKitUsedByPreset() throws Exception {
        EventDataStore store = new EventDataStore(temporaryFolder, Logger.getAnonymousLogger());
        EventKit kit = store.saveKit(new EventKit("", "Starter", null, null, null));
        store.savePreset(preset("", "Arena", "plains", kit.id()));

        assertTrue(!store.deleteKit(kit.id()));
        assertNotNull(store.kit(kit.id()));
        assertNull(store.kit("missing"));

        EventDataStore reloaded = new EventDataStore(temporaryFolder, Logger.getAnonymousLogger());
        reloaded.load();
        assertEquals("Starter", reloaded.kit(kit.id()).name());
    }

    @Test
    void refusesToOverwriteMalformedPresetData() throws Exception {
        File file = new File(temporaryFolder, "data/events/presets.yml");
        Files.createDirectories(file.getParentFile().toPath());
        Files.writeString(file.toPath(), "presets: [broken");
        EventDataStore store = new EventDataStore(temporaryFolder, Logger.getAnonymousLogger());
        store.load();

        assertThrows(java.io.IOException.class,
                () -> store.savePreset(preset("", "Arena", "plains", "starter")));
        assertEquals("presets: [broken", Files.readString(file.toPath()));
    }

    private EventPreset preset(String id, String name, String theme, String kit) {
        return new EventPreset(id, name, theme, null,
                500, 25, 120, 25, 30, kit,
                2, 50, 1, 300, false, true, true,
                60, DisconnectPolicy.ELIMINATE, List.of("give %player% diamond 2"));
    }
}
