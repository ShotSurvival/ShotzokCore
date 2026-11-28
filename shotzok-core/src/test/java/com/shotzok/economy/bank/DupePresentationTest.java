package com.shotzok.economy.bank;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DupePresentationTest {
    @Test void auditIdentityReplacementUsesNamesAndNeverExposesUnknownUuids() {
        UUID player = UUID.randomUUID(), unknown = UUID.randomUUID();
        String raw = "player:" + player + ":3 and player:" + unknown + ":4";
        assertEquals("player:NoaxhEXE:3 and player:Unknown player:4", DupePresentation.replaceIdentities(raw,
                id -> id.equals(player) ? "NoaxhEXE" : "Unknown player"));
    }
    @Test void longEvidenceIsWrappedIncludingUnbrokenIdentifiers() {
        String evidence = "A long evidence line " + "x".repeat(180);
        var wrapped = DupePresentation.wrap(evidence, 52);
        assertTrue(wrapped.size() > 3); assertTrue(wrapped.stream().allMatch(line -> line.length() <= 52));
        assertEquals(evidence.replace(" ", ""), String.join("", wrapped).replace(" ", ""));
    }
}
