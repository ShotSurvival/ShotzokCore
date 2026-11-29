package com.shotzok.advancementxp.config;

import com.shotzok.core.AtomicConfigWriter;
import com.shotzok.core.StrictYamlConfigLoader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Objects;
import java.util.function.Consumer;
import org.bukkit.configuration.file.YamlConfiguration;

/** Strict active-config lifecycle and one-time legacy conversion. */
public final class AdvancementKeyConfigLoader {
    private final Path activeFile;
    private final Path legacyFile;
    private final Consumer<String> warning;
    private final WriteOperation writeOperation;
    private final BundledDefault bundledDefault;
    private LoadedConfig active = LoadedConfig.disabled();

    public AdvancementKeyConfigLoader(
            Path activeFile,
            Path legacyFile,
            Consumer<String> warning
    ) {
        this(activeFile, legacyFile, warning, AtomicConfigWriter::write, () -> null);
    }

    /**
     * @param bundledDefault the reviewed advancement-keys.yml shipped in the
     *     JAR, used only on a fresh install where neither an active table nor
     *     a live legacy XP table exists; returns {@code null} when absent
     */
    public AdvancementKeyConfigLoader(
            Path activeFile,
            Path legacyFile,
            Consumer<String> warning,
            BundledDefault bundledDefault
    ) {
        this(activeFile, legacyFile, warning, AtomicConfigWriter::write, bundledDefault);
    }

    AdvancementKeyConfigLoader(
            Path activeFile,
            Path legacyFile,
            Consumer<String> warning,
            WriteOperation writeOperation
    ) {
        this(activeFile, legacyFile, warning, writeOperation, () -> null);
    }

    AdvancementKeyConfigLoader(
            Path activeFile,
            Path legacyFile,
            Consumer<String> warning,
            WriteOperation writeOperation,
            BundledDefault bundledDefault
    ) {
        this.bundledDefault = Objects.requireNonNull(bundledDefault, "bundledDefault");
        this.activeFile = Objects.requireNonNull(activeFile, "activeFile")
                .toAbsolutePath()
                .normalize();
        this.legacyFile = Objects.requireNonNull(legacyFile, "legacyFile")
                .toAbsolutePath()
                .normalize();
        this.warning = Objects.requireNonNull(warning, "warning");
        this.writeOperation = Objects.requireNonNull(
                writeOperation,
                "writeOperation");
    }

    public LoadedConfig loadInitial() {
        try {
            LoadedConfig candidate = loadOrConvert();
            active = candidate;
            return candidate;
        } catch (IOException exception) {
            active = LoadedConfig.disabled();
            warning.accept(
                    "Advancement Key rewards are disabled because their "
                            + "configuration was rejected: "
                            + boundedReason(exception));
            return active;
        }
    }

    public boolean reload() {
        try {
            LoadedConfig candidate = loadActive();
            active = candidate;
            return true;
        } catch (IOException exception) {
            warning.accept(
                    "Advancement Key reload rejected; the previous validated "
                            + "reward configuration remains active: "
                            + boundedReason(exception));
            return false;
        }
    }

    public LoadedConfig active() {
        return active;
    }

    private LoadedConfig loadOrConvert() throws IOException {
        if (Files.exists(activeFile, LinkOption.NOFOLLOW_LINKS)) {
            return loadActive();
        }
        if (!Files.exists(legacyFile, LinkOption.NOFOLLOW_LINKS)) {
            return installBundledDefault();
        }

        StrictYamlConfigLoader.LoadedYaml legacy =
                StrictYamlConfigLoader.load(legacyFile);
        AdvancementKeyRewards rewards =
                AdvancementKeyRewards.fromLegacy(legacy.yaml());
        YamlConfiguration generated = rewards.toActiveYaml();
        String serialized = generated.saveToString();
        StrictYamlConfigLoader.LoadedYaml validated =
                StrictYamlConfigLoader.parse(
                        "generated advancement-keys.yml",
                        serialized);
        AdvancementKeyRewards activeRewards =
                AdvancementKeyRewards.fromActive(validated.yaml());
        writeOperation.write(
                activeFile,
                serialized.getBytes(StandardCharsets.UTF_8));
        return new LoadedConfig(validated.yaml(), activeRewards, true);
    }

    /**
     * Fresh install: no active table and no legacy XP table to convert. The
     * reviewed bundled table is validated before it is written, so a broken
     * JAR still fails closed with rewards disabled.
     */
    private LoadedConfig installBundledDefault() throws IOException {
        byte[] bundled = bundledDefault.read();
        if (bundled == null) {
            throw new IOException(
                    "Neither an active nor a live legacy reward config exists.");
        }
        StrictYamlConfigLoader.LoadedYaml validated = StrictYamlConfigLoader.parse(
                "bundled advancement-keys.yml",
                new String(bundled, StandardCharsets.UTF_8));
        AdvancementKeyRewards rewards = AdvancementKeyRewards.fromActive(validated.yaml());
        Path parent = activeFile.getParent();
        if (parent != null && Files.notExists(parent, LinkOption.NOFOLLOW_LINKS)) {
            Files.createDirectories(parent);
        }
        writeOperation.write(activeFile, bundled);
        return new LoadedConfig(validated.yaml(), rewards, false);
    }

    private LoadedConfig loadActive() throws IOException {
        StrictYamlConfigLoader.LoadedYaml loaded =
                StrictYamlConfigLoader.load(activeFile);
        AdvancementKeyRewards rewards =
                AdvancementKeyRewards.fromActive(loaded.yaml());
        return new LoadedConfig(loaded.yaml(), rewards, false);
    }

    private static String boundedReason(IOException exception) {
        String message = exception.getMessage();
        if (message == null || message.isBlank()) {
            return exception.getClass().getSimpleName();
        }
        String singleLine = message.replace('\r', ' ').replace('\n', ' ');
        return singleLine.length() <= 240
                ? singleLine
                : singleLine.substring(0, 240) + "...";
    }

    /** Reads the bundled default table; returns {@code null} when it is absent. */
    @FunctionalInterface
    public interface BundledDefault {
        byte[] read() throws IOException;
    }

    public record LoadedConfig(
            YamlConfiguration yaml,
            AdvancementKeyRewards rewards,
            boolean converted
    ) {
        public LoadedConfig {
            Objects.requireNonNull(yaml, "yaml");
            Objects.requireNonNull(rewards, "rewards");
        }

        static LoadedConfig disabled() {
            return new LoadedConfig(
                    new YamlConfiguration(),
                    AdvancementKeyRewards.disabled(),
                    false);
        }
    }

    @FunctionalInterface
    interface WriteOperation {
        void write(Path target, byte[] contents) throws IOException;
    }
}
