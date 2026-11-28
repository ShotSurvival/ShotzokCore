package com.shotzok.analytics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class FeatureUsageMapTest {
    private final FeatureUsageMap map = new FeatureUsageMap(List.of(
            new FeatureUsageMap.Feature("auction", "Auction House", List.of("ah", "auction")),
            new FeatureUsageMap.Feature("tpa", "", List.of("tpa", "tpahere")),
            new FeatureUsageMap.Feature("sell", "Sell", List.of("sell"))));

    @Test
    void aliasesMapToTheirFeature() {
        assertEquals(Optional.of("auction"), map.featureFor("/ah"));
        assertEquals(Optional.of("auction"), map.featureFor("/auction search diamond"));
        assertEquals(Optional.of("tpa"), map.featureFor("/tpahere Steve"));
        assertEquals(Optional.of("tpa"), map.featureFor("/tpa Steve"));
    }

    @Test
    void theRootIsCaseInsensitiveAndIgnoresNamespacesAndArguments() {
        assertEquals(Optional.of("sell"), map.featureFor("/SELL all"));
        assertEquals(Optional.of("sell"), map.featureFor("/shotzokcore:sell"));
        assertEquals(Optional.of("sell"), map.featureFor("  /Sell  "));
        assertEquals("sell", FeatureUsageMap.root("/ShotzokCore:Sell hand"));
    }

    @Test
    void untrackedAndMalformedCommandsAreNotCounted() {
        assertEquals(Optional.empty(), map.featureFor("/sellall"));
        assertEquals(Optional.empty(), map.featureFor("/"));
        assertEquals(Optional.empty(), map.featureFor(""));
        assertEquals(Optional.empty(), map.featureFor(null));
        assertEquals(Optional.empty(), map.featureFor("/" + "x".repeat(100)));
    }

    @Test
    void labelsFallBackToTheKey() {
        assertEquals("Auction House", map.label("auction"));
        assertEquals("tpa", map.label("tpa"), "a blank label shows the key");
        assertEquals("removed", map.label("removed"), "data of a removed feature still has a name");
    }

    @Test
    void aCommandCannotBelongToTwoFeatures() {
        assertThrows(IllegalArgumentException.class, () -> new FeatureUsageMap(List.of(
                new FeatureUsageMap.Feature("a", "A", List.of("x")),
                new FeatureUsageMap.Feature("b", "B", List.of("x")))));
    }
}
