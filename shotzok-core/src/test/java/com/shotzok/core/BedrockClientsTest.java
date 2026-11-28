package com.shotzok.core;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class BedrockClientsTest {
    @Test
    void withoutGeyserOrFloodgateEveryPlayerReadsAsJava() {
        /*
         * Neither plugin is on the test classpath, which is also the state of
         * any server that does not run Bedrock support. Detection has to fail
         * closed there rather than throw: it gates whether a dialog is opened,
         * and an exception would take the menu down instead of the dialog.
         */
        UUID player = UUID.fromString("00000000-0000-0000-0000-0000000000b3");

        assertFalse(BedrockClients.isBedrock(player));
        assertFalse(BedrockClients.floodgate(player));
        assertFalse(BedrockClients.geyser(player));
    }

    @Test
    void withoutViaVersionTheProtocolIsSimplyUnknown() {
        // Null means "no opinion", which callers read as "assume current".
        assertNull(BedrockClients.viaProtocol(
                UUID.fromString("00000000-0000-0000-0000-00000000000a")));
    }

    @Test
    void aNullPlayerIsNeverBedrock() {
        assertFalse(BedrockClients.isBedrock(null));
        assertFalse(BedrockClients.floodgate(null));
        assertFalse(BedrockClients.geyser(null));
        assertNull(BedrockClients.viaProtocol(null));
    }
}
