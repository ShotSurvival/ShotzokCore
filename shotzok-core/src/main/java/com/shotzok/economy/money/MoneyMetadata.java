package com.shotzok.economy.money;

import java.text.Normalizer;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** Bounded, immutable, non-secret transaction context. */
public final class MoneyMetadata {
    public static final int MAXIMUM_ENTRIES = 32;
    public static final int MAXIMUM_KEY_LENGTH = 64;
    public static final int MAXIMUM_VALUE_LENGTH = 512;
    public static final int MAXIMUM_TOTAL_CHARACTERS = 4_096;

    private static final Pattern KEY = Pattern.compile("[a-z0-9][a-z0-9_.-]{0,63}");
    private static final Pattern SENSITIVE_KEY = Pattern.compile(
            "(^|[_.-])(auth|authorization|cookie|email|ip|password|secret|token|webhook)([_.-]|$)");
    private static final MoneyMetadata EMPTY = new MoneyMetadata(Map.of());

    private final Map<String, String> values;

    private MoneyMetadata(Map<String, String> values) {
        this.values = values;
    }

    public static MoneyMetadata empty() {
        return EMPTY;
    }

    public static MoneyMetadata of(Map<String, String> input) {
        Objects.requireNonNull(input, "input");
        if (input.isEmpty()) {
            return EMPTY;
        }
        if (input.size() > MAXIMUM_ENTRIES) {
            throw new IllegalArgumentException("Money metadata contains too many entries.");
        }

        TreeMap<String, String> sorted = new TreeMap<>();
        int characters = 0;
        for (Map.Entry<String, String> entry : input.entrySet()) {
            String key = Normalizer.normalize(
                    Objects.requireNonNull(entry.getKey(), "metadata key"),
                    Normalizer.Form.NFC);
            String value = Normalizer.normalize(
                    Objects.requireNonNull(entry.getValue(), "metadata value"),
                    Normalizer.Form.NFC);
            if (!KEY.matcher(key).matches() || key.length() > MAXIMUM_KEY_LENGTH) {
                throw new IllegalArgumentException("Money metadata key is invalid.");
            }
            if (SENSITIVE_KEY.matcher(key).find()) {
                throw new IllegalArgumentException("Sensitive data is not permitted in Money metadata.");
            }
            if (value.length() > MAXIMUM_VALUE_LENGTH || containsInvalidCharacter(value)) {
                throw new IllegalArgumentException("Money metadata value is invalid.");
            }
            characters = Math.addExact(characters, key.length() + value.length());
            if (characters > MAXIMUM_TOTAL_CHARACTERS) {
                throw new IllegalArgumentException("Money metadata is too large.");
            }
            sorted.put(key, value);
        }
        return new MoneyMetadata(Collections.unmodifiableMap(sorted));
    }

    public Map<String, String> asMap() {
        return values;
    }

    public boolean isEmpty() {
        return values.isEmpty();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof MoneyMetadata metadata && values.equals(metadata.values);
    }

    @Override
    public int hashCode() {
        return values.hashCode();
    }

    @Override
    public String toString() {
        return "MoneyMetadata[keys=" + values.keySet() + "]";
    }

    private static boolean containsInvalidCharacter(String value) {
        return value.codePoints().anyMatch(Character::isISOControl)
                || value.chars().anyMatch(character -> Character.isSurrogate((char) character));
    }
}
