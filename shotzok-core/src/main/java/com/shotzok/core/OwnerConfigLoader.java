package com.shotzok.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Strict, last-known-good lifecycle for owner-facing feature configuration.
 */
public final class OwnerConfigLoader {
    private static final Pattern RAW_LINE_PATTERN =
            Pattern.compile(".*?(?:\\r\\n|\\n|\\r|$)", Pattern.DOTALL);

    private final Path configFile;
    private final Path backupDirectory;
    private final String resourceName;
    private final ResourceSource bundledSource;
    private final List<String> ownerManagedSections;
    private final ConfigMigration migration;
    private final Consumer<String> warning;
    private final BackupOperation backupOperation;
    private final WriteOperation writeOperation;
    private YamlConfiguration active;
    private String activeRaw;
    private boolean lastLoadMutated;

    public OwnerConfigLoader(
            ShotzokCorePlugin plugin,
            OwnerConfigProfile profile
    ) {
        this(plugin, profile, (current, defaults) -> {
        });
    }

    public OwnerConfigLoader(
            ShotzokCorePlugin plugin,
            OwnerConfigProfile profile,
            ConfigMigration migration
    ) {
        this(
                plugin,
                Objects.requireNonNull(profile, "profile").resourceName(),
                profile.ownerManagedSections(),
                migration);
    }

    private OwnerConfigLoader(
            ShotzokCorePlugin plugin,
            String resourceName,
            Collection<String> ownerManagedSections,
            ConfigMigration migration
    ) {
        this(
                Objects.requireNonNull(plugin, "plugin")
                        .getDataFolder()
                        .toPath()
                        .resolve(resourceName),
                plugin.getDataFolder()
                        .toPath()
                        .resolve("backups")
                        .resolve("configs"),
                resourceName,
                () -> readResource(plugin, resourceName),
                ownerManagedSections,
                migration,
                message -> plugin.getLogger().warning(message),
                ConfigBackups::backupRequired,
                AtomicConfigWriter::write);
    }

    OwnerConfigLoader(
            Path configFile,
            Path backupDirectory,
            String resourceName,
            ResourceSource bundledSource,
            Collection<String> ownerManagedSections,
            ConfigMigration migration,
            Consumer<String> warning,
            BackupOperation backupOperation,
            WriteOperation writeOperation
    ) {
        this.configFile = Objects.requireNonNull(configFile, "configFile")
                .toAbsolutePath()
                .normalize();
        this.backupDirectory = Objects.requireNonNull(
                        backupDirectory,
                        "backupDirectory")
                .toAbsolutePath()
                .normalize();
        if (resourceName == null || resourceName.isBlank()) {
            throw new IllegalArgumentException("resourceName must not be blank");
        }
        this.resourceName = resourceName;
        this.bundledSource = Objects.requireNonNull(
                bundledSource,
                "bundledSource");
        this.ownerManagedSections = List.copyOf(Objects.requireNonNull(
                ownerManagedSections,
                "ownerManagedSections"));
        for (String path : this.ownerManagedSections) {
            if (path == null || path.isBlank()) {
                throw new IllegalArgumentException(
                        "owner-managed config paths must not be null or blank");
            }
        }
        this.migration = Objects.requireNonNull(migration, "migration");
        this.warning = Objects.requireNonNull(warning, "warning");
        this.backupOperation = Objects.requireNonNull(
                backupOperation,
                "backupOperation");
        this.writeOperation = Objects.requireNonNull(
                writeOperation,
                "writeOperation");
    }

    public YamlConfiguration loadInitial() throws IOException {
        return loadInitial((Path) null);
    }

    public YamlConfiguration loadInitial(Path legacyConfig) throws IOException {
        return loadInitialValidated(legacyConfig, yaml -> yaml);
    }

    public <T> T loadInitialValidated(ConfigDecoder<T> decoder)
            throws IOException {
        return loadInitialValidated(null, decoder);
    }

    public <T> T loadInitialValidated(
            Path legacyConfig,
            ConfigDecoder<T> decoder
    ) throws IOException {
        if (!Files.exists(configFile, LinkOption.NOFOLLOW_LINKS)) {
            if (active != null) {
                throw new IOException(
                        resourceName + " disappeared after initialization; "
                                + "the last validated configuration remains active.");
            }
            createInitialConfig(legacyConfig);
        }
        LoadedCandidate<T> candidate = loadCandidate(decoder);
        active = candidate.yaml();
        activeRaw = candidate.raw();
        return candidate.decoded();
    }

