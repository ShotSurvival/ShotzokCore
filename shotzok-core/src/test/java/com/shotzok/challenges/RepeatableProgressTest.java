package com.shotzok.challenges;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class RepeatableProgressTest {
    @Test
    void capsAtTargetAndDiscardsOverflowUntilClaimed() {
        RepeatableProgress result = RepeatableProgress.calculate(900, 1_250, 1_000);
        assertEquals(1_000, result.progress());
        assertEquals(true, result.newlyReady());
    }

    @Test
    void incompleteProgressContinuesNormally() {
        RepeatableProgress result = RepeatableProgress.calculate(100, 200, 500);
        assertEquals(300, result.progress());
        assertEquals(false, result.newlyReady());
    }

    @Test
    void completedProgressStaysFrozenUntilClaimed() {
        RepeatableProgress result = RepeatableProgress.calculate(500, 200, 500);
        assertEquals(500, result.progress());
        assertEquals(false, result.newlyReady());
    }
}
