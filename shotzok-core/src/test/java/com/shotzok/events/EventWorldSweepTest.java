package com.shotzok.events;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EventWorldSweepTest {
    private static final String LEFTOVER = "shotzok_event_crystal-pvp_mf3k2a1b_0a1b2c3d";

    @TempDir
    Path container;

    @Test
    void onlyUnloadedGeneratedEventWorldFoldersAreSwept() throws Exception {
        world(LEFTOVER);
        world("shotzok_event_mace_mf3k2a1c_deadbeef");      // loaded
        world("shotzok_event_diamond_mf3k2a1d_12345678");   // excluded (active recovery)
        world("world");
        world("world_nether");
        world("shotzok_event_custom");                      // prefix only, not generated
        world("shotzok_event_crystal_mf3k2a1b_0A1B2C3D");   // uppercase hex, not generated
        Files.createDirectories(container.resolve("shotzok_event_empty_mf3k2a1e_aaaaaaaa"));
        Files.writeString(container.resolve("shotzok_event_file_mf3k2a1f_bbbbbbbb"), "x");

        List<Path> leftovers = EventWorldService.leftoverWorldFolders(
                container,
                name -> name.equals("shotzok_event_mace_mf3k2a1c_deadbeef"),
                Set.of("shotzok_event_diamond_mf3k2a1d_12345678"));

        assertEquals(List.of(container.resolve(LEFTOVER)), leftovers);
    }

    @Test
    void missingContainerSweepsNothing() throws Exception {
        assertEquals(List.of(), EventWorldService.leftoverWorldFolders(
                container.resolve("missing"), name -> false, Set.of()));
    }

    private void world(String name) throws Exception {
        Path folder = Files.createDirectories(container.resolve(name));
        Files.writeString(folder.resolve("level.dat"), "");
    }
}