    public boolean reload() {
        return reloadValidated(yaml -> yaml).accepted();
    }

    public <T> ReloadResult<T> reloadValidated(ConfigDecoder<T> decoder) {
        try {
            LoadedCandidate<T> candidate = loadCandidate(decoder);
            active = candidate.yaml();
            activeRaw = candidate.raw();
            return new ReloadResult<>(true, candidate.decoded());
        } catch (IOException exception) {
            warning.accept(resourceName
                    + " reload rejected; the previous validated configuration "
                    + "remains active: "
                    + boundedReason(exception));
            return new ReloadResult<>(false, null);
        }
    }

    public YamlConfiguration active() {
        if (active == null) {
            throw new IllegalStateException(
                    resourceName + " has not been initialized.");
        }
        return active;
    }

    public boolean lastLoadMutated() {
        return lastLoadMutated;
    }

    /**
     * Applies one command-state mutation while rewriting only the named
     * top-level YAML blocks. The last validated snapshot remains active until
     * backup, atomic write and strict read-back have all succeeded.
     */
    public void updateTopLevelSections(
            Collection<String> sectionNames,
            ConfigMutation mutation
    ) throws IOException {
        updateTopLevelSectionsValidated(
                sectionNames,
                mutation,
                yaml -> null);
    }

    public <T> T updateTopLevelSectionsValidated(
            Collection<String> sectionNames,
            ConfigMutation mutation,
            ConfigDecoder<T> decoder
    ) throws IOException {
        if (active == null || activeRaw == null) {
            throw new IllegalStateException(
                    resourceName + " has not been initialized.");
        }
        List<String> sections = validatedTopLevelSections(sectionNames);
        Objects.requireNonNull(mutation, "mutation");
        lastLoadMutated = false;

        StrictYamlConfigLoader.LoadedYaml loaded =
                StrictYamlConfigLoader.load(configFile);
        if (!loaded.raw().equals(activeRaw)) {
            throw new IOException(resourceName
                    + " changed on disk; reload it before saving command state.");
        }

        YamlConfiguration candidate = StrictYamlConfigLoader.parse(
                "active " + resourceName,
                loaded.raw()).yaml();
        String before = candidate.saveToString();
        try {
            mutation.apply(candidate);
        } catch (IOException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw new IOException(
                    resourceName + " command-state update was rejected.",
                    exception);
        }
        String serialized = candidate.saveToString();
        if (serialized.equals(before)) {
            return decodeWithoutMutation(candidate, decoder);
        }
        StrictYamlConfigLoader.parse(
                "updated " + resourceName,
                serialized);
        assertOnlySectionsChanged(loaded.yaml(), candidate, sections);
        String updatedRaw = replaceTopLevelSections(
                loaded.raw(),
                serialized,
                sections);
        StrictYamlConfigLoader.LoadedYaml prepared =
                StrictYamlConfigLoader.parse(
                        "updated " + resourceName,
                        updatedRaw);
        if (!prepared.yaml().saveToString().equals(serialized)) {
            throw new IOException(resourceName
                    + " targeted update did not preserve the candidate state.");
        }
        decodeWithoutMutation(prepared.yaml(), decoder);

        backupOperation.backup(configFile, backupDirectory);
        try {
            writeOperation.write(
                    configFile,
                    updatedRaw.getBytes(StandardCharsets.UTF_8));
            StrictYamlConfigLoader.LoadedYaml written =
                    StrictYamlConfigLoader.load(configFile);
            if (!written.raw().equals(updatedRaw)
                    || !written.yaml().saveToString().equals(serialized)) {
                throw new IOException(resourceName
                        + " targeted write did not verify.");
            }
            T writtenDecoded = decodeWithoutMutation(written.yaml(), decoder);
            active = written.yaml();
            activeRaw = written.raw();
            lastLoadMutated = true;
            return writtenDecoded;
        } catch (IOException failure) {
            retainOriginalBytes(loaded.raw(), failure);
            throw failure;
        }
    }

