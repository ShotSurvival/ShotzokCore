package com.shotzok.core;

import java.util.Locale;

final class LinkCommand {
    private LinkCommand() {
    }

    static String key(String commandName) {
        return switch (commandName == null ? "" : commandName.toLowerCase(Locale.ROOT)) {
            case "discord" -> "discord";
            case "website" -> "website";
            default -> "store";
        };
    }
}
