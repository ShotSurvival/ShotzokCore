package com.shotzok.events;

import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

final class TournamentManager {
    private final ShotzokEventsPlugin module;
    private final TournamentStore store;
    private TournamentSession active;

    TournamentManager(ShotzokEventsPlugin module) {
        this.module = module;
        this.store = new TournamentStore(
                module.plugin().getDataFolder(),
                module.plugin().getLogger());
    }

    void onEnable() {
        active = store.load().orElse(null);
        if (active != null) {
            module.plugin().getLogger().info(
                    "Recovered tournament " + active.id()
                            + " at stage " + active.stage() + ".");
        }
    }

    boolean createAndStart(Player owner, TournamentDraft draft) {
        if (!store.healthy()) {
            module.message(owner, "tournament-storage-unavailable", Map.of());
            return false;
        }
        if (active != null) {
            module.message(owner, "tournament-already-active", values());
            return false;
        }
        if (module.hasActiveEvent()) {
            module.message(owner, "event-already-active", Map.of(
                    "event", module.activeEventName()));
            return false;
        }
        List<String> errors = validateDraft(draft);
        if (!errors.isEmpty()) {
            module.message(owner, "tournament-invalid", Map.of(
                    "errors", String.join(", ", errors)));
            module.play(owner, "sounds.error");
            return false;
        }
        TournamentSession created = TournamentSession.create(
                draft.presetIds(), draft.finalFirstTo());
        try {
            store.save(created);
        } catch (IOException exception) {
            module.plugin().getLogger().warning(
                    "Could not create tournament: " + exception.getMessage());
            module.message(owner, "tournament-save-failed", Map.of());
            return false;
        }
        active = created;
        if (startCurrentStage(owner)) {
            module.message(owner, "tournament-created", values());
        } else {
            module.message(owner, "tournament-created-paused", values());
        }
        return true;
    }

    boolean startCurrentStage(CommandSender owner) {
        if (active == null) {
            module.message(owner, "no-active-tournament", Map.of());
            return false;
        }
        if (active.stage() > 3) {
            module.message(owner, "tournament-already-finished", values());
            return false;
        }
        if (module.hasActiveEvent()) {
            module.message(owner, "event-already-active", Map.of(
                    "event", module.activeEventName()));
            return false;
        }
        EventPreset preset = module.preset(active.currentPresetId());
        if (preset == null) {
            module.message(owner, "tournament-preset-missing", values());
            return false;
        }
        List<String> presetErrors = EventPresetValidator.validate(
                preset, module.themeIds(), module.data().kits().stream()
                        .map(EventKit::id)
                        .collect(java.util.stream.Collectors.toSet()));
        if (!presetErrors.isEmpty() || preset.maximumWinners() != 1) {
            module.message(owner, "tournament-preset-invalid", Map.of(
                    "event", preset.name(),
                    "errors", presetErrors.isEmpty()
                            ? text("validation-labels.winners", "winner limit")
                            : String.join(", ", presetErrors)));
            return false;
        }
        Set<UUID> eligible = active.eligiblePlayers();
        boolean openEnrollment = active.stage() == 1 && !active.rosterLocked();
        if (!openEnrollment && eligible.size() < 2) {
            module.message(owner, "tournament-not-enough-eligible", values());
            return false;
        }
        TournamentEventContext context = new TournamentEventContext(
                active.id(), active.stage(), eligible, openEnrollment);
        return module.launchTournamentStage(owner, preset.id(), context);
    }

    boolean lockRoster(TournamentEventContext context, Set<UUID> participants) {
        if (!matches(context) || context.stage() != 1) {
            return false;
        }
        if (active.rosterLocked()) {
            return active.roster().containsAll(participants)
                    && participants.size() >= context.minimumPlayers();
        }
        TournamentSession updated;
        try {
            updated = active.lockRoster(new LinkedHashSet<>(participants));
            store.save(updated);
        } catch (IOException | IllegalArgumentException exception) {
            module.plugin().getLogger().warning(
                    "Could not lock tournament roster: "
                            + exception.getMessage());
            return false;
        }
        active = updated;
        module.broadcast("broadcast-tournament-roster-locked", values());
        return true;
    }