    private void createInitialConfig(Path legacyConfig) throws IOException {
        String raw;
        if (legacyConfig != null
                && Files.exists(legacyConfig, LinkOption.NOFOLLOW_LINKS)) {
            raw = StrictYamlConfigLoader.load(legacyConfig).raw();
        } else {
            raw = bundledRaw();
        }
        // On a fresh install the plugin's data folder may not exist yet,
        // whichever config is loaded first. Create only a missing folder; the
        // writer still refuses an existing symlink or non-directory parent.
        Path parent = configFile.toAbsolutePath().normalize().getParent();
        if (parent != null && Files.notExists(parent, LinkOption.NOFOLLOW_LINKS)) {
            Files.createDirectories(parent);
        }
        writeOperation.write(configFile, raw.getBytes(StandardCharsets.UTF_8));
        StrictYamlConfigLoader.LoadedYaml written =
                StrictYamlConfigLoader.load(configFile);
        if (!written.raw().equals(raw)) {
            throw new IOException(
                    "Initial " + resourceName + " write did not verify.");
        }
    }

    private <T> LoadedCandidate<T> loadCandidate(ConfigDecoder<T> decoder)
            throws IOException {
        Objects.requireNonNull(decoder, "decoder");
        lastLoadMutated = false;
        StrictYamlConfigLoader.LoadedYaml loaded =
                StrictYamlConfigLoader.load(configFile);
        YamlConfiguration defaults = StrictYamlConfigLoader.parse(
                "bundled " + resourceName,
                bundledRaw()).yaml();
        YamlConfiguration current = loaded.yaml();
        String before;
        String migrated;
        try {
            before = current.saveToString();
            migration.apply(current, defaults);
            copyMissing(current, defaults, "");
            migrated = current.saveToString();
        } catch (IOException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw new IOException(
                    resourceName + " could not be migrated safely.",
                    exception);
        }
        StrictYamlConfigLoader.LoadedYaml prepared =
                StrictYamlConfigLoader.parse(
                        "migrated " + resourceName,
                        migrated);
        T decoded = decodeWithoutMutation(prepared.yaml(), decoder);
        if (migrated.equals(before)) {
            return new LoadedCandidate<>(
                    prepared.yaml(),
                    loaded.raw(),
                    decoded);
        }

        backupOperation.backup(configFile, backupDirectory);
        try {
            writeOperation.write(
                    configFile,
                    migrated.getBytes(StandardCharsets.UTF_8));
            StrictYamlConfigLoader.LoadedYaml written =
                    StrictYamlConfigLoader.load(configFile);
            if (!written.raw().equals(migrated)) {
                throw new IOException(resourceName + " write did not verify.");
            }
            T writtenDecoded = decodeWithoutMutation(written.yaml(), decoder);
            lastLoadMutated = true;
            return new LoadedCandidate<>(
                    written.yaml(),
                    written.raw(),
                    writtenDecoded);
        } catch (IOException failure) {
            retainOriginalBytes(loaded.raw(), failure);
            throw failure;
        }
    }

    private <T> T decodeWithoutMutation(
            YamlConfiguration yaml,
            ConfigDecoder<T> decoder
    ) throws IOException {
        String before = yaml.saveToString();
        T decoded;
        try {
            decoded = decoder.decode(yaml);
        } catch (IOException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw new IOException(
                    resourceName + " semantic validation failed.",
                    exception);
        }
        if (!yaml.saveToString().equals(before)) {
            throw new IOException(
                    resourceName + " semantic validation mutated the candidate.");
        }
        return decoded;
    }

    private static List<String> validatedTopLevelSections(
            Collection<String> sectionNames
    ) {
        Objects.requireNonNull(sectionNames, "sectionNames");
        List<String> sections = List.copyOf(sectionNames);
        if (sections.isEmpty()) {
            throw new IllegalArgumentException(
                    "At least one top-level section is required.");
        }
        if (sections.stream().distinct().count() != sections.size()) {
            throw new IllegalArgumentException(
                    "Top-level sections must be distinct.");
        }
        for (String section : sections) {
            if (section == null
                    || !section.matches("[A-Za-z0-9_-]+")) {
                throw new IllegalArgumentException(
                        "Unsafe top-level config section: " + section);
            }
        }
        return sections;
    }

