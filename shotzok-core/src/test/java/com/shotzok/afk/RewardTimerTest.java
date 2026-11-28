package com.shotzok.afk;
import static org.junit.jupiter.api.Assertions.*;
import java.util.UUID;
import org.junit.jupiter.api.Test;
class RewardTimerTest {
    @Test void independentCountdownsAndRetries() {
        var timer = new RewardTimer();
        UUID first = UUID.randomUUID(), second = UUID.randomUUID();
        for (int i = 0; i < 59; i++) assertFalse(timer.advance(first, 60).payoutDue());
        assertEquals(60, timer.advance(second, 60).displayedSeconds());
        assertTrue(timer.advance(first, 60).payoutDue());
        timer.retry(first, 1);
        assertTrue(timer.advance(first, 60).payoutDue());
        assertEquals(59, timer.advance(second, 60).displayedSeconds());
        timer.remove(second);
        assertEquals(60, timer.advance(second, 60).displayedSeconds());
        timer.clear();
        assertEquals(60, timer.advance(first, 60).displayedSeconds());
    }
}
