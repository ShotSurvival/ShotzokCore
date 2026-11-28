package com.shotzok.economy.money.routing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ExcellentEconomyVaultSettingsTest {
    private static final String ENABLED = """
            Integration:
              Vault:
                Enabled: true
                EconomyCurrency: money
            """;

    @TempDir
    Path directory;

    private final MutableClock clock = new MutableClock();
    private final ExcellentEconomyVaultSettings settings =
            new ExcellentEconomyVaultSettings(clock, throwable -> "parse failure");

    @Test
    void unchangedFileIsParsedOnceAndGivesTheSameAnswer() throws Exception {
        File config = write(ENABLED, 1_000);
        List<String> first = new ArrayList<>();
        var answer = settings.read(config, first);
        for (int check = 0; check < 11; check++) { // A minute of five-second checks.
            clock.advance(5_000 - 1);
            List<String> failures = new ArrayList<>();
            assertEquals(answer, settings.read(config, failures));
            assertEquals(first, failures);
        }
        assertEquals(new ExcellentEconomyVaultSettings.Settings(true, "money"), answer);
        assertTrue(first.isEmpty());
        assertEquals(1, settings.parses());
    }

    @Test
    void anEditIsSeenOnTheNextCheck() throws Exception {
        File config = write(ENABLED, 1_000);
        settings.read(config, new ArrayList<>());
        // Same size, new timestamp.
        write(ENABLED.replace("money", "keys!"), 2_000);
        assertEquals(new ExcellentEconomyVaultSettings.Settings(true, "keys!"), settings.read(config, new ArrayList<>()));
        // Same timestamp, new size.
        write(ENABLED.replace("true", "false"), 2_000);
        assertEquals(new ExcellentEconomyVaultSettings.Settings(false, ""), settings.read(config, new ArrayList<>()));
        assertEquals(3, settings.parses());
    }

    @Test
    void anEditHiddenInsideTheTimestampIsStillSeenOnceTheCacheAges() throws Exception {
        File config = write(ENABLED, 1_000);
        settings.read(config, new ArrayList<>());
        write(ENABLED.replace("money", "keys!"), 1_000); // Same size and timestamp.
        clock.advance(ExcellentEconomyVaultSettings.MAX_AGE_MILLIS);
        assertEquals(new ExcellentEconomyVaultSettings.Settings(true, "keys!"), settings.read(config, new ArrayList<>()));
        assertEquals(2, settings.parses());
    }

    @Test
    void cachedSettingFailuresAreReportedOnEveryCheck() throws Exception {
        File config = write("Integration:\n  Vault:\n    Enabled: true\n", 1_000);
        for (int check = 0; check < 3; check++) {
            List<String> failures = new ArrayList<>();
            assertEquals(new ExcellentEconomyVaultSettings.Settings(true, ""), settings.read(config, failures));
            assertEquals(List.of("ExcellentEconomy's enabled Vault currency setting is missing or malformed."), failures);
        }
        assertEquals(1, settings.parses());
    }

    @Test
    void missingAndUnparseableFilesAreNeverCached() throws Exception {
        File config = directory.resolve("config.yml").toFile();
        List<String> failures = new ArrayList<>();
        assertEquals(ExcellentEconomyVaultSettings.Settings.UNKNOWN, settings.read(config, failures));
        assertEquals(List.of("ExcellentEconomy's config.yml is missing."), failures);

        write("Integration: [unclosed", 1_000);
        for (int check = 0; check < 2; check++) {
            failures = new ArrayList<>();
            assertEquals(ExcellentEconomyVaultSettings.Settings.UNKNOWN, settings.read(config, failures));
            assertEquals(List.of("ExcellentEconomy's config.yml could not be parsed: parse failure"), failures);
        }
        assertEquals(2, settings.parses());

        write(ENABLED, 1_000);
        settings.read(config, new ArrayList<>());
        Files.delete(config.toPath());
        failures = new ArrayList<>();
        assertEquals(ExcellentEconomyVaultSettings.Settings.UNKNOWN, settings.read(config, failures));
        assertEquals(List.of("ExcellentEconomy's config.yml is missing."), failures);
    }

    private File write(String content, long modifiedMillis) throws Exception {
        Path file = directory.resolve("config.yml");
        Files.writeString(file, content, StandardCharsets.UTF_8);
        Files.setLastModifiedTime(file, FileTime.fromMillis(modifiedMillis));
        return file.toFile();
    }

    private static final class MutableClock extends Clock {
        private long millis = 1_700_000_000_000L;

        void advance(long delta) {
            millis += delta;
        }

        @Override
        public long millis() {
            return millis;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis);
        }

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }
    }
}
