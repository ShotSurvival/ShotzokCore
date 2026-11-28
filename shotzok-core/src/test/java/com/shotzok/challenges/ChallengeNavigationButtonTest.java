package com.shotzok.challenges;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.challenges.ChallengeMenuHolder.BackTarget;
import org.junit.jupiter.api.Test;

class ChallengeNavigationButtonTest {
    @Test
    void directMenuUsesIndependentConfigurableCloseButton() {
        ChallengeNavigationButton button = ChallengeNavigationButton.resolve(
                BackTarget.NONE, 23, 26, false);

        assertEquals(26, button.slot());
        assertEquals("gui.close-item", button.itemPath());
        assertFalse(button.enabled());
    }

    @Test
    void contextualMenuStillUsesBackButton() {
        ChallengeNavigationButton button = ChallengeNavigationButton.resolve(
                BackTarget.MENU, 23, 26, false);

        assertEquals(23, button.slot());
        assertEquals("gui.back-item", button.itemPath());
        assertTrue(button.enabled());
    }
}
