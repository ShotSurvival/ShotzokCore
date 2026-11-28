package com.shotzok.tpa;

enum TpaType {
    TPA,
    TPA_HERE;

    String command() {
        return this == TPA ? "tpa" : "tpahere";
    }

    String optionId() {
        return this == TPA ? "tpa" : "tpahere";
    }

    static TpaType fromOption(String value) {
        return "tpahere".equalsIgnoreCase(value) ? TPA_HERE : TPA;
    }
}
