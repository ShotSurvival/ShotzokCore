package com.shotzok.economy.bank;

import java.util.UUID;

public record DupeCase(long id, UUID serial, long valueCents, String status,
                       String reviewer, long updatedAtMillis, boolean frozen, String latestEvidence,
                       String detectionAction, String detectionEvidence) {
    public DupeCase(long id, UUID serial, long valueCents, String status, String reviewer, long updatedAtMillis, boolean frozen, String latestEvidence) {
        this(id, serial, valueCents, status, reviewer, updatedAtMillis, frozen, latestEvidence, "DUPLICATE", latestEvidence);
    }
}
