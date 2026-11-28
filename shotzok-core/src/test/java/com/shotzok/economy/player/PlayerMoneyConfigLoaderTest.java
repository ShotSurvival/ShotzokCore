package com.shotzok.economy.player;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.config.MoneyConfig;
import com.shotzok.economy.money.config.MoneyIntegrityMode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlayerMoneyConfigLoaderTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void packagedProductionDefaultsAreStrictAndExact() throws Exception {
        copyPackagedConfig();
        PlayerMoneyConfig config = new PlayerMoneyConfigLoader(plugin()).load(ledgerConfig());

        assertTrue(config.allowOfflinePayments());
        assertEquals(MoneyAmount.parse("0.01"), config.minimumPayment());
        assertEquals(MoneyAmount.parse("1000000000000.00"), config.maximumPayment());
        assertEquals(PlayerMoneyMessageDelivery.ACTION_BAR,
                config.message(PlayerMoneyMessageKey.PAYMENT_SENT).delivery());
        assertEquals(PlayerMoneyMessageDelivery.ACTION_BAR,
                config.message(PlayerMoneyMessageKey.INVALID_AMOUNT).delivery());
    }

    @Test
    void malformedOrLedgerExceedingLimitsFailClosed() throws Exception {
        copyPackagedConfig();
        Path file = temporaryDirectory.resolve(PlayerMoneyConfigLoader.RESOURCE_NAME);
        String config = Files.readString(file)
                .replace(
                        "maximum-payment: \"1000000000000.00\"",
                        "maximum-payment: \"1000000000000.01\"");
        Files.writeString(file, config);

        assertThrows(IOException.class,
                () -> new PlayerMoneyConfigLoader(plugin()).load(ledgerConfig()));
    }

    @Test
    void invalidDeliveryFailsClosed() throws Exception {
        copyPackagedConfig();
        Path file = temporaryDirectory.resolve(PlayerMoneyConfigLoader.RESOURCE_NAME);
        String config = Files.readString(file)
                .replace("delivery: ACTION_BAR", "delivery: BROKEN");
        Files.writeString(file, config);

        assertThrows(IOException.class,
                () -> new PlayerMoneyConfigLoader(plugin()).load(ledgerConfig()));
    }

    private ShotzokCorePlugin plugin() {
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        when(plugin.getDataFolder()).thenReturn(temporaryDirectory.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        return plugin;
    }

    private void copyPackagedConfig() throws IOException {
        Files.copy(
                Path.of("src/main/resources", PlayerMoneyConfigLoader.RESOURCE_NAME),
                temporaryDirectory.resolve(PlayerMoneyConfigLoader.RESOURCE_NAME));
    }

    private MoneyConfig ledgerConfig() {
        return new MoneyConfig(
                true,
                "Money",
                "$",
                MoneyAmount.ZERO,
                MoneyAmount.parse("1000000000000.00"),
                MoneyAmount.parse("1000000000000.00"),
                250,
                true,
                1024,
                5000,
                MoneyIntegrityMode.QUICK,
                true,
                true,
                3);
    }
}
