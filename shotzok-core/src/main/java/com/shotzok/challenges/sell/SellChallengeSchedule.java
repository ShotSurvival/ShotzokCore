package com.shotzok.challenges.sell;

import com.shotzok.challenges.ChallengeCategory;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Random;

public final class SellChallengeSchedule {
    /** Today's %reset% text; the code-level default of {@code gui.reset-format}. */
    public static final String DEFAULT_REMAINING_FORMAT = "%hours%h %minutes%m";

    private static final Map<ChallengeCategory, Long> CATEGORY_SEEDS = Map.of(
            ChallengeCategory.FARMING, 0x46A24C91L,
            ChallengeCategory.MOB, 0x4D4F4253L,
            ChallengeCategory.MINING, 0x4D494E45L);

    private final ZoneId zone;
    private final LocalTime resetTime;

    public SellChallengeSchedule(ZoneId zone, LocalTime resetTime) {
        this.zone = java.util.Objects.requireNonNull(zone, "zone");
        this.resetTime = java.util.Objects.requireNonNull(
                resetTime,
                "resetTime");
    }

    /**
     * The cycle containing {@code instant}.
     *
     * <p>Chosen by comparing instants, never local wall-clock times. A reset
     * time inside a spring-forward gap resolves (as {@link ZonedDateTime}
     * does) to the same offset-shifted instant, and one inside an autumn
     * overlap to its earlier occurrence; comparing local times instead put
     * instants from the gap or the repeated hour outside their own cycle and
     * threw.
     */
    public Cycle cycle(Instant instant) {
        LocalDate date = instant.atZone(zone).toLocalDate();
        while (instant.isBefore(boundary(date))) {
            date = date.minusDays(1L);
        }
        while (!instant.isBefore(boundary(date.plusDays(1L)))) {
            date = date.plusDays(1L);
        }
        Instant start = boundary(date);
        Instant end = boundary(date.plusDays(1L));
        if (instant.isBefore(start) || !instant.isBefore(end)) {
            throw new IllegalStateException(
                    "Challenge cycle interval does not contain its instant.");
        }
        return new Cycle(date.toString(), start, end);
    }

    /** Strictly increasing in {@code date}: consecutive resets are 23-25 hours apart. */
    private Instant boundary(LocalDate date) {
        return ZonedDateTime.of(date, resetTime, zone).toInstant();
    }

    public String remaining(Instant instant) {
        return remaining(instant, DEFAULT_REMAINING_FORMAT);
    }

    /**
     * Time until the next reset, rendered with {@code format}
     * ({@code challenges.yml gui.reset-format}). {@code %hours%} is the whole
     * hours left and {@code %minutes%} the remaining minutes (0-59). A blank or
     * missing format falls back to {@link #DEFAULT_REMAINING_FORMAT}.
     */
    public String remaining(Instant instant, String format) {
        long seconds = Math.max(
                0L,
                Duration.between(instant, cycle(instant).end()).getSeconds());
        String pattern = format == null || format.isBlank()
                ? DEFAULT_REMAINING_FORMAT
                : format;
        return pattern
                .replace("%hours%", Long.toString(seconds / 3600L))
                .replace("%minutes%", Long.toString((seconds % 3600L) / 60L));
    }

    public List<SellChallengeDefinition> select(
            Cycle cycle,
            SellChallengeConfig config
    ) {
        long day = LocalDate.parse(cycle.id()).toEpochDay();
        List<SellChallengeDefinition> selected = new ArrayList<>();
        for (ChallengeCategory category : ChallengeCategory.values()) {
            List<SellChallengeDefinition> candidates =
                    new ArrayList<>(config.enabled(category));
            candidates.sort(Comparator.comparing(
                    SellChallengeDefinition::id));
            Collections.shuffle(
                    candidates,
                    new Random(day ^ CATEGORY_SEEDS.get(category)));
            selected.addAll(candidates.stream()
                    .limit(config.selectionCounts().get(category))
                    .toList());
        }
        return List.copyOf(selected);
    }

    public ZoneId zone() {
        return zone;
    }

    public LocalTime resetTime() {
        return resetTime;
    }

    public record Cycle(String id, Instant start, Instant end) {
        public Cycle {
            if (id == null || !id.matches("\\d{4}-\\d{2}-\\d{2}")
                    || start == null
                    || end == null
                    || !start.isBefore(end)) {
                throw new IllegalArgumentException(
                        "Invalid Challenge cycle.");
            }
        }
    }
}
