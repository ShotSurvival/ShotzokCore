package com.shotzok.events;

import java.util.Locale;

public enum DisconnectPolicy {
    ELIMINATE,
    GRACE;

    public static DisconnectPolicy parse(String value) {
        if (value == null) {
            return ELIMINATE;
        }
        try {
            return valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return ELIMINATE;
        }
    }
}
