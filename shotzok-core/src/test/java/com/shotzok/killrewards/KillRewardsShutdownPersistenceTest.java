package com.shotzok.killrewards;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.shotzok.core.ShotzokCorePlugin;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class KillRewardsShutdownPersistenceTest {
    @TempDir
    Path temporary;

    @Test
    void noOpStartupShutdownNeverCompactsOrRewritesExistingHistory()
            throws Exception {
        Path data = Files.createDirectories(temporary.resolve("data"));
        Path history = data.resolve("kill-rewards.yml");
        byte[] ownerBytes = (
                "history:\n"
                        + "  00000000-0000-0000-0000-000000000001:\n"
                        + "    00000000-0000-0000-0000-000000000002:\n"
                        + "      - 1\n")
                .getBytes(StandardCharsets.UTF_8);
        Files.write(history, ownerBytes);

        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        when(plugin.getDataFolder()).thenReturn(temporary.toFile());
        ShotzokKillRewardsPlugin module = new ShotzokKillRewardsPlugin(plugin);

        module.onDisable();

        assertArrayEquals(ownerBytes, Files.readAllBytes(history));
    }
}
