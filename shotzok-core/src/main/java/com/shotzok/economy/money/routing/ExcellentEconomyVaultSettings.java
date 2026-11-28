package com.shotzok.economy.money.routing;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Reads ExcellentEconomy's Vault settings from its config.yml for the money
 * routing check, parsing the file only when it has changed.
 *
 * <p>The routing check runs on the main thread every five seconds. It used to
 * read and parse the whole YAML file each time; now each call costs one
 * attribute read, and the file is parsed again only when its last-modified
 * time or size differs from the parse that is cached, or when that parse is
 * older than {@link #MAX_AGE_MILLIS}. The age limit covers an edit that keeps
 * the size inside a coarse file-system timestamp. A missing file and a file
 * that cannot be read or parsed are never cached, so they are re-checked every
 * time exactly as before, and a cached answer is the same settings and the
 * same failures that parsing the unchanged file would give.
 */
final class ExcellentEconomyVaultSettings {
    static final long MAX_AGE_MILLIS = 60_000L;

    record Settings(boolean enabled, String currency) {
        static final Settings UNKNOWN = new Settings(false, "");
    }

    private record Stamp(Path path, long modified, long size) { }

    private record Cached(Stamp stamp, long parsedAtMillis, Settings settings, List<String> failures) { }

    private final Clock clock;
    private final Function<Throwable, String> safeFailure;
    private Cached cached;
    private int parses;

    ExcellentEconomyVaultSettings(Clock clock, Function<Throwable, String> safeFailure) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.safeFailure = Objects.requireNonNull(safeFailure, "safeFailure");
    }

    Settings read(File configFile, List<String> failures) {
        Path path = configFile.toPath().toAbsolutePath();
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(path, BasicFileAttributes.class);
        } catch (IOException | RuntimeException missing) {
            attributes = null;
        }
        if (attributes == null || !attributes.isRegularFile()) {
            cached = null;
            failures.add("ExcellentEconomy's config.yml is missing.");
            return Settings.UNKNOWN;
        }
        Stamp stamp = new Stamp(path, attributes.lastModifiedTime().toMillis(), attributes.size());
        long now = clock.millis();
        Cached current = cached;
        if (current != null && current.stamp().equals(stamp)
                && now >= current.parsedAtMillis() && now - current.parsedAtMillis() < MAX_AGE_MILLIS) {
            failures.addAll(current.failures());
            return current.settings();
        }

        cached = null;
        parses++;
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.load(configFile);
        } catch (IOException | InvalidConfigurationException exception) {
            failures.add("ExcellentEconomy's config.yml could not be parsed: " + safeFailure.apply(exception));
            return Settings.UNKNOWN;
        }
        List<String> parsedFailures = new ArrayList<>();
        Settings settings = interpret(yaml, parsedFailures);
        // Stamped before the read, so an edit made during it is seen next time.
        cached = new Cached(stamp, now, settings, List.copyOf(parsedFailures));
        failures.addAll(parsedFailures);
        return settings;
    }

    /** How many times the file has actually been parsed; for tests. */
    int parses() {
        return parses;
    }

    private static Settings interpret(YamlConfiguration yaml, List<String> failures) {
        if (!yaml.isBoolean("Integration.Vault.Enabled")) {
            failures.add("ExcellentEconomy's Integration.Vault.Enabled setting is missing or not boolean.");
            return Settings.UNKNOWN;
        }

        boolean enabled = yaml.getBoolean("Integration.Vault.Enabled");
        if (!enabled) {
            return new Settings(false, "");
        }
        if (!yaml.isString("Integration.Vault.EconomyCurrency")) {
            failures.add("ExcellentEconomy's enabled Vault currency setting is missing or malformed.");
            return new Settings(true, "");
        }
        String currency = yaml.getString("Integration.Vault.EconomyCurrency", "").trim();
        if (currency.isEmpty()) {
            failures.add("ExcellentEconomy's enabled Vault currency setting is blank.");
        }
        return new Settings(true, currency);
    }
}
