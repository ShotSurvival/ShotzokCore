package com.shotzok.challenges;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class CollectorLocationTest {
    @Test
    void roundTripsStoredLocation() {
        CollectorLocation location = new CollectorLocation("world_nether", -12, 70, 45);

        assertEquals(location, CollectorLocation.parse(location.serialized()));
    }

    @Test
    void rejectsMalformedLocation() {
        assertNull(CollectorLocation.parse("world;12;x;4"));
        assertNull(CollectorLocation.parse("missing"));
    }
}
