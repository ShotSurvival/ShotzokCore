package com.shotzok.core;

import java.util.Collection;
import java.util.Objects;

/** Prevents the default merger from resurrecting owner-deleted collection entries. */
public final class ConfigMergePolicy {
    private ConfigMergePolicy() {
    }

    public static boolean mayRestoreMissingChild(
            String parentPath,
            String childPath,
            Collection<String> ownerManagedEntrySections
    ) {
        Objects.requireNonNull(parentPath, "parentPath");
        Objects.requireNonNull(childPath, "childPath");
        Objects.requireNonNull(ownerManagedEntrySections, "ownerManagedEntrySections");
        if (childPath.isBlank()) {
            throw new IllegalArgumentException("childPath must not be blank");
        }

        for (String ownerManagedPath : ownerManagedEntrySections) {
            if (ownerManagedPath == null || ownerManagedPath.isBlank()) {
                throw new IllegalArgumentException(
                        "owner-managed config paths must not be null or blank");
            }
            if (sameOrDescendant(parentPath, ownerManagedPath)
                    || sameOrDescendant(childPath, ownerManagedPath)
                    || sameOrDescendant(ownerManagedPath, childPath)) {
                return false;
            }
        }
        return true;
    }

    private static boolean sameOrDescendant(String path, String possibleAncestor) {
        return path.equals(possibleAncestor)
                || path.startsWith(possibleAncestor + ".");
    }
}
