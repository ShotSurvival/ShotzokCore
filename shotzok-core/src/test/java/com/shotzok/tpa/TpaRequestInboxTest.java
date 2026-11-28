package com.shotzok.tpa;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class TpaRequestInboxTest {
    @Test
    void keepsMultipleRequestsForTheSameTarget() {
        UUID target = UUID.randomUUID();
        TpaRequest first = request(UUID.randomUUID(), target);
        TpaRequest second = request(UUID.randomUUID(), target);

        TpaRequestInbox inbox = new TpaRequestInbox();
        inbox.add(first);
        inbox.add(second);

        assertEquals(2, inbox.requests(target).size());
        assertSame(first, inbox.get(target, first.requester()));
        assertSame(second, inbox.getById(target, second.id()));
    }

    @Test
    void removingOneRequestKeepsTheOthers() {
        UUID target = UUID.randomUUID();
        TpaRequest first = request(UUID.randomUUID(), target);
        TpaRequest second = request(UUID.randomUUID(), target);

        TpaRequestInbox inbox = new TpaRequestInbox();
        inbox.add(first);
        inbox.add(second);
        inbox.remove(first);

        assertNull(inbox.get(target, first.requester()));
        assertSame(second, inbox.get(target, second.requester()));
    }

    @Test
    void removingAllOnlyClearsTheSelectedTarget() {
        UUID firstTarget = UUID.randomUUID();
        UUID secondTarget = UUID.randomUUID();
        TpaRequest first = request(UUID.randomUUID(), firstTarget);
        TpaRequest second = request(UUID.randomUUID(), secondTarget);

        TpaRequestInbox inbox = new TpaRequestInbox();
        inbox.add(first);
        inbox.add(second);

        assertEquals(1, inbox.removeAll(firstTarget).size());
        assertEquals(0, inbox.requests(firstTarget).size());
        assertSame(second, inbox.get(secondTarget, second.requester()));
    }

    @Test
    void requestsKeepArrivalOrderForLatestSelection() {
        UUID target = UUID.randomUUID();
        TpaRequest first = request(UUID.randomUUID(), target);
        TpaRequest second = request(UUID.randomUUID(), target);

        TpaRequestInbox inbox = new TpaRequestInbox();
        inbox.add(first);
        inbox.add(second);

        assertSame(second, inbox.requests(target).getLast());
    }

    private TpaRequest request(UUID requester, UUID target) {
        return new TpaRequest(UUID.randomUUID(), requester, target, TpaType.TPA, Long.MAX_VALUE);
    }
}
