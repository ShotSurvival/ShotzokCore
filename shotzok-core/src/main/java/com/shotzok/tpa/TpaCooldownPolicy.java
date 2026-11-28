package com.shotzok.tpa;

import java.util.Collection;

final class TpaCooldownPolicy {
    private TpaCooldownPolicy() {
    }

    static int shortest(int defaultSeconds, Collection<Integer> permittedSeconds) {
        int result = Math.max(0, defaultSeconds);
        for (Integer seconds : permittedSeconds) {
            if (seconds != null) {
                result = Math.min(result, Math.max(0, seconds));
            }
        }
        return result;
    }
}
