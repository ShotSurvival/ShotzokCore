package com.shotzok.tpa;

import java.util.UUID;

record TpaRoute(UUID movingPlayer, UUID destinationPlayer) {
    static TpaRoute forRequest(TpaRequest request) {
        return request.type() == TpaType.TPA
                ? new TpaRoute(request.requester(), request.target())
                : new TpaRoute(request.target(), request.requester());
    }
}