    private static void assertOnlySectionsChanged(
            YamlConfiguration before,
            YamlConfiguration after,
            Collection<String> allowedSections
    ) throws IOException {
        Map<String, Object> beforeValues = semanticValues(before);
        Map<String, Object> afterValues = semanticValues(after);
        java.util.Set<String> paths = new java.util.LinkedHashSet<>();
        paths.addAll(beforeValues.keySet());
        paths.addAll(afterValues.keySet());
        for (String path : paths) {
            if (insideAllowedSection(path, allowedSections)) {
                continue;
            }
            if (!Objects.deepEquals(
                    beforeValues.get(path),
                    afterValues.get(path))) {
                throw new IOException(
                        "Targeted config update changed undeclared path: "
                                + path);
            }
        }
    }

    private static Map<String, Object> semanticValues(
            ConfigurationSection section
    ) {
        Map<String, Object> values = new LinkedHashMap<>();
        for (String path : section.getKeys(true)) {
            values.put(
                    path,
                    section.isConfigurationSection(path)
                            ? SectionMarker.INSTANCE
                            : section.get(path));
        }
        return values;
    }

    private static boolean insideAllowedSection(
            String path,
            Collection<String> allowedSections
    ) {
        return allowedSections.stream().anyMatch(
                section -> path.equals(section)
                        || path.startsWith(section + "."));
    }

    private static String replaceTopLevelSections(
            String original,
            String serializedCandidate,
            Collection<String> sectionNames
    ) throws IOException {
        String lineEnding = lineEnding(original);
        String updated = original;
        for (String section : sectionNames) {
            RawSpan candidate = findTopLevelSpan(
                    serializedCandidate,
                    section,
                    true);
            String replacement = normalizeLineEndings(
                    serializedCandidate.substring(
                            candidate.start(),
                            candidate.endExclusive()),
                    lineEnding);
            RawSpan existing = findTopLevelSpan(updated, section, false);
            if (existing == null) {
                if (!updated.isEmpty()
                        && !endsWithLineEnding(updated)) {
                    updated += lineEnding;
                }
                updated += replacement;
                continue;
            }
            updated = updated.substring(0, existing.start())
                    + replacement
                    + updated.substring(existing.endExclusive());
        }
        return updated;
    }

    private static RawSpan findTopLevelSpan(
            String raw,
            String section,
            boolean required
    ) throws IOException {
        List<RawLine> lines = rawLines(raw);
        int found = -1;
        for (int index = 0; index < lines.size(); index++) {
            if (!topLevelKey(lines.get(index).content(), section)) {
                continue;
            }
            if (found >= 0) {
                throw new IOException(
                        "Top-level config section is ambiguous: " + section);
            }
            found = index;
        }
        if (found < 0) {
            if (required) {
                throw new IOException(
                        "Updated config section is missing: " + section);
            }
            return null;
        }

        int end = lines.get(found).endExclusive();
        for (int index = found + 1; index < lines.size(); index++) {
            RawLine line = lines.get(index);
            String content = line.content();
            if (!content.isBlank()
                    && !Character.isWhitespace(content.charAt(0))
                    && !indentlessSequenceItem(content)) {
                break;
            }
            end = line.endExclusive();
        }
        return new RawSpan(lines.get(found).start(), end);
    }

    private static boolean indentlessSequenceItem(String content) {
        return content.charAt(0) == '-'
                && (content.length() == 1
                || Character.isWhitespace(content.charAt(1)));
    }

    private static boolean topLevelKey(String content, String section) {
        String prefix = section + ":";
        if (!content.startsWith(prefix)) {
            return false;
        }
        return content.length() == prefix.length()
                || Character.isWhitespace(content.charAt(prefix.length()))
                || content.charAt(prefix.length()) == '#';
    }

    private static List<RawLine> rawLines(String raw) {
        List<RawLine> lines = new ArrayList<>();
        Matcher matcher = RAW_LINE_PATTERN.matcher(raw);
        while (matcher.find()) {
            String value = matcher.group();
            if (value.isEmpty()) {
                break;
            }
            lines.add(new RawLine(
                    matcher.start(),
                    matcher.end(),
                    withoutLineEnding(value)));
        }
        return lines;
    }

    private static String withoutLineEnding(String value) {
        int end = value.length();
        while (end > 0) {
            char character = value.charAt(end - 1);
            if (character != '\r' && character != '\n') {
                break;
            }
            end--;
        }
        return value.substring(0, end);
    }

    private static String lineEnding(String raw) {
        if (raw.contains("\r\n")) {
            return "\r\n";
        }
        if (raw.contains("\r")) {
            return "\r";
        }
        return "\n";
    }

