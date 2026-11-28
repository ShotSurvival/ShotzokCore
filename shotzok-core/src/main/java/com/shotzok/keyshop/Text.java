package com.shotzok.keyshop;

import com.shotzok.core.text.ConfigText;
import java.util.Map;
import net.kyori.adventure.text.Component;

public final class Text {
    private Text() {
    }

    public static Component legacy(String input) {
        return ConfigText.item(input == null ? "" : input, Map.of());
    }
}
