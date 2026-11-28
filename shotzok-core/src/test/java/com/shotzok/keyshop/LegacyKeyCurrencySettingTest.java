package com.shotzok.keyshop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class LegacyKeyCurrencySettingTest {
    @Test
    void theKeysCurrencyAlwaysWinsAndADisagreementIsReportedOnce() {
        List<String> warnings = new ArrayList<>();
        LegacyKeyCurrencySetting setting = new LegacyKeyCurrencySetting(
                "kill-rewards.yml rewards.currency", warnings::add);

        assertEquals("tokens", setting.resolve("keys", "tokens"));
        assertEquals("tokens", setting.resolve("keys", "tokens"));

        assertEquals(1, warnings.size());
        assertTrue(warnings.getFirst().contains("kill-rewards.yml rewards.currency"));
        assertTrue(warnings.getFirst().contains("'keys'"));
        assertTrue(warnings.getFirst().contains("'tokens'"));
    }

    @Test
    void anAgreeingAbsentOrBlankOldValueIsSilent() {
        List<String> warnings = new ArrayList<>();
        LegacyKeyCurrencySetting setting = new LegacyKeyCurrencySetting("x", warnings::add);

        assertEquals("keys", setting.resolve("KEYS", "keys"));
        assertEquals("keys", setting.resolve(null, "keys"));
        assertEquals("keys", setting.resolve("  ", "keys"));
        assertTrue(warnings.isEmpty());
    }

    @Test
    void anUnloadedKeyshopYieldsABlankIdSoTheDepositFails() {
        List<String> warnings = new ArrayList<>();
        LegacyKeyCurrencySetting setting = new LegacyKeyCurrencySetting("x", warnings::add);

        assertEquals("", setting.resolve("keys", ""));
        assertEquals("", setting.resolve("keys", null));
        // Nothing to compare against yet, so nothing is reported.
        assertTrue(warnings.isEmpty());
    }
}
