package com.shotzok.tpa;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class TpaRouteTest {
    @Test
    void dialogOptionIdsMapToTheirDirections() {
        assertEquals(TpaType.TPA, TpaType.fromOption("tpa"));
        assertEquals(TpaType.TPA_HERE, TpaType.fromOption("tpahere"));
    }

    @Test
    void tpaMovesRequesterToTarget() {
        UUID requester = UUID.randomUUID();
        UUID target = UUID.randomUUID();
        TpaRoute route = TpaRoute.forRequest(request(requester, target, TpaType.TPA));

        assertEquals(requester, route.movingPlayer());
        assertEquals(target, route.destinationPlayer());
    }

    @Test
    void tpaHereMovesTargetToRequester() {
        UUID requester = UUID.randomUUID();
        UUID target = UUID.randomUUID();
        TpaRoute route = TpaRoute.forRequest(request(requester, target, TpaType.TPA_HERE));

        assertEquals(target, route.movingPlayer());
        assertEquals(requester, route.destinationPlayer());
    }

    private TpaRequest request(UUID requester, UUID target, TpaType type) {
        return new TpaRequest(UUID.randomUUID(), requester, target, type, Long.MAX_VALUE);
    }
}
