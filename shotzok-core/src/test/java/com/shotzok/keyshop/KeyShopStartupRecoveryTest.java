package com.shotzok.keyshop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import com.shotzok.keyshop.provenance.KeyShopProvenanceService;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.PluginManager;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

/**
 * A keyshop.yml that fails validation at startup must neither switch timed
 * gear enforcement off nor leave /keyshop reload silently unable to recover.
 */
class KeyShopStartupRecoveryTest {
    @TempDir
    Path dataFolder;

    @BeforeAll
    static void bootstrap() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void anEstablishedKeyIsLoadedEvenWhenKeyshopYmlFailsValidation() throws Exception {
        establishKey();
        Fixture f = new Fixture();
        Files.writeString(f.configFile(), invalid(), StandardCharsets.UTF_8);

        f.module.onEnable();

        // The reaper, Sell and Auction are all built from provenance() right
        // after onEnable returns; a missing key would switch expiry off.
        assertTrue(f.module.provenance().isPresent());
        assertTrue(f.module.config().isEmpty());
        f.module.onDisable();
    }

    @Test
    void reloadRecoversFromAFailedStartupAndReportsRejections() throws Exception {
        establishKey();
        Fixture f = new Fixture();
        Files.writeString(f.configFile(), invalid(), StandardCharsets.UTF_8);
        f.module.onEnable();
        CommandSender sender = mock(CommandSender.class);
        when(sender.hasPermission("shotzokcore.keyshop.reload")).thenReturn(true);

        // Still invalid: the sender is told why instead of hearing nothing.
        f.module.onCommand(sender, mock(Command.class), "keyshop", new String[] {"reload"});
        ArgumentCaptor<Component> rejected = ArgumentCaptor.forClass(Component.class);
        verify(sender).sendMessage(rejected.capture());
        String text = PlainTextComponentSerializer.plainText().serialize(rejected.getValue());
        assertTrue(text.startsWith("Keyshop reload rejected: "), text);
        assertTrue(text.contains("currency"), text);
        assertTrue(f.module.config().isEmpty());

        // Fixed: the same command brings the whole shop up.
        Files.writeString(f.configFile(), valid(), StandardCharsets.UTF_8);
        f.module.onCommand(sender, mock(Command.class), "keyshop", new String[] {"reload"});
        assertTrue(f.module.config().isPresent());
        assertEquals("keys", f.module.currency());
        assertTrue(f.module.provenance().isPresent());
        verify(f.pluginManager).registerEvents(any(KeyShopMenu.class), any());
        verify(f.core, atLeastOnce()).refreshItemWorthProjection();
        f.module.onDisable();
    }

    @Test
    void reloadWithoutPermissionDoesNothing() throws Exception {
        Fixture f = new Fixture();
        Files.writeString(f.configFile(), invalid(), StandardCharsets.UTF_8);
        f.module.onEnable();
        CommandSender sender = mock(CommandSender.class);
        Files.writeString(f.configFile(), valid(), StandardCharsets.UTF_8);

        f.module.onCommand(sender, mock(Command.class), "keyshop", new String[] {"reload"});

        assertFalse(f.module.config().isPresent());
        verify(f.pluginManager, never()).registerEvents(any(KeyShopMenu.class), any());
        f.module.onDisable();
    }

    @Test
    void recoveryNeverMintsAKeyTheRestOfTheServerWasBuiltWithout() throws Exception {
        Fixture f = new Fixture();
        Files.writeString(f.configFile(), invalid(), StandardCharsets.UTF_8);
        f.module.onEnable();
        assertTrue(f.module.provenance().isEmpty());
        CommandSender sender = mock(CommandSender.class);
        when(sender.hasPermission("shotzokcore.keyshop.reload")).thenReturn(true);
        Files.writeString(f.configFile(), valid(), StandardCharsets.UTF_8);

        f.module.onCommand(sender, mock(Command.class), "keyshop", new String[] {"reload"});

        assertTrue(f.module.config().isPresent());
        assertTrue(f.module.provenance().isEmpty());
        assertFalse(KeyShopProvenanceService.established(privateDirectory()));
        f.module.onDisable();
    }

    @Test
    void rejectionReasonsAreOneBoundedLine() {
        assertEquals("IllegalStateException",
                ShotzokKeyShopPlugin.boundedReason(new IllegalStateException()));
        assertEquals("a b",
                ShotzokKeyShopPlugin.boundedReason(new java.io.IOException("a\nb")));
        assertEquals(240, ShotzokKeyShopPlugin.boundedReason(
                new java.io.IOException("x".repeat(500))).length());
    }

    private Path privateDirectory() {
        return dataFolder.resolve("data").resolve("private");
    }

    private void establishKey() throws Exception {
        KeyShopProvenanceService.loadOrCreate(privateDirectory()).close();
        assertTrue(KeyShopProvenanceService.established(privateDirectory()));
    }

    /**
     * The shipped file without direct gear: building gear templates needs a
     * real server item factory, and this test is about the lifecycle.
     */
    private static String valid() throws Exception {
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(
                new InputStreamReader(bundled(), StandardCharsets.UTF_8));
        yaml.set("gear", null);
        return yaml.saveToString();
    }

    private static String invalid() throws Exception {
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(
                new InputStreamReader(bundled(), StandardCharsets.UTF_8));
        yaml.set("gear", null);
        yaml.set("currency", "");
        return yaml.saveToString();
    }

    private static InputStream bundled() throws Exception {
        try (InputStream input = KeyShopStartupRecoveryTest.class.getClassLoader()
                .getResourceAsStream("keyshop.yml")) {
            if (input == null) {
                throw new IllegalStateException("Missing keyshop.yml resource.");
            }
            return new ByteArrayInputStream(input.readAllBytes());
        }
    }

    private final class Fixture {
        final ShotzokCorePlugin core = mock(ShotzokCorePlugin.class);
        final PluginManager pluginManager = mock(PluginManager.class);
        final ShotzokKeyShopPlugin module;

        Fixture() throws Exception {
            Server server = mock(Server.class);
            when(core.getDataFolder()).thenReturn(dataFolder.toFile());
            when(core.getLogger()).thenReturn(Logger.getLogger("KeyShopStartupRecoveryTest"));
            when(core.getServer()).thenReturn(server);
            // The loader merges missing defaults from the bundled file, so it
            // must not carry the gear this fixture leaves out either.
            when(core.getResource("keyshop.yml")).thenAnswer(call ->
                    new ByteArrayInputStream(valid().getBytes(StandardCharsets.UTF_8)));
            when(server.getPluginManager()).thenReturn(pluginManager);
            when(server.getScheduler()).thenReturn(mock(BukkitScheduler.class));
            module = new ShotzokKeyShopPlugin(core);
        }

        Path configFile() {
            return dataFolder.resolve("keyshop.yml");
        }
    }
}
