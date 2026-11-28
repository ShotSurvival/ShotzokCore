package com.shotzok.core;

import java.util.Map;
import java.util.Objects;

record RtpCommandSnapshot(
        boolean enabled,
        String permission,
        RtpTargetProfile target,
        Map<String, String> messages,
        Map<String, RtpMessageDelivery> delivery
) {
    RtpCommandSnapshot {
        Objects.requireNonNull(permission, "permission");
        Objects.requireNonNull(target, "target");
        messages = Map.copyOf(Objects.requireNonNull(messages, "messages"));
        delivery = Map.copyOf(Objects.requireNonNull(delivery, "delivery"));
        if (permission.isBlank() || permission.length() > 128) {
            throw new IllegalArgumentException("Invalid RTP command permission.");
        }
    }
}
