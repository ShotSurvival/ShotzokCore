package com.shotzok.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Map;
import java.util.Objects;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

/** Strict, bounded YAML parsing for owner-facing ShotzokCore configs. */
public final class StrictYamlConfigLoader {
    public static final int DEFAULT_MAX_CODE_POINTS = 2_000_000;
    private static final int MAX_NESTING_DEPTH = 100;

    private StrictYamlConfigLoader() {
    }

    public static LoadedYaml load(Path source) throws IOException {
        return load(source, DEFAULT_MAX_CODE_POINTS);
    }

    public static LoadedYaml load(Path source, int maximumCodePoints)
            throws IOException {
        Objects.requireNonNull(source, "source");
        validateMaximum(maximumCodePoints);

        Path normalizedSource = source.toAbsolutePath().normalize();
        BasicFileAttributes attributes = Files.readAttributes(
                normalizedSource,
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
        if (Files.isSymbolicLink(normalizedSource) || !attributes.isRegularFile()) {
            throw new IOException("Config source must be a regular non-symbolic file: "
                    + normalizedSource);
        }

        int maximumBytes = Math.multiplyExact(maximumCodePoints, 4);
        if (attributes.size() > maximumBytes) {
            throw new IOException(sourceLabel(normalizedSource)
                    + " exceeds the safe YAML size limit.");
        }
        byte[] bytes = readBounded(normalizedSource, maximumBytes);
        String raw = decodeUtf8(bytes, sourceLabel(normalizedSource));
        return parse(sourceLabel(normalizedSource), raw, maximumCodePoints);
    }

    public static LoadedYaml parse(String sourceName, String raw)
            throws IOException {
        return parse(sourceName, raw, DEFAULT_MAX_CODE_POINTS);
    }

    public static LoadedYaml parse(
            String sourceName,
            String raw,
            int maximumCodePoints
    ) throws IOException {
        Objects.requireNonNull(sourceName, "sourceName");
        Objects.requireNonNull(raw, "raw");
        validateMaximum(maximumCodePoints);
        if (sourceName.isBlank()) {
            throw new IllegalArgumentException("sourceName must not be blank");
        }
        if (raw.codePointCount(0, raw.length()) > maximumCodePoints) {
            throw new IOException(sourceName + " exceeds the safe YAML size limit.");
        }

        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setAllowRecursiveKeys(false);
        options.setMaxAliasesForCollections(0);
        options.setNestingDepthLimit(MAX_NESTING_DEPTH);
        options.setCodePointLimit(maximumCodePoints);

        Object root;
        try {
            root = new Yaml(new SafeConstructor(options)).load(raw);
        } catch (YAMLException exception) {
            throw new IOException(sourceName
                    + " contains malformed, duplicate, aliased, or unsafe YAML.",
                    exception);
        }
        if (!(root instanceof Map<?, ?> rootMapping) || rootMapping.isEmpty()) {
            throw new IOException(sourceName
                    + " must contain one non-empty YAML mapping at its root.");
        }

        YamlConfiguration yaml = new YamlConfiguration();
        yaml.options().parseComments(true);
        try {
            yaml.loadFromString(raw);
        } catch (InvalidConfigurationException exception) {
            throw new IOException(sourceName + " is not valid Bukkit YAML.", exception);
        }
        return new LoadedYaml(raw, yaml);
    }

    private static byte[] readBounded(Path source, int maximumBytes)
            throws IOException {
        try (FileChannel channel = FileChannel.open(
                source,
                StandardOpenOption.READ,
                LinkOption.NOFOLLOW_LINKS);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            ByteBuffer buffer = ByteBuffer.allocate(8192);
            int total = 0;
            while (channel.read(buffer) >= 0) {
                buffer.flip();
                int read = buffer.remaining();
                total = Math.addExact(total, read);
                if (total > maximumBytes) {
                    throw new IOException(sourceLabel(source)
                            + " exceeds the safe YAML size limit.");
                }
                output.write(buffer.array(), buffer.position(), read);
                buffer.clear();
            }
            return output.toByteArray();
        } catch (ArithmeticException exception) {
            throw new IOException(sourceLabel(source)
                    + " exceeds the safe YAML size limit.", exception);
        }
    }

    private static String decodeUtf8(byte[] bytes, String sourceName)
            throws IOException {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException exception) {
            throw new IOException(sourceName + " is not valid UTF-8.", exception);
        }
    }

    private static void validateMaximum(int maximumCodePoints) {
        if (maximumCodePoints <= 0
                || maximumCodePoints > Integer.MAX_VALUE / 4) {
            throw new IllegalArgumentException(
                    "maximumCodePoints must be between 1 and "
                            + Integer.MAX_VALUE / 4);
        }
    }

    private static String sourceLabel(Path source) {
        Path fileName = source.getFileName();
        return fileName == null ? source.toString() : fileName.toString();
    }

    public record LoadedYaml(String raw, YamlConfiguration yaml) {
        public LoadedYaml {
            Objects.requireNonNull(raw, "raw");
            Objects.requireNonNull(yaml, "yaml");
        }
    }
}
