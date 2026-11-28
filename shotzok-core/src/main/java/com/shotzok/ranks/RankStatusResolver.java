package com.shotzok.ranks;

import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.ToIntFunction;

/** Pure selection policy for the rank shown by {@code /checkrank}. */
final class RankStatusResolver {
    private RankStatusResolver() {
    }

    static Optional<RankStatus> resolve(
            String primaryGroup,
            Collection<Membership> memberships,
            Set<String> ignoredGroups,
            ToIntFunction<String> groupWeight,
            Instant now
    ) {
        Objects.requireNonNull(memberships, "memberships");
        Objects.requireNonNull(ignoredGroups, "ignoredGroups");
        Objects.requireNonNull(groupWeight, "groupWeight");
        Objects.requireNonNull(now, "now");

        String primary = normalize(primaryGroup);
        Set<String> ignored = ignoredGroups.stream()
                .map(RankStatusResolver::normalize)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        Comparator<Membership> priority = Comparator
                .comparingInt((Membership membership) ->
                        groupWeight.applyAsInt(membership.groupName()))
                .thenComparing(membership -> membership.expiry() == null)
                .thenComparing(Membership::groupName,
                        String.CASE_INSENSITIVE_ORDER);

        Optional<Membership> primaryMembership = active(memberships, ignored, now)
                .filter(membership -> normalize(membership.groupName()).equals(primary))
                .max(priority);
        if (primaryMembership.isPresent()) {
            return Optional.of(status(primaryMembership.orElseThrow()));
        }

        Optional<Membership> bestDirect = active(memberships, ignored, now)
                .max(priority);
        if (bestDirect.isPresent()) {
            return Optional.of(status(bestDirect.orElseThrow()));
        }

        boolean primaryWasExplicit = memberships.stream()
                .filter(Objects::nonNull)
                .anyMatch(membership -> normalize(
                        membership.groupName()).equals(primary));
        if (!primary.isBlank() && !ignored.contains(primary)
                && !primaryWasExplicit) {
            return Optional.of(new RankStatus(primaryGroup, null));
        }
        return Optional.empty();
    }

    private static java.util.stream.Stream<Membership> active(
            Collection<Membership> memberships,
            Set<String> ignored,
            Instant now
    ) {
        return memberships.stream()
                .filter(Objects::nonNull)
                .filter(Membership::active)
                .filter(membership -> !normalize(membership.groupName()).isBlank())
                .filter(membership -> !ignored.contains(normalize(
                        membership.groupName())))
                .filter(membership -> membership.expiry() == null
                        || membership.expiry().isAfter(now));
    }

    private static RankStatus status(Membership membership) {
        return new RankStatus(membership.groupName(), membership.expiry());
    }

    private static String normalize(String group) {
        return group == null ? "" : group.trim().toLowerCase(Locale.ROOT);
    }

    record Membership(String groupName, Instant expiry, boolean active) {
        Membership(String groupName, Instant expiry) {
            this(groupName, expiry, true);
        }

        Membership {
            groupName = groupName == null ? "" : groupName.trim();
        }
    }

    record RankStatus(String groupName, Instant expiry) {
        RankStatus {
            groupName = groupName == null ? "" : groupName.trim();
        }

        boolean temporary() {
            return expiry != null;
        }
    }
}
