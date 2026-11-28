package com.shotzok.core;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class ConfigMergePolicyTest {
    @Test
    void ownerDeletedCollectionEntriesAreNeverRestored() {
        List<String> ownerManaged = List.of(
                "main-menu.buttons",
                "gear",
                "level-rewards.levels");

        assertFalse(ConfigMergePolicy.mayRestoreMissingChild("main-menu.buttons", "main-menu.buttons.guide", ownerManaged));
        assertFalse(ConfigMergePolicy.mayRestoreMissingChild("gear", "gear.golden_apples", ownerManaged));
        assertFalse(ConfigMergePolicy.mayRestoreMissingChild("level-rewards.levels", "level-rewards.levels.5", ownerManaged));
    }

    @Test
    void EntireOwnerManagedSectionIsNeverRestored() {
        assertFalse(ConfigMergePolicy.mayRestoreMissingChild(
                "level-rewards", "level-rewards.levels", List.of("level-rewards.levels")));
    }

    @Test
    void missingAncestorOfOwnerManagedSectionIsNeverRestored() {
        assertFalse(ConfigMergePolicy.mayRestoreMissingChild(
                "", "main-menu", List.of("main-menu.buttons")));
        assertFalse(ConfigMergePolicy.mayRestoreMissingChild(
                "", "fallback-gui", List.of("fallback-gui.setting-slots")));
        assertFalse(ConfigMergePolicy.mayRestoreMissingChild(
                "", "categories", List.of("categories.report", "categories.bug")));
    }

    @Test
    void unrelatedSiblingUnderSharedAncestorCanStillBeAdded() {
        assertTrue(ConfigMergePolicy.mayRestoreMissingChild(
                "main-menu", "main-menu.title", List.of("main-menu.buttons")));
        assertTrue(ConfigMergePolicy.mayRestoreMissingChild(
                "categories", "categories.enabled", List.of("categories.report")));
    }

    @Test
    void similarButDistinctPathPrefixCanStillBeAdded() {
        assertTrue(ConfigMergePolicy.mayRestoreMissingChild(
                "main-menu", "main-menu.buttonsmith", List.of("main-menu.buttons")));
    }

    @Test
    void NormalSystemDefaultsCanStillBeAdded() {
        assertTrue(ConfigMergePolicy.mayRestoreMissingChild(
                "messages", "messages.reloaded", List.of("main-menu.buttons")));
    }
}
