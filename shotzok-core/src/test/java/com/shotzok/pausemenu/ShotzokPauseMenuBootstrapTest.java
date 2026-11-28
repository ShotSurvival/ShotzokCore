package com.shotzok.pausemenu;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShotzokPauseMenuBootstrapTest {
    @TempDir
    Path temporaryDirectory;

    private YamlConfiguration bundled() {
        YamlConfiguration bundled = new YamlConfiguration();
        bundled.set("main-menu.enabled", true);
        bundled.set("main-menu.title", "&6ShotSurvival");
        bundled.set("main-menu.columns", 2);
        return bundled;
    }

    private Path write(String name, String contents) throws Exception {
        Path file = temporaryDirectory.resolve(name);
        Files.write(file, contents.getBytes(StandardCharsets.UTF_8));
        return file;
    }

    @Test
    void aTrailingTabInTheOwnerConfigFallsBackToBundledDefaults()
            throws Exception {
        // The exact production failure: an invisible tab after a quoted value.
        // YAML rejects tabs outright, and before this was fixed the resulting
        // parse error was reported through Bukkit during bootstrap, which threw
        // a NullPointerException and stopped the entire plugin from loading.
        Path core = write("settings.yml",
                "main-menu:\n"
                        + "  enabled: true\n"
                        + "  title: \"&cCustom\"\t\n");
        YamlConfiguration bundled = bundled();

        YamlConfiguration resolved = ShotzokPauseMenuBootstrap.resolveSettings(
                core.toFile(),
                temporaryDirectory.resolve("absent-legacy.yml").toFile(),
                bundled);

        assertSame(bundled, resolved);
        assertTrue(resolved.getBoolean("main-menu.enabled"));
        assertEquals("&6ShotSurvival", resolved.getString("main-menu.title"));
    }

    @Test
    void unreadableAndEmptyOwnerConfigsStillProduceUsableSettings()
            throws Exception {
        YamlConfiguration bundled = bundled();
        Path absentLegacy = temporaryDirectory.resolve("absent-legacy.yml");

        // Not valid UTF-8, so reading fails before parsing does.
        Path invalidBytes = temporaryDirectory.resolve("invalid-bytes.yml");
        Files.write(invalidBytes, new byte[] {(byte) 0xC3, (byte) 0x28});
        assertSame(bundled, ShotzokPauseMenuBootstrap.resolveSettings(
                invalidBytes.toFile(), absentLegacy.toFile(), bundled));

        // Structurally broken YAML rather than a lexical error.
        Path broken = write("broken.yml", "main-menu:\n  enabled: true\n :\n");
        assertSame(bundled, ShotzokPauseMenuBootstrap.resolveSettings(
                broken.toFile(), absentLegacy.toFile(), bundled));

        // An empty file parses cleanly, so it becomes the live config. The
        // merge deliberately does not restore the whole main-menu section,
        // because that would resurrect owner-deleted buttons; the caller's own
        // default is what keeps the menu enabled.
        Path empty = write("empty.yml", "");
        YamlConfiguration merged = ShotzokPauseMenuBootstrap.resolveSettings(
                empty.toFile(), absentLegacy.toFile(), bundled);
        assertNotSame(bundled, merged);
        assertTrue(merged.getBoolean("main-menu.enabled", true));
    }

    @Test
    void aValidOwnerConfigWinsAndMissingKeysComeFromDefaults()
            throws Exception {
        Path core = write("settings.yml",
                "main-menu:\n"
                        + "  enabled: false\n"
                        + "  title: \"&cCustom\"\n");

        YamlConfiguration resolved = ShotzokPauseMenuBootstrap.resolveSettings(
                core.toFile(),
                temporaryDirectory.resolve("absent-legacy.yml").toFile(),
                bundled());

        assertEquals("&cCustom", resolved.getString("main-menu.title"));
        assertEquals(false, resolved.getBoolean("main-menu.enabled"));
        assertEquals(2, resolved.getInt("main-menu.columns"));
    }

    @Test
    void theLegacyConfigIsUsedOnlyWhenTheCoreConfigIsAbsent() throws Exception {
        Path legacy = write("legacy.yml",
                "main-menu:\n  title: \"&aLegacy\"\n");
        YamlConfiguration bundled = bundled();

        YamlConfiguration fromLegacy = ShotzokPauseMenuBootstrap.resolveSettings(
                temporaryDirectory.resolve("absent-core.yml").toFile(),
                legacy.toFile(),
                bundled);
        assertEquals("&aLegacy", fromLegacy.getString("main-menu.title"));

        YamlConfiguration noneAtAll = ShotzokPauseMenuBootstrap.resolveSettings(
                temporaryDirectory.resolve("absent-core.yml").toFile(),
                temporaryDirectory.resolve("absent-legacy.yml").toFile(),
                bundled);
        assertSame(bundled, noneAtAll);
    }
}