    boolean recordWinner(
            TournamentEventContext context,
            List<UUID> winners
    ) {
        if (!matches(context) || winners.size() != 1) {
            return false;
        }
        TournamentSession updated;
        try {
            updated = active.completeStage(winners.getFirst());
            store.save(updated);
        } catch (IOException | IllegalArgumentException exception) {
            module.plugin().getLogger().warning(
                    "Could not persist tournament stage winner: "
                            + exception.getMessage());
            return false;
        }
        active = updated;
        return true;
    }

    boolean winnerCommandsAllowed(
            TournamentEventContext context,
            UUID winner
    ) {
        return active != null
                && context != null
                && winner != null
                && active.id().equals(context.tournamentId())
                && context.stage() == 3
                && active.stage() == 4
                && winner.equals(active.champion());
    }

    void eventCleaned(TournamentEventContext context, boolean completed) {
        if (active == null || !active.id().equals(context.tournamentId())) {
            return;
        }
        /*
         * The champion is decided and durable once stage 4 is recorded, so the
         * series ends even when this stop reports completed=false because a
         * participant restore is held: that restore keeps its own recovery
         * path (and the champion's queued prize waits for it), but the
         * tournament must not stay open and block every new one. Prize
         * commands were queued once when the final point was won and are not
         * touched here.
         */
        if (championDecided(context)) {
            if (!completed) {
                module.plugin().getLogger().warning(
                        "Tournament " + active.id() + " final ended with a held"
                                + " participant restore; the champion is still"
                                + " announced and the restore continues"
                                + " separately.");
            }
            Map<String, String> championValues = values();
            championValues.put("winner", module.playerName(active.champion()));
            module.broadcast("broadcast-tournament-champion", championValues);
            try {
                store.save(null);
                active = null;
            } catch (IOException exception) {
                module.plugin().getLogger().warning(
                        "Could not clear completed tournament state: "
                                + exception.getMessage());
            }
            return;
        }
        if (!completed) {
            module.broadcast("broadcast-tournament-stage-paused", valuesForStage(
                    context.stage()));
            return;
        }
        if (context.stage() == 3 && active.stage() == 3) {
            module.broadcast("broadcast-tournament-final-point", values());
            boolean finalistsOnline = active.eligiblePlayers().stream()
                    .allMatch(uuid -> {
                        Player player = Bukkit.getPlayer(uuid);
                        return player != null && player.isOnline();
                    });
            if (!finalistsOnline) {
                module.broadcast("broadcast-tournament-final-rematch-paused", values());
                return;
            }
            module.broadcast("broadcast-tournament-final-rematch", values());
            if (!startCurrentStage(Bukkit.getConsoleSender())) {
                module.broadcast("broadcast-tournament-final-rematch-paused", values());
            }
            return;
        }
        Map<String, String> next = values();
        next.put("completed_stage", String.valueOf(context.stage()));
        next.put("completed_round", roundName(context.stage()));
        next.put("round", roundName(active.stage()));
        module.broadcast("broadcast-tournament-stage-complete", next);
    }

    /** True once the final (stage 3) produced a durable champion. */
    boolean championDecided(TournamentEventContext context) {
        return active != null
                && context != null
                && active.id().equals(context.tournamentId())
                && context.stage() == 3
                && active.stage() == 4
                && active.champion() != null;
    }

    void cancel(CommandSender sender) {
        if (active == null) {
            module.message(sender, "no-active-tournament", Map.of());
            return;
        }
        Map<String, String> previous = values();
        UUID tournamentId = active.id();
        try {
            store.save(null);
        } catch (IOException exception) {
            module.plugin().getLogger().warning(
                    "Could not cancel tournament: " + exception.getMessage());
            module.message(sender, "tournament-save-failed", Map.of());
            return;
        }
        active = null;
        module.broadcast("broadcast-tournament-cancelled", previous);
        if (module.activeTournamentId().filter(tournamentId::equals).isPresent()) {
            module.stopActive(sender);
        }
    }

    void status(CommandSender sender) {
        if (active == null) {
            module.message(sender, "no-active-tournament", Map.of());
            return;
        }
        module.message(sender, "tournament-status", values());
    }

    boolean hasActive() {
        return active != null;
    }

