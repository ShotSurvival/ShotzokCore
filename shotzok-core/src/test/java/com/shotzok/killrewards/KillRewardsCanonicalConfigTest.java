package com.shotzok.killrewards;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.shotzok.configdesign.C1ConfigTestSupport;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.io.IOException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class KillRewardsCanonicalConfigTest {
    @BeforeAll
    static void bootstrap() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void canonicalCandidateIsFullyValidated() throws Exception {
        YamlConfiguration canonical = config();
        assertDoesNotThrow(
                () -> ShotzokKillRewardsPlugin.validateConfig(canonical));
    }

    @Test
    void invalidDeliverySoundAndNumericBoundsFailClosed() throws Exception {
        YamlConfiguration delivery = config();
        delivery.set("messages.reward.delivery", "TITLE");
        assertThrows(IOException.class,
                () -> ShotzokKillRewardsPlugin.validateConfig(delivery));

        YamlConfiguration sound = config();
        sound.set("sounds.reward.sound", "NOT_A_SOUND");
        assertThrows(IOException.class,
                () -> ShotzokKillRewardsPlugin.validateConfig(sound));

        YamlConfiguration amount = config();
        amount.set("rewards.default-amount", Double.NaN);
        assertThrows(IOException.class,
                () -> ShotzokKillRewardsPlugin.validateConfig(amount));

        YamlConfiguration limit = config();
        limit.set("anti-farming.max-rewards-per-victim", 0);
        assertThrows(IOException.class,
                () -> ShotzokKillRewardsPlugin.validateConfig(limit));
    }

    @Test
    void theOldCurrencyOptionIsOptionalButMustStillBeTextWhenPresent() throws Exception {
        YamlConfiguration absent = config();
        absent.set("rewards.currency", null);
        assertDoesNotThrow(
                () -> ShotzokKillRewardsPlugin.validateConfig(absent));

        YamlConfiguration blank = config();
        blank.set("rewards.currency", "");
        assertThrows(IOException.class,
                () -> ShotzokKillRewardsPlugin.validateConfig(blank));
    }

    private static YamlConfiguration config() throws Exception {
        return C1ConfigTestSupport.parse(
                "canonical kill rewards",
                C1ConfigTestSupport.productionTemplate("kill-rewards.yml"));
    }
}