    private static String normalizeLineEndings(
            String value,
            String lineEnding
    ) {
        return value.replace("\r\n", "\n")
                .replace('\r', '\n')
                .replace("\n", lineEnding);
    }

    private static boolean endsWithLineEnding(String value) {
        return value.endsWith("\n") || value.endsWith("\r");
    }

    private void retainOriginalBytes(String original, IOException failure) {
        try {
            StrictYamlConfigLoader.LoadedYaml current =
                    StrictYamlConfigLoader.load(configFile);
            if (current.raw().equals(original)) {
                return;
            }
        } catch (IOException ignored) {
            // The target changed or became unsafe; attempt the verified rollback.
        }

        try {
            AtomicConfigWriter.write(
                    configFile,
                    original.getBytes(StandardCharsets.UTF_8));
            if (!StrictYamlConfigLoader.load(configFile).raw().equals(original)) {
                throw new IOException(
                        resourceName + " rollback did not verify.");
            }
        } catch (IOException rollbackFailure) {
            failure.addSuppressed(rollbackFailure);
        }
    }

    private boolean copyMissing(
            ConfigurationSection current,
            ConfigurationSection defaults,
            String path
    ) {
        boolean changed = false;
        for (String key : defaults.getKeys(false)) {
            String childPath = path.isEmpty() ? key : path + "." + key;
            if (!current.contains(childPath)) {
                if (!ConfigMergePolicy.mayRestoreMissingChild(
                        path,
                        childPath,
                        ownerManagedSections)) {
                    continue;
                }
                current.set(childPath, defaults.get(key));
                changed = true;
                continue;
            }
            if (defaults.isConfigurationSection(key)
                    && current.isConfigurationSection(childPath)) {
                changed |= copyMissing(
                        current,
                        defaults.getConfigurationSection(key),
                        childPath);
            }
        }
        return changed;
    }

    private String bundledRaw() throws IOException {
        byte[] bundled = bundledSource.read();
        if (bundled == null) {
            throw new IOException(
                    "Bundled config resource returned no bytes: "
                            + resourceName);
        }
        String raw = decodeUtf8(bundled, "bundled " + resourceName);
        StrictYamlConfigLoader.parse("bundled " + resourceName, raw);
        return raw;
    }

    private static byte[] readResource(
            ShotzokCorePlugin plugin,
            String resourceName
    ) throws IOException {
        try (InputStream input = plugin.getResource(resourceName)) {
            if (input == null) {
                throw new IOException(
                        "Bundled config resource is missing: " + resourceName);
            }
            return input.readAllBytes();
        }
    }

    private static String decodeUtf8(byte[] bytes, String source)
            throws IOException {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException exception) {
            throw new IOException(source + " is not valid UTF-8.", exception);
        }
    }

    private static String boundedReason(IOException exception) {
        String message = exception.getMessage();
        if (message == null || message.isBlank()) {
            return exception.getClass().getSimpleName();
        }
        String singleLine = message.replace('\r', ' ')
                .replace('\n', ' ')
                .trim();
        return singleLine.length() <= 240
                ? singleLine
                : singleLine.substring(0, 237) + "...";
    }

    @FunctionalInterface
    public interface ConfigMigration {
        void apply(YamlConfiguration current, YamlConfiguration defaults)
                throws IOException;
    }

    @FunctionalInterface
    public interface ConfigMutation {
        void apply(YamlConfiguration candidate) throws IOException;
    }

    @FunctionalInterface
    public interface ConfigDecoder<T> {
        T decode(YamlConfiguration candidate) throws IOException;
    }

    public record ReloadResult<T>(boolean accepted, T value) {
    }

    @FunctionalInterface
    interface ResourceSource {
        byte[] read() throws IOException;
    }

    @FunctionalInterface
    interface BackupOperation {
        Path backup(Path source, Path directory) throws IOException;
    }

    @FunctionalInterface
    interface WriteOperation {
        void write(Path target, byte[] contents) throws IOException;
    }

    private record LoadedCandidate<T>(
            YamlConfiguration yaml,
            String raw,
            T decoded
    ) {
    }

    private record RawLine(
            int start,
            int endExclusive,
            String content
    ) {
    }

    private record RawSpan(int start, int endExclusive) {
    }

    private enum SectionMarker {
        INSTANCE
    }
}
