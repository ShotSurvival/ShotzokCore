package com.shotzok.vanish;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class VanishAbilityStateTest {
    private final UUID staff = UUID.randomUUID();

    @Test void everyAbilityIsBlockedUntilSwitchedOn() {
        var state = new VanishAbilityState();
        for (VanishAbility ability : VanishAbility.values()) {
            assertFalse(state.allowed(staff, ability, true), ability.id());
        }
    }

    @Test void anAbilityNeedsBothTheToggleAndItsOwnPermission() {
        var state = new VanishAbilityState();
        state.set(staff, VanishAbility.BUILD, true);
        assertTrue(state.allowed(staff, VanishAbility.BUILD, true));
        assertFalse(state.allowed(staff, VanishAbility.BUILD, false), "a lost permission blocks again");
        assertFalse(state.allowed(staff, VanishAbility.COMBAT, true), "toggles are independent");
        state.set(staff, VanishAbility.BUILD, false);
        assertFalse(state.allowed(staff, VanishAbility.BUILD, true));
    }

    @Test void togglesSurviveASaveAndLoadAndResetClearsThem() {
        var state = new VanishAbilityState();
        state.set(staff, VanishAbility.COMBAT, true);
        state.set(staff, VanishAbility.ITEMS, true);
        var data = new YamlConfiguration();
        state.save(data);
        assertEquals(List.of(staff.toString()), data.getStringList("abilities.combat"));
        assertEquals(List.of(), data.getStringList("abilities.build"));

        var loaded = new VanishAbilityState();
        loaded.load(data, value -> fail("unexpected invalid entry " + value));
        assertTrue(loaded.enabled(staff, VanishAbility.COMBAT));
        assertFalse(loaded.enabled(staff, VanishAbility.BUILD));
        assertTrue(loaded.enabled(staff, VanishAbility.ITEMS));

        loaded.clear(staff);
        for (VanishAbility ability : VanishAbility.values()) {
            assertFalse(loaded.enabled(staff, ability));
        }
    }

    @Test void invalidStoredEntriesAreReportedAndSkipped() {
        var data = new YamlConfiguration();
        data.set("abilities.build", List.of("not-a-uuid", staff.toString()));
        List<String> invalid = new ArrayList<>();
        var state = new VanishAbilityState();
        state.load(data, invalid::add);
        assertEquals(List.of("not-a-uuid"), invalid);
        assertTrue(state.enabled(staff, VanishAbility.BUILD));
    }

    @Test void eachAbilityHasItsOwnPermissionSlotAndCommandName() {
        var permissions = new HashSet<String>();
        var slots = new HashSet<Integer>();
        for (VanishAbility ability : VanishAbility.values()) {
            assertTrue(permissions.add(ability.permission()));
            assertTrue(slots.add(ability.defaultSlot()));
            assertTrue(ability.permission().startsWith("shotzokcore.vanish.ability."));
            assertEquals(ability, VanishAbility.byId(" " + ability.id().toUpperCase() + " ").orElseThrow());
        }
        assertFalse(slots.contains(11), "must not collide with the vanish toggle");
        assertFalse(slots.contains(15), "must not collide with the reconnect toggle");
        assertTrue(VanishAbility.byId("toggle").isEmpty());
        assertTrue(VanishAbility.byId(null).isEmpty());
    }
}
