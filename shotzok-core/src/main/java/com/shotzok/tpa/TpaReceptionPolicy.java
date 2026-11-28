package com.shotzok.tpa;

final class TpaReceptionPolicy {
    private TpaReceptionPolicy() {
    }

    static boolean accepts(TpaType type, boolean receiveTpa, boolean receiveTpaHere) {
        return type == TpaType.TPA ? receiveTpa : receiveTpaHere;
    }
}
