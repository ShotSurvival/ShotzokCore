package com.shotzok.economy.auction;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.config.MoneyConfig;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AuctionRankBenefitsTest {
    @BeforeAll static void bootstrap() { PaperRegistryTestBootstrap.install(); }
    @Test void shippedAndLegacyConfigsResolveSevenDaysOrTwentyFourHours(@TempDir Path directory) throws Exception {
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        when(plugin.getDataFolder()).thenReturn(directory.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(plugin.getResource("auction-house.yml")).thenAnswer(ignored -> getClass().getResourceAsStream("/auction-house.yml"));
        MoneyConfig money = mock(MoneyConfig.class);
        when(money.maximumTransaction()).thenReturn(MoneyAmount.parse("1000000000"));
        when(money.maximumBalance()).thenReturn(MoneyAmount.parse("1000000000"));
        AuctionConfig config = new AuctionConfigLoader(plugin).load(money);
        assertEquals(Duration.ofDays(1), config.listingDuration(permission -> false));
        assertEquals(Duration.ofDays(7), config.listingDuration("shotzokcore.auction.limit.rank"::equals));
        YamlConfiguration legacy = YamlConfiguration.loadConfiguration(directory.resolve("auction-house.yml").toFile());
        legacy.set("rank-benefits", null);
        Files.writeString(directory.resolve("auction-house.yml"), legacy.saveToString());
        assertEquals(AuctionRankBenefits.DEFAULTS, new AuctionConfigLoader(plugin).load(money).rankBenefits());
        legacy.set("rank-benefits.listing-duration-seconds", 0);
        Files.writeString(directory.resolve("auction-house.yml"), legacy.saveToString());
        assertThrows(java.io.IOException.class, () -> new AuctionConfigLoader(plugin).load(money));
    }
    @Test void aRankNeverShortensTheOrdinaryListingDuration() {
        AuctionRankBenefits benefits = new AuctionRankBenefits("rank", Duration.ofDays(7));
        assertEquals(Duration.ofDays(14), benefits.resolve(Duration.ofDays(14), "rank"::equals));
        assertEquals(Duration.ofDays(7), benefits.resolve(Duration.ofDays(1), "rank"::equals));
    }
}
