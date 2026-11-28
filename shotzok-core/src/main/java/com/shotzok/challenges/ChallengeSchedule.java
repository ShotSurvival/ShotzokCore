package com.shotzok.challenges;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

final class ChallengeSchedule {
    private final ZoneId zone;
    private final LocalTime resetTime;

    ChallengeSchedule(ZoneId zone, LocalTime resetTime) {
        this.zone = zone;
        this.resetTime = resetTime;
    }

    String cycleId(Instant instant) {
        ZonedDateTime local = instant.atZone(zone);
        LocalDate date = local.toLocalDate();
        if (local.toLocalTime().isBefore(resetTime)) {
            date = date.minusDays(1);
        }
        return date.toString();
    }

    Instant nextReset(Instant instant) {
        ZonedDateTime local = instant.atZone(zone);
        ZonedDateTime next = local.toLocalDate().atTime(resetTime).atZone(zone);
        if (!next.toInstant().isAfter(instant)) {
            next = local.toLocalDate().plusDays(1).atTime(resetTime).atZone(zone);
        }
        return next.toInstant();
    }

    String remaining(Instant instant) {
        long seconds = Math.max(0L, Duration.between(instant, nextReset(instant)).getSeconds());
        long hours = seconds / 3600L;
        long minutes = (seconds % 3600L) / 60L;
        return hours + "h " + minutes + "m";
    }
}
