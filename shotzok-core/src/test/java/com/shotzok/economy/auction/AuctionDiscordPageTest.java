package com.shotzok.economy.auction;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.ShotzokMoneyModule;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import com.shotzok.settings.ClientSupport;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AuctionDiscordPageTest {
    @TempDir Path directory;
    @BeforeAll static void bootstrap() { PaperRegistryTestBootstrap.install(); }

    @Test void publicProjectionRechecksAuthorityAndOnlyProjectsUnexpiredIntactItems() throws Exception {
        try (var bukkit = mockStatic(Bukkit.class); var bridges = mockStatic(AuctionSignInputBridges.class);
             var items = mockStatic(ItemStack.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            var plugin = mock(ShotzokCorePlugin.class); when(plugin.getDataFolder()).thenReturn(directory.toFile());
            when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger()); when(plugin.isEnabled()).thenReturn(true);
            when(plugin.uiPreferences()).thenReturn(new com.shotzok.core.preference.PlayerUiPreferenceStore(
                    directory.resolve("ui-preferences.yml"), Logger.getAnonymousLogger()));
            bridges.when(() -> AuctionSignInputBridges.create(plugin)).thenReturn(mock(AuctionSignInputBridge.class));
            var config = mock(AuctionConfig.class, RETURNS_DEEP_STUBS);
            when(config.search().maximumQueryLength()).thenReturn(120); when(config.search().maximumTokens()).thenReturn(8);
            when(config.search().maximumIndexedListings()).thenReturn(1000); when(config.search().aliases()).thenReturn(Map.of());
            when(config.browse().listingDisplay().unknownSeller()).thenReturn("Unknown");
            var money = mock(ShotzokMoneyModule.class); var store = mock(AuctionPersistenceService.class);
            when(money.auctionPersistence()).thenReturn(Optional.of(store));
            var module = mock(ShotzokAuctionModule.class, RETURNS_DEEP_STUBS);
            try (var controller = new AuctionPublicGuiController(plugin, money, module, config,
                    new NamespacedKey("test", "projection"), mock(ClientSupport.class), Optional::empty)) {
                set(controller, "indexReady", true);
                // Run the bounded worker inline so Bukkit item reads remain on this fixture's main thread.
                var executor = mock(ThreadPoolExecutor.class);
                doAnswer(call -> { ((Runnable) call.getArgument(0)).run(); return null; }).when(executor).execute(any());
                set(controller, "queryExecutor", executor);
                var index = new AuctionSearchIndex(1000); set(controller, "index", index);
                var valid = row(1, AuctionListingState.ACTIVE, 1, Instant.now().plusSeconds(600), new byte[]{1});
                var sold = row(2, AuctionListingState.SOLD, 1, Instant.now().plusSeconds(600), new byte[]{2});
                var expired = row(3, AuctionListingState.ACTIVE, 1, Instant.now().minusSeconds(1), new byte[]{3});
                var changed = row(4, AuctionListingState.ACTIVE, 2, Instant.now().plusSeconds(600), new byte[]{4});
                var badHash = row(5, AuctionListingState.ACTIVE, 1, Instant.now().plusSeconds(600), new byte[]{5});
                var expiredGear = row(6, AuctionListingState.ACTIVE, 1, Instant.now().plusSeconds(600), new byte[]{6});
                List<AuctionListingSnapshot> rows = List.of(valid, sold, expired, changed, badHash, expiredGear);
                index.replace(rows.stream().map(row -> new AuctionIndexedListing(row.listingId(), 1, row.sellerId(), row.price(),
                        row.sequence(), row.createdAt(), row.materialKey(), row.quantity(), Set.of("diamond"), Set.of(), Map.of(), List.of())).toList());
                when(store.listingsById(anyList())).thenReturn(CompletableFuture.completedFuture(rows));
                var item = mock(ItemStack.class); var meta = mock(ItemMeta.class);
                when(item.getItemMeta()).thenReturn(meta); when(meta.displayName()).thenReturn(Component.text("Diamond"));
                var oldGear = mock(ItemStack.class);
                items.when(() -> ItemStack.deserializeBytes(new byte[]{1})).thenReturn(item);
                items.when(() -> ItemStack.deserializeBytes(new byte[]{6})).thenReturn(oldGear);
                when(module.expiredGear().expired(oldGear)).thenReturn(true);
                var page = controller.publicPage("diamond", 0, 10).get();
                assertEquals(1, page.entries().size());
                assertEquals("Diamond", page.entries().getFirst().get("item"));
                assertEquals("1", page.entries().getFirst().get("listing"));
                assertEquals(Set.of("listing", "item", "quantity", "seller", "price", "seconds"), page.entries().getFirst().keySet());
                items.verify(() -> ItemStack.deserializeBytes(new byte[]{2}), never());
                items.verify(() -> ItemStack.deserializeBytes(new byte[]{3}), never());
                items.verify(() -> ItemStack.deserializeBytes(new byte[]{4}), never());
                items.verify(() -> ItemStack.deserializeBytes(new byte[]{5}), never());
                verify(store, never()).purchase(any());
                assertThrows(ExecutionException.class, () -> controller.publicPage("@@invalid", 0, 10).get());
                assertThrows(ExecutionException.class, () -> controller.publicPage("diamond", 0, 16).get());
                when(store.listingsById(anyList())).thenReturn(CompletableFuture.failedFuture(new IllegalStateException("offline")));
                assertThrows(ExecutionException.class, () -> controller.publicPage("diamond", 0, 10).get());
            }
        }
    }
    private static AuctionListingSnapshot row(int sequence, AuctionListingState state, int revision, Instant expiry, byte[] bytes) throws Exception {
        return new AuctionListingSnapshot(sequence, UUID.randomUUID(), UUID.randomUUID(), new MoneyAmount(10000), "minecraft:diamond", 1,
                1, 4000, bytes, sequence == 5 ? new byte[32] : MessageDigest.getInstance("SHA-256").digest(bytes), state, revision,
                Instant.now().minusSeconds(60), expiry, Optional.empty(), Optional.empty(), "");
    }
    private static void set(Object object, String name, Object value) throws Exception {
        var field = object.getClass().getDeclaredField(name); field.setAccessible(true); field.set(object, value);
    }
}
