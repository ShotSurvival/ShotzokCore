package com.shotzok.settings;

import com.shotzok.core.text.ConfigText;
import net.kyori.adventure.text.Component;

public final class Text {
    private Text() {
    }

    public static Component legacy(String input) {
        return ConfigText.item(input == null ? "" : input, java.util.Map.of());
    }
}
