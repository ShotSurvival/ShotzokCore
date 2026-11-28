package com.shotzok.events;

import java.util.Set;

final class KitSlotLayout {
    static final int HELMET_SLOT = 46;
    static final int CHESTPLATE_SLOT = 47;
    static final int LEGGINGS_SLOT = 48;
    static final int BOOTS_SLOT = 49;
    static final int OFFHAND_SLOT = 50;
    static final int IMPORT_SLOT = 0;
    static final int RENAME_SLOT = 2;
    static final int BACK_SLOT = 4;
    static final int SAVE_SLOT = 6;
    static final int DELETE_SLOT = 8;
    static final int EQUIPMENT_HELP_SLOT = 45;
    private static final Set<Integer> EQUIPMENT = Set.of(
            HELMET_SLOT, CHESTPLATE_SLOT, LEGGINGS_SLOT, BOOTS_SLOT, OFFHAND_SLOT);

    private KitSlotLayout() {
    }

    static boolean editable(int rawSlot) {
        return rawSlot >= 9 && rawSlot <= 44 || EQUIPMENT.contains(rawSlot);
    }

    static int storageIndex(int rawSlot) {
        if (rawSlot >= 9 && rawSlot <= 35) {
            return rawSlot;
        }
        if (rawSlot >= 36 && rawSlot <= 44) {
            return rawSlot - 36;
        }
        return -1;
    }
}
