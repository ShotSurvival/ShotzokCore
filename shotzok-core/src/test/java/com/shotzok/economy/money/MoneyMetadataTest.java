package com.shotzok.economy.money;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class MoneyMetadataTest {
    @Test
    void sortsNormalizesAndDefensivelyFreezesMetadata() {
        Map<String, String> source = new LinkedHashMap<>();
        source.put("shop.item", "Cafe\u0301");
        source.put("actor", "console");

        MoneyMetadata metadata = MoneyMetadata.of(source);
        source.put("later", "mutation");

        assertEquals(List.of("actor", "shop.item"), List.copyOf(metadata.asMap().keySet()));
        assertEquals("Caf\u00e9", metadata.asMap().get("shop.item"));
        assertFalse(metadata.asMap().containsKey("later"));
        assertThrows(
                UnsupportedOperationException.class,
                () -> metadata.asMap().put("another", "value"));
        assertSame(MoneyMetadata.empty(), MoneyMetadata.of(Map.of()));
        assertTrue(MoneyMetadata.empty().isEmpty());
    }

    @Test
    void rejectsSensitiveInvalidAndControlBearingMetadata() {
        for (String key : List.of(
                "token",
                "auth.token",
                "player_ip",
                "webhook-url",
                "email",
                "UPPER",
                ".prefix",
                "contains space")) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> MoneyMetadata.of(Map.of(key, "value")),
                    () -> "Expected metadata key rejection for " + key);
        }

        assertThrows(
                IllegalArgumentException.class,
                () -> MoneyMetadata.of(Map.of("note", "line1\nline2")));
        assertThrows(
                IllegalArgumentException.class,
                () -> MoneyMetadata.of(Map.of("note", "x".repeat(
                        MoneyMetadata.MAXIMUM_VALUE_LENGTH + 1))));
        assertThrows(
                NullPointerException.class,
                () -> MoneyMetadata.of(Map.of("key", "value", "other", null)));
    }

    @Test
    void enforcesEntryAndAggregateBoundsWithoutLeakingValuesInToString() {
        Map<String, String> tooMany = new LinkedHashMap<>();
        for (int index = 0; index <= MoneyMetadata.MAXIMUM_ENTRIES; index++) {
            tooMany.put("key" + index, "value");
        }
        assertThrows(IllegalArgumentException.class, () -> MoneyMetadata.of(tooMany));

        Map<String, String> tooLarge = new LinkedHashMap<>();
        for (int index = 0; index < 9; index++) {
            tooLarge.put("key" + index, "x".repeat(MoneyMetadata.MAXIMUM_VALUE_LENGTH));
        }
        assertThrows(IllegalArgumentException.class, () -> MoneyMetadata.of(tooLarge));

        MoneyMetadata metadata = MoneyMetadata.of(Map.of("reference", "private-order-value"));
        assertFalse(metadata.toString().contains("private-order-value"));
        assertTrue(metadata.toString().contains("reference"));
    }
}
