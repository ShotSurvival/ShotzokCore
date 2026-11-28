package com.shotzok.tpa;

final class TpaMessagePolicy {
    enum Delivery {
        SUPPRESSED,
        ACTION_BAR,
        CHAT
    }

    private TpaMessagePolicy() {
    }

    static Delivery playerDelivery(boolean chatMessagesEnabled, boolean actionBarEnabled) {
        if (actionBarEnabled) {
            return Delivery.ACTION_BAR;
        }
        return chatMessagesEnabled ? Delivery.CHAT : Delivery.SUPPRESSED;
    }
}
