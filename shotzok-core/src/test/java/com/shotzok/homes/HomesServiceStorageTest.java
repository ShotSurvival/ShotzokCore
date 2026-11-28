package com.shotzok.homes;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Logger;
import java.util.stream.Stream;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HomesServiceStorageTest {
    @Test
    void homesRoundTripThroughAnAtomicWrite(@TempDir Path dir) {
        UUID id = UUID.randomUUID();
        HomesService service = new HomesService(dir.toFile(), Logger.getAnonymousLogger());
        service.setHome(player(id), 1);
        service.rename(id, 1, "Base");
        service.setHome(player(id), 2);

        HomesService reloaded = new HomesService(dir.toFile(), Logger.getAnonymousLogger());
        assertEquals("Base", reloaded.home(id, 1).orElseThrow().name());
        assertTrue(reloaded.home(id, 2).isPresent());
        assertEquals(1, listing(dir).count(), "no temporary file may be left behind");
    }

    @Test
    void unparseableFileIsQuarantinedAndNeverOverwritten(@TempDir Path dir) throws Exception {
        UUID id = UUID.randomUUID();
        File file = dir.resolve(id + ".yml").toFile();
        String corrupt = "homes:\n  1:\n    name: [unclosed\n";
        Files.writeString(file.toPath(), corrupt, StandardCharsets.UTF_8);
        HomesService service = new HomesService(dir.toFile(), Logger.getAnonymousLogger());

        assertFalse(service.available(id));
        assertTrue(service.homes(id).isEmpty());
        assertThrows(HomesStorageException.class, () -> service.setHome(player(id), 1));
        assertThrows(HomesStorageException.class, () -> service.rename(id, 1, "x"));
        assertThrows(HomesStorageException.class, () -> service.delete(id, 1));

        assertFalse(file.exists(), "a new one-home file must not replace the unreadable one");
        Path quarantined = listing(dir)
                .filter(path -> path.getFileName().toString().startsWith(id + ".yml.corrupt-"))
                .findFirst().orElseThrow();
        assertEquals(corrupt, Files.readString(quarantined, StandardCharsets.UTF_8));
    }

    @Test
    void resetClearsTheUnavailableState(@TempDir Path dir) throws Exception {
        UUID id = UUID.randomUUID();
        Files.writeString(dir.resolve(id + ".yml"), "homes: [", StandardCharsets.UTF_8);
        HomesService service = new HomesService(dir.toFile(), Logger.getAnonymousLogger());
        assertFalse(service.available(id));

        service.reset(id);

        assertTrue(service.available(id));
        service.setHome(player(id), 1);
        assertTrue(service.home(id, 1).isPresent());
    }

    private static Stream<Path> listing(Path dir) {
        try {
            return Files.list(dir).toList().stream();
        } catch (java.io.IOException exception) {
            throw new AssertionError(exception);
        }
    }

    private static Player player(UUID id) {
        World world = mock(World.class);
        when(world.getName()).thenReturn("world");
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(id);
        when(player.getLocation()).thenReturn(new Location(world, 1, 64, 2));
        return player;
    }
}
