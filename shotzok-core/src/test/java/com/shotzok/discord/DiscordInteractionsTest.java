package com.shotzok.discord;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class DiscordInteractionsTest {
    @Test
    void oneActorCannotHoldMoreThanItsCapAndLosesOnlyItsOwnOldestTokens() {
        DiscordInteractions sessions = new DiscordInteractions(new DiscordStoreTest.MutableClock());
        String staff = sessions.put("staff", "page", 300);
        List<String> spam = new ArrayList<>();
        for (int i = 0; i < DiscordInteractions.PER_ACTOR_CAP + 10; i++) {
            spam.add(sessions.put("spammer", "page-" + i, 300));
        }

        assertEquals("page", sessions.get(staff, "staff", String.class, false));
        for (int i = 0; i < 10; i++) {
            String retired = spam.get(i);
            assertThrows(IllegalStateException.class,
                    () -> sessions.get(retired, "spammer", String.class, false));
        }
        for (int i = 10; i < spam.size(); i++) {
            assertEquals("page-" + i, sessions.get(spam.get(i), "spammer", String.class, false));
        }
    }

    @Test
    void manyActorsStillHitTheGlobalCap() {
        DiscordInteractions sessions = new DiscordInteractions(new DiscordStoreTest.MutableClock());
        int actors = DiscordInteractions.GLOBAL_CAP / DiscordInteractions.PER_ACTOR_CAP;
        for (int actor = 0; actor < actors; actor++) {
            for (int i = 0; i < DiscordInteractions.PER_ACTOR_CAP; i++) {
                sessions.put("actor-" + actor, i, 300);
            }
        }
        assertThrows(IllegalStateException.class, () -> sessions.put("late", "page", 300));
    }
}
