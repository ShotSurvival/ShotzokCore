package com.shotzok.core;

final class RtpCommandGate {
    enum Decision {
        PLAYER_ONLY,
        USAGE,
        DISABLED,
        NO_PERMISSION,
        SUBMIT
    }

    private RtpCommandGate() {
    }

    static Decision decide(
            boolean player,
            int argumentCount,
            boolean moduleEnabled,
            RtpCommandSnapshot command,
            boolean permitted
    ) {
        if (!player) {
            return Decision.PLAYER_ONLY;
        }
        if (argumentCount != 0) {
            return Decision.USAGE;
        }
        if (!moduleEnabled || command == null || !command.enabled()) {
            return Decision.DISABLED;
        }
        return permitted ? Decision.SUBMIT : Decision.NO_PERMISSION;
    }
}
