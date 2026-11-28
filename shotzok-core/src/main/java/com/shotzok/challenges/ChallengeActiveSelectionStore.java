package com.shotzok.challenges;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;

final class ChallengeActiveSelectionStore {
    private final File file;
    private final Logger logger;
    private String cachedCycle = "";
    private Optional<List<String>> cachedSelection = Optional.empty();

    ChallengeActiveSelectionStore(File dataFolder, Logger logger) {
        this.file = new File(dataFolder, "active-selection.yml");
        this.logger = logger;
    }

    synchronized Optional<List<String>> selection(String cycleId) {
        if (cycleId.equals(cachedCycle)) {
            return cachedSelection;
        }
        cachedCycle = cycleId;
        if (!file.isFile()) {
            cachedSelection = Optional.empty();
            return cachedSelection;
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        if (!cycleId.equals(yaml.getString("cycle", ""))) {
            cachedSelection = Optional.empty();
            return cachedSelection;
        }
        cachedSelection = Optional.of(normalize(yaml.getStringList("definitions")));
        return cachedSelection;
    }

    synchronized boolean save(String cycleId, List<String> definitionIds) {
        YamlConfiguration yaml = new YamlConfiguration();
        List<String> normalized = normalize(definitionIds);
        yaml.set("cycle", cycleId);
        yaml.set("definitions", normalized);
        try {
            File folder = file.getParentFile();
            if (!folder.exists() && !folder.mkdirs()) {
                logger.warning("Could not create challenge data folder.");
                return false;
            }
            File temporary = new File(folder, file.getName() + ".tmp");
            Files.writeString(temporary.toPath(), yaml.saveToString(), StandardCharsets.UTF_8);
            try {
                Files.move(
                        temporary.toPath(),
                        file.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            cachedCycle = cycleId;
            cachedSelection = Optional.of(normalized);
            return true;
        } catch (IOException exception) {
            logger.severe("Could not save today's Challenge selection: " + exception.getMessage());
            return false;
        }
    }

    private List<String> normalize(List<String> definitionIds) {
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        for (String id : definitionIds) {
            if (id != null && !id.isBlank()) {
                unique.add(id.trim());
            }
        }
        return List.copyOf(unique);
    }
}