    TournamentSession active() {
        return active;
    }

    boolean usesPreset(String presetId) {
        return active != null && active.presetIds().contains(clean(presetId));
    }

    List<String> validateDraft(TournamentDraft draft) {
        if (draft == null || !draft.complete()) {
            return List.of(text("text.tournament-errors.three-events", "three events"));
        }
        if (!draft.distinct()) {
            return List.of(text("text.tournament-errors.three-different-events",
                    "three different events"));
        }
        java.util.ArrayList<String> errors = new java.util.ArrayList<>();
        for (int stage = 1; stage <= 3; stage++) {
            EventPreset preset = module.preset(draft.presetId(stage));
            if (preset == null) {
                errors.add(stageText("text.tournament-errors.stage-preset",
                        "stage %stage% preset", stage));
                continue;
            }
            List<String> presetErrors = EventPresetValidator.validate(
                    preset,
                    module.themeIds(),
                    module.data().kits().stream()
                            .map(EventKit::id)
                            .collect(java.util.stream.Collectors.toSet()));
            if (!presetErrors.isEmpty()) {
                errors.add(stageText("text.tournament-errors.stage-invalid",
                        "stage %stage% invalid", stage));
            }
            if (preset.maximumWinners() != 1) {
                errors.add(stageText("text.tournament-errors.stage-one-winner",
                        "stage %stage% must have 1 winner", stage));
            }
        }
        return List.copyOf(errors);
    }

    Map<String, String> values() {
        if (active == null) {
            return new HashMap<>();
        }
        Map<String, String> values = valuesForStage(active.stage());
        values.put("roster", String.valueOf(active.roster().size()));
        values.put("stage_one_winner", playerName(active.stageOneWinner()));
        values.put("stage_two_winner", playerName(active.stageTwoWinner()));
        values.put("champion", playerName(active.champion()));
        values.put("final_first_to", String.valueOf(active.finalFirstTo()));
        values.put("final_match", String.valueOf(active.finalMatchNumber()));
        values.put("finalist_one", playerName(active.stageOneWinner()));
        values.put("finalist_two", playerName(active.stageTwoWinner()));
        values.put("finalist_one_wins", String.valueOf(active.stageOneFinalWins()));
        values.put("finalist_two_wins", String.valueOf(active.stageTwoFinalWins()));
        return values;
    }

    private Map<String, String> valuesForStage(int stage) {
        Map<String, String> values = new HashMap<>();
        values.put("stage", String.valueOf(Math.min(stage, 3)));
        EventPreset preset = active == null || stage > 3
                ? null
                : module.preset(active.presetId(stage));
        values.put("event", preset == null
                ? text("text.tournament-unknown-event", "Unknown")
                : preset.name());
        values.put("stage_one", presetName(1));
        values.put("stage_two", presetName(2));
        values.put("stage_three", presetName(3));
        return values;
    }

    private String presetName(int stage) {
        if (active == null) {
            return text("text.tournament-not-selected", "Not selected");
        }
        EventPreset preset = module.preset(active.presetId(stage));
        return preset == null
                ? text("text.tournament-missing-preset", "Missing preset")
                : preset.name();
    }

    private String playerName(UUID uuid) {
        return uuid == null
                ? text("text.tournament-no-player", "-")
                : module.playerName(uuid);
    }

    /**
     * Owner-configurable text from {@code events.yml}. The fallback is the
     * exact text this code shipped with, so a live file without the key is
     * unchanged.
     */
    private String text(String path, String fallback) {
        org.bukkit.configuration.file.YamlConfiguration config = module.config();
        return config == null ? fallback : config.getString(path, fallback);
    }

    private String stageText(String path, String fallback, int stage) {
        return text(path, fallback).replace("%stage%", String.valueOf(stage));
    }

    private static String roundName(int stage) {
        return switch (stage) {
            case 1 -> "one";
            case 2 -> "two";
            case 3 -> "three";
            default -> String.valueOf(stage);
        };
    }

    private boolean matches(TournamentEventContext context) {
        return active != null
                && context != null
                && active.id().equals(context.tournamentId())
                && active.stage() == context.stage();
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim().toLowerCase(java.util.Locale.ROOT);
    }
}
