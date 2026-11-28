package com.shotzok.events;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

final class TournamentStore {
    private final File file;
    private final Logger logger;
    private boolean healthy = true;

    TournamentStore(File pluginDataFolder, Logger logger) {
        this.file = new File(
                new File(new File(pluginDataFolder, "data"), "events"),
                "tournament.yml");
        this.logger = logger;
    }

    Optional<TournamentSession> load() {
        if (!file.isFile()) {
            return Optional.empty();
        }
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.load(file);
            if (!yaml.contains("active.id")) {
                return Optional.empty();
            }
            UUID id = UUID.fromString(required(yaml, "active.id"));
            List<String> presetIds = yaml.getStringList("active.preset-ids");
            int stage = yaml.getInt("active.stage", 0);
            Set<UUID> roster = new LinkedHashSet<>();
            for (String raw : yaml.getStringList("active.roster")) {
                roster.add(UUID.fromString(raw));
            }
            UUID stageOneWinner = optionalUuid(
                    yaml.getString("active.stage-one-winner"));
            UUID stageTwoWinner = optionalUuid(
                    yaml.getString("active.stage-two-winner"));
            UUID champion = optionalUuid(yaml.getString("active.champion"));
            int finalFirstTo = yaml.getInt("active.final-first-to", 1);
            int stageOneFinalWins = yaml.contains(
                    "active.stage-one-final-wins")
                    ? yaml.getInt("active.stage-one-final-wins")
                    : legacyChampionWins(champion, stageOneWinner, finalFirstTo);
            int stageTwoFinalWins = yaml.contains(
                    "active.stage-two-final-wins")
                    ? yaml.getInt("active.stage-two-final-wins")
                    : legacyChampionWins(champion, stageTwoWinner, finalFirstTo);
            return Optional.of(new TournamentSession(
                    id,
                    presetIds,
                    stage,
                    roster,
                    stageOneWinner,
                    stageTwoWinner,
                    champion,
                    finalFirstTo,
                    stageOneFinalWins,
                    stageTwoFinalWins));
        } catch (IOException | InvalidConfigurationException
                 | IllegalArgumentException exception) {
            healthy = false;
            logger.severe("Could not load tournament state: "
                    + exception.getMessage());
            return Optional.empty();
        }
    }

    synchronized void save(TournamentSession session) throws IOException {
        ensureHealthy();
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("version", 2);
        if (session != null) {
            yaml.set("active.id", session.id().toString());
            yaml.set("active.preset-ids", session.presetIds());
            yaml.set("active.stage", session.stage());
            yaml.set("active.roster", session.roster().stream()
                    .map(UUID::toString)
                    .sorted()
                    .toList());
            yaml.set("active.stage-one-winner", uuid(session.stageOneWinner()));
            yaml.set("active.stage-two-winner", uuid(session.stageTwoWinner()));
            yaml.set("active.champion", uuid(session.champion()));
            yaml.set("active.final-first-to", session.finalFirstTo());
            yaml.set("active.stage-one-final-wins", session.stageOneFinalWins());
            yaml.set("active.stage-two-final-wins", session.stageTwoFinalWins());
        }
        atomicSave(yaml);
    }

    boolean healthy() {
        return healthy;
    }

    private void ensureHealthy() throws IOException {
        if (!healthy) {
            throw new IOException(
                    "Refusing to overwrite malformed tournament state.");
        }
    }

    private void atomicSave(YamlConfiguration yaml) throws IOException {
        File parent = file.getParentFile();
        if (parent != null) {
            Files.createDirectories(parent.toPath());
        }
        File temporary = new File(
                parent, file.getName() + "." + UUID.randomUUID() + ".tmp");
        yaml.save(temporary);
        try {
            Files.move(temporary.toPath(), file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(temporary.toPath(), file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary.toPath());
        }
    }

    private static String required(YamlConfiguration yaml, String path) {
        String value = yaml.getString(path);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing tournament field: " + path);
        }
        return value;
    }

    private static UUID optionalUuid(String value) {
        return value == null || value.isBlank() ? null : UUID.fromString(value);
    }

    private static String uuid(UUID value) {
        return value == null ? null : value.toString();
    }

    private static int legacyChampionWins(
            UUID champion,
            UUID finalist,
            int target
    ) {
        return champion != null && champion.equals(finalist) ? target : 0;
    }
}
