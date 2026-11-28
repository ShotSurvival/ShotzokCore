package com.shotzok.economy.money.routing;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.junit.jupiter.api.Test;

class MoneyRoutingInspectorBoundaryTest {
    @Test
    void exactKeysShapeIsAcceptedButDollarPresentationsAndAlternateRoutesAreRejected() {
        assertTrue(MoneyRoutingInspector.keysBoundaryViolations(
                "Keys", "Keys", "...", "keys", Set.of("keys")).isEmpty());

        for (String dollarSymbol : Set.of("$", "\uFF04", "\uFE69", "USD")) {
            assertFalse(MoneyRoutingInspector.keysBoundaryViolations(
                    "Keys", "Keys", dollarSymbol, "keys", Set.of("keys")).isEmpty());
        }
        assertFalse(MoneyRoutingInspector.keysBoundaryViolations(
                "Keys", "Keys", "...", "cash", Set.of("cash")).isEmpty());
    }
}
