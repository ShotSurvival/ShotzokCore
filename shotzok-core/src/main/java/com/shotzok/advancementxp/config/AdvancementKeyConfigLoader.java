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
    private LoadedConfig active = LoadedConfig.disabled();

    public AdvancementKeyConfigLoader(
            Path activeFile,
            Path legacyFile,
            Consumer<String> warning
    ) {
        this(activeFile, legacyFile, warning, AtomicConfigWriter::write);
    }

    AdvancementKeyConfigLoader(
            Path activeFile,
            Path legacyFile,
            Consumer<String> warning,
            WriteOperation writeOperation
    ) {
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
            throw new IOException(
                    "Neither an active nor a live legacy reward config exists.");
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
