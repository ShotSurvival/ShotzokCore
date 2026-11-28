package com.shotzok.tpa;

final class TpaSafetyPresentation {
    private TpaSafetyPresentation() {
    }

    static String acceptWarning(boolean safe, String reason, String format) {
        if (safe) {
            return "";
        }
        return format.replace("%reason%", reason == null ? "Unknown danger" : reason);
    }
}
