package com.shotzok.core.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GuiSlotTest {
    @Test
    void onlyTheSentinelCountsAsDisabled() {
        assertEquals(-1, GuiSlot.DISABLED);
        assertTrue(GuiSlot.disabled(-1));
        assertFalse(GuiSlot.disabled(0));
        assertFalse(GuiSlot.disabled(45));
        assertTrue(GuiSlot.enabled(45));
        assertFalse(GuiSlot.enabled(-1));
    }

    @Test
    void severalControlsMayBeDisabledAtOnceWithoutColliding() {
        // The trap: two disabled buttons share the value -1, so a naive
        // uniqueness check would reject them and fail the config closed.
        assertDoesNotThrow(() -> GuiSlot.validateControlRow(
                45, 53, "collide", -1, -1, -1, 46, 47));
    }

    @Test
    void enabledControlsStillMustBeUniqueAndInRange() {
        assertThrows(IllegalArgumentException.class,
                () -> GuiSlot.validateControlRow(45, 53, "collide", 46, 46));
        assertThrows(IllegalArgumentException.class,
                () -> GuiSlot.validateControlRow(45, 53, "out of row", 44));
        assertThrows(IllegalArgumentException.class,
                () -> GuiSlot.validateControlRow(45, 53, "out of row", 54));
    }

    @Test
    void aTypoOutsideTheRowIsStillALoudErrorRatherThanADisabledButton() {
        // -1 is the only value that hides a control. Anything else out of
        // range must keep failing, or a mistyped 54 silently vanishes.
        assertThrows(IllegalArgumentException.class,
                () -> GuiSlot.validateControlRow(45, 53, "out of row", -2));
        assertThrows(IllegalArgumentException.class,
                () -> GuiSlot.validateControlRow(45, 53, "out of row", 100));
    }

    @Test
    void everyControlMayBeDisabled() {
        assertDoesNotThrow(() -> GuiSlot.validateControlRow(
                45, 53, "collide", -1, -1, -1, -1, -1, -1, -1));
    }

    @Test
    void inventorySizeValidationSharesTheSameRules() {
        assertDoesNotThrow(() -> GuiSlot.validate(54, "bad", 0, 53, -1, -1));
        assertThrows(IllegalArgumentException.class,
                () -> GuiSlot.validate(54, "bad", 54));
        assertThrows(IllegalArgumentException.class,
                () -> GuiSlot.validate(54, "bad", 5, 5));
    }
}
