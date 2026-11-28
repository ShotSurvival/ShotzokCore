package com.shotzok.challenges.sell;

import com.shotzok.challenges.ChallengeCategory;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.bukkit.configuration.file.YamlConfiguration;

public record SellChallengeConfig(
        boolean enabled,
        ZoneId zone,
        LocalTime resetTime,
        Map<ChallengeCategory, Integer> selectionCounts,
        List<SellChallengeDefinition> definitions,
        int busyTimeoutMillis,
        int queueCapacity,
        int shutdownTimeoutMillis,
        int backupRetentionCount,
        boolean integrityCheckOnStartup,
        int consumerBatchSize,
        int idleDelayMillis,
        int retryDelayMillis,
        String fingerprint,
        YamlConfiguration view
) {
    public SellChallengeConfig {
        Objects.requireNonNull(zone, "zone");
        Objects.requireNonNull(resetTime, "resetTime");
        selectionCounts = Map.copyOf(Objects.requireNonNull(
                selectionCounts,
                "selectionCounts"));
        definitions = List.copyOf(Objects.requireNonNull(
                definitions,
                "definitions"));
        if (definitions.isEmpty()) {
            throw new IllegalArgumentException(
                    "At least one Challenge definition is required.");
        }
        for (ChallengeCategory category : ChallengeCategory.values()) {
            int available = (int) definitions.stream()
                    .filter(SellChallengeDefinition::enabled)
                    .filter(definition -> definition.category() == category)
                    .count();
            int selected = selectionCounts.getOrDefault(category, -1);
            if (selected < 0 || selected > available) {
                throw new IllegalArgumentException(
                        "Challenge selection count for " + category
                                + " exceeds its enabled definition pool.");
            }
        }
        if (busyTimeoutMillis < 100 || busyTimeoutMillis > 60_000
                || queueCapacity < 16 || queueCapacity > 65_536
                || shutdownTimeoutMillis < busyTimeoutMillis + 1_000
                || shutdownTimeoutMillis > 120_000
                || backupRetentionCount < 1
                || backupRetentionCount > 100
                || consumerBatchSize < 1 || consumerBatchSize > 100
                || idleDelayMillis < 100 || idleDelayMillis > 60_000
                || retryDelayMillis < 100 || retryDelayMillis > 300_000) {
            throw new IllegalArgumentException(
                    "Challenge database/consumer limits are outside safe bounds.");
        }
        if (!integrityCheckOnStartup) {
            throw new IllegalArgumentException(
                    "Challenge startup integrity checking is mandatory.");
        }
        if (fingerprint == null || !fingerprint.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException(
                    "Challenge configuration fingerprint must be SHA-256.");
        }
        Objects.requireNonNull(view, "view");
    }

    public List<SellChallengeDefinition> enabled(ChallengeCategory category) {
        return definitions.stream()
                .filter(SellChallengeDefinition::enabled)
                .filter(definition -> definition.category() == category)
                .toList();
    }

    public SellChallengeDefinition definition(String id) {
        return definitions.stream()
                .filter(definition -> definition.id().equals(id))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "Unknown Challenge definition: " + id));
    }
}
