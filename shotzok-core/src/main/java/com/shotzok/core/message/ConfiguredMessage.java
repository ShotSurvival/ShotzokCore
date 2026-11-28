package com.shotzok.core.message;

import com.shotzok.core.text.ConfigText;
import java.util.Map;
import java.util.Objects;
import net.kyori.adventure.text.Component;

/** Immutable player feedback decoded from either legacy or canonical config. */
public record ConfiguredMessage(String text, MessageDelivery delivery) {
    public ConfiguredMessage {
        text = Objects.requireNonNull(text, "text");
        delivery = Objects.requireNonNull(delivery, "delivery");
    }

    public boolean sendsPacket() {
        return delivery != MessageDelivery.DISABLED && !text.isBlank();
    }

    /** Adds feature chrome without turning a blank/disabled message into output. */
    public ConfiguredMessage prefixed(String prefix) {
        Objects.requireNonNull(prefix, "prefix");
        return sendsPacket() ? new ConfiguredMessage(prefix + text, delivery) : this;
    }

    public Component render(Map<String, String> literalPlaceholders) {
        return ConfigText.parse(text, literalPlaceholders);
    }
}
