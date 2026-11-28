package com.shotzok.tpa;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class TpaMessagePolicyTest {
    @Test
    void disabledSettingStillAllowsActionBarMessages() {
        assertEquals(
                TpaMessagePolicy.Delivery.ACTION_BAR,
                TpaMessagePolicy.playerDelivery(false, true));
    }

    @Test
    void disabledSettingSuppressesChatMessages() {
        assertEquals(
                TpaMessagePolicy.Delivery.SUPPRESSED,
                TpaMessagePolicy.playerDelivery(false, false));
    }

    @Test
    void enabledSettingUsesTheConfiguredMessageChannel() {
        assertEquals(
                TpaMessagePolicy.Delivery.ACTION_BAR,
                TpaMessagePolicy.playerDelivery(true, true));
        assertEquals(
                TpaMessagePolicy.Delivery.CHAT,
                TpaMessagePolicy.playerDelivery(true, false));
    }
}
