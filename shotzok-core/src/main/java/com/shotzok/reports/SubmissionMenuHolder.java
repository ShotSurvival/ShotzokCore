package com.shotzok.reports;

import java.util.UUID;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.jetbrains.annotations.NotNull;

final class SubmissionMenuHolder implements InventoryHolder {
    private final SubmissionType type;
    private final UUID targetId;
    private final String targetName;
    private final String details;
    private final String evidence;
    private Inventory inventory;

    SubmissionMenuHolder(SubmissionType type, UUID targetId, String targetName, String details, String evidence) {
        this.type = type;
        this.targetId = targetId;
        this.targetName = targetName;
        this.details = details;
        this.evidence = evidence;
    }

    SubmissionType type() { return type; }
    UUID targetId() { return targetId; }
    String targetName() { return targetName; }
    String details() { return details; }
    String evidence() { return evidence; }
    void inventory(Inventory inventory) { this.inventory = inventory; }
    @Override public @NotNull Inventory getInventory() { return inventory; }
}
