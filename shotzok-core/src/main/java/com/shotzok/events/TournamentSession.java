package com.shotzok.events;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

record TournamentSession(
        UUID id,
        List<String> presetIds,
        int stage,
        Set<UUID> roster,
        UUID stageOneWinner,
        UUID stageTwoWinner,
        UUID champion,
        int finalFirstTo,
        int stageOneFinalWins,
        int stageTwoFinalWins
) {
    TournamentSession {
        if (id == null) {
            throw new IllegalArgumentException("Tournament id is required.");
        }
        presetIds = List.copyOf(presetIds == null ? List.of() : presetIds);
        if (presetIds.size() != 3 || presetIds.stream().anyMatch(
                value -> value == null || value.isBlank())) {
            throw new IllegalArgumentException("A tournament requires three preset ids.");
        }
        if (stage < 1 || stage > 4) {
            throw new IllegalArgumentException("Tournament stage must be 1-4.");
        }
        if (finalFirstTo < TournamentDraft.MIN_FINAL_FIRST_TO
                || finalFirstTo > TournamentDraft.MAX_FINAL_FIRST_TO) {
            throw new IllegalArgumentException("Final first-to must be 1-10.");
        }
        if (stageOneFinalWins < 0 || stageTwoFinalWins < 0
                || stageOneFinalWins > finalFirstTo
                || stageTwoFinalWins > finalFirstTo) {
            throw new IllegalArgumentException("Invalid tournament final score.");
        }
        roster = Set.copyOf(roster == null ? Set.of() : roster);
        if (stage >= 2 && (roster.size() < 3
                || stageOneWinner == null
                || !roster.contains(stageOneWinner))) {
            throw new IllegalArgumentException(
                    "Advanced tournament state requires a valid stage-one winner.");
        }
        if (stage >= 3 && (stageTwoWinner == null
                || stageTwoWinner.equals(stageOneWinner)
                || !roster.contains(stageTwoWinner))) {
            throw new IllegalArgumentException(
                    "Final tournament state requires two distinct finalists.");
        }
        if (stage == 4 && (champion == null
                || !Set.of(stageOneWinner, stageTwoWinner).contains(champion))) {
            throw new IllegalArgumentException(
                    "Completed tournament state requires a finalist champion.");
        }
        if (stage < 3 && (stageOneFinalWins != 0 || stageTwoFinalWins != 0)) {
            throw new IllegalArgumentException(
                    "Final scores cannot exist before the final stage.");
        }
        if (stage == 3 && (champion != null
                || stageOneFinalWins >= finalFirstTo
                || stageTwoFinalWins >= finalFirstTo)) {
            throw new IllegalArgumentException(
                    "An active final cannot already have a champion.");
        }
        int championWins = champion != null && champion.equals(stageOneWinner)
                ? stageOneFinalWins
                : stageTwoFinalWins;
        int runnerUpWins = champion != null && champion.equals(stageOneWinner)
                ? stageTwoFinalWins
                : stageOneFinalWins;
        if (stage == 4 && (championWins != finalFirstTo
                || runnerUpWins >= finalFirstTo)) {
            throw new IllegalArgumentException(
                    "The champion must have reached the final target.");
        }
    }

    static TournamentSession create(List<String> presetIds) {
        return create(presetIds, 1);
    }

    static TournamentSession create(List<String> presetIds, int finalFirstTo) {
        return new TournamentSession(
                UUID.randomUUID(), presetIds, 1, Set.of(), null, null, null,
                finalFirstTo, 0, 0);
    }

    String presetId(int requestedStage) {
        if (requestedStage < 1 || requestedStage > 3) {
            return "";
        }
        return presetIds.get(requestedStage - 1);
    }

    String currentPresetId() {
        return stage <= 3 ? presetId(stage) : "";
    }

    boolean rosterLocked() {
        return !roster.isEmpty();
    }

    TournamentSession lockRoster(Set<UUID> participants) {
        if (stage != 1 || rosterLocked()) {
            return this;
        }
        Set<UUID> locked = new LinkedHashSet<>(participants == null
                ? Set.of()
                : participants);
        if (locked.size() < 3) {
            throw new IllegalArgumentException(
                    "A tournament requires at least three entrants.");
        }
        return new TournamentSession(
                id, presetIds, stage, locked, null, null, null,
                finalFirstTo, 0, 0);
    }

    Set<UUID> eligiblePlayers() {
        return switch (stage) {
            case 1 -> roster;
            case 2 -> without(roster, stageOneWinner);
            case 3 -> finalists();
            default -> Set.of();
        };
    }

    TournamentSession completeStage(UUID winner) {
        if (winner == null) {
            throw new IllegalArgumentException("Tournament stage winner is required.");
        }
        return switch (stage) {
            case 1 -> {
                if (!roster.contains(winner)) {
                    throw new IllegalArgumentException("Stage-one winner is not in the roster.");
                }
                yield new TournamentSession(
                        id, presetIds, 2, roster, winner, null, null,
                        finalFirstTo, 0, 0);
            }
            case 2 -> {
                if (!eligiblePlayers().contains(winner)) {
                    throw new IllegalArgumentException("Stage-two winner is not eligible.");
                }
                yield new TournamentSession(
                        id, presetIds, 3, roster, stageOneWinner, winner, null,
                        finalFirstTo, 0, 0);
            }
            case 3 -> {
                if (!eligiblePlayers().contains(winner)) {
                    throw new IllegalArgumentException("Champion is not a finalist.");
                }
                int firstWins = stageOneFinalWins
                        + (winner.equals(stageOneWinner) ? 1 : 0);
                int secondWins = stageTwoFinalWins
                        + (winner.equals(stageTwoWinner) ? 1 : 0);
                boolean completed = firstWins >= finalFirstTo
                        || secondWins >= finalFirstTo;
                yield new TournamentSession(
                        id, presetIds, completed ? 4 : 3, roster,
                        stageOneWinner, stageTwoWinner,
                        completed ? winner : null, finalFirstTo,
                        firstWins, secondWins);
            }
            default -> throw new IllegalStateException("Tournament is already complete.");
        };
    }

    int finalWins(UUID finalist) {
        if (finalist == null) {
            return 0;
        }
        if (finalist.equals(stageOneWinner)) {
            return stageOneFinalWins;
        }
        if (finalist.equals(stageTwoWinner)) {
            return stageTwoFinalWins;
        }
        return 0;
    }

    int finalMatchNumber() {
        int completedMatches = stageOneFinalWins + stageTwoFinalWins;
        return stage == 4 ? completedMatches : completedMatches + 1;
    }

    private Set<UUID> finalists() {
        if (stageOneWinner == null || stageTwoWinner == null
                || stageOneWinner.equals(stageTwoWinner)) {
            return Set.of();
        }
        return Set.of(stageOneWinner, stageTwoWinner);
    }

    private static Set<UUID> without(Set<UUID> source, UUID excluded) {
        if (source.isEmpty() || excluded == null) {
            return source;
        }
        Set<UUID> result = new LinkedHashSet<>(source);
        result.remove(excluded);
        return Set.copyOf(result);
    }
}
