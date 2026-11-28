package com.shotzok.events;

import java.util.ArrayList;
import java.util.List;

final class TournamentDraft {
    static final int MIN_FINAL_FIRST_TO = 1;
    static final int MAX_FINAL_FIRST_TO = 10;

    private final List<String> presetIds = new ArrayList<>(List.of("", "", ""));
    private int finalFirstTo = MIN_FINAL_FIRST_TO;

    String presetId(int stage) {
        return stage >= 1 && stage <= 3 ? presetIds.get(stage - 1) : "";
    }

    void setPresetId(int stage, String presetId) {
        if (stage < 1 || stage > 3) {
            throw new IllegalArgumentException("Tournament stage must be 1-3.");
        }
        presetIds.set(stage - 1, clean(presetId));
    }

    List<String> presetIds() {
        return List.copyOf(presetIds);
    }

    int finalFirstTo() {
        return finalFirstTo;
    }

    void setFinalFirstTo(int finalFirstTo) {
        if (finalFirstTo < MIN_FINAL_FIRST_TO
                || finalFirstTo > MAX_FINAL_FIRST_TO) {
            throw new IllegalArgumentException("Final first-to must be 1-10.");
        }
        this.finalFirstTo = finalFirstTo;
    }

    void increaseFinalFirstTo() {
        if (finalFirstTo < MAX_FINAL_FIRST_TO) {
            finalFirstTo++;
        }
    }

    void decreaseFinalFirstTo() {
        if (finalFirstTo > MIN_FINAL_FIRST_TO) {
            finalFirstTo--;
        }
    }

    void resetFinalFirstTo() {
        finalFirstTo = MIN_FINAL_FIRST_TO;
    }

    boolean complete() {
        return presetIds.stream().noneMatch(String::isBlank);
    }

    boolean distinct() {
        return presetIds.stream().distinct().count() == presetIds.size();
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim().toLowerCase(java.util.Locale.ROOT);
    }
}
