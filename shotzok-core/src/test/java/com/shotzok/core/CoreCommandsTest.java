package com.shotzok.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CoreCommandsTest {
    @Test
    void routerIsDerivedFromTheRegistrationTable() throws ReflectiveOperationException {
        Field routesField = ShotzokCorePlugin.class.getDeclaredField("ROUTED_COMMANDS");
        routesField.setAccessible(true);
        assertEquals(CoreCommands.routedRoots(), routesField.get(null));
    }

    @Test
    void everyRegisteredLabelAndAliasIsRouted() {
        Set<String> routed = CoreCommands.routedRoots();
        for (CoreCommands.Spec spec : CoreCommands.all()) {
            assertTrue(routed.contains(spec.name().toLowerCase(Locale.ROOT)), spec.name());
            for (String alias : spec.aliases()) {
                assertTrue(routed.contains(alias.toLowerCase(Locale.ROOT)), alias);
            }
        }
    }

    @Test
    void previouslyUnroutedAliasesAreRouted() {
        Set<String> routed = CoreCommands.routedRoots();
        for (String alias : new String[] {"bal", "auction", "tpadeny", "tpcancel"}) {
            assertTrue(routed.contains(alias), alias);
        }
    }

    @Test
    void labelsAreUniqueAndLowerCase() {
        Set<String> seen = new HashSet<>();
        for (CoreCommands.Spec spec : CoreCommands.all()) {
            for (String label : concat(spec)) {
                assertEquals(label.toLowerCase(Locale.ROOT), label, label);
                assertTrue(seen.add(label), "duplicate label " + label);
            }
        }
    }

    @Test
    void helpStillRoutesToTheGuide() {
        CoreCommands.Spec help = CoreCommands.all().stream()
                .filter(spec -> spec.name().equals("help"))
                .findFirst()
                .orElseThrow();
        assertEquals("guide", help.route());
    }

    private static java.util.List<String> concat(CoreCommands.Spec spec) {
        java.util.List<String> labels = new java.util.ArrayList<>();
        labels.add(spec.name());
        labels.addAll(spec.aliases());
        return labels;
    }
}
