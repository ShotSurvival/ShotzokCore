package com.shotzok.economy.bank;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.money.ShotzokMoneyModule;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BankTaxFeedbackTest {
    @BeforeAll static void registry() { com.shotzok.economy.sell.PaperRegistryTestBootstrap.install(); }

    @Test void rejectionShowsAvailableMoneyAndReservedTaxWithoutChangingThePlayersScreen() throws Exception {
        var h = new Harness();
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getScheduler).thenReturn(h.scheduler);
            bukkit.when(() -> Bukkit.getPlayer(h.id)).thenReturn(h.player);
            h.module.taxReservedMessage(h.player);
            verify(h.player, never()).sendActionBar(any(Component.class));
            h.snapshot.complete(new BankSnapshot(h.id, 590_442, 210_751, 379_691, 500, 86_400_000));
            var message = ArgumentCaptor.forClass(Component.class); verify(h.player).sendActionBar(message.capture());
            String text = PlainTextComponentSerializer.plainText().serialize(message.getValue());
            assertTrue(text.contains("$3796.91"), text); assertTrue(text.contains("$2107.51"), text);
            assertTrue(text.contains("daily tax"), text); assertFalse(text.contains("%"), text);
            verify(h.player, never()).closeInventory(); verify(h.player, never()).openInventory(any(org.bukkit.inventory.Inventory.class));
        }
    }

    @Test void paymentSummaryNamesTheRecipientAndAbbreviatesAmounts() throws Exception {
        var h = new Harness();
        var yaml = BankConfigTest.defaults();
        yaml.set("messages.payment-summary.text", "&fYou paid %recipient% %gross% (%player%, %tax% tax, %gross-exact%)");
        field(h.module, "config", BankConfig.read(yaml));
        var payment = PaymentTax.calculate(com.shotzok.economy.money.MoneyAmount.ofCents(100_000_000), 300);
        h.module.paymentFeedback(h.player, payment, "Steve");
        var message = ArgumentCaptor.forClass(Component.class); verify(h.player).sendActionBar(message.capture());
        String text = PlainTextComponentSerializer.plainText().serialize(message.getValue());
        assertEquals("You paid Steve $1m (Steve, $30k tax, $1000000)", text);
    }

    @Test void untaxedPaymentsSendNoSummary() throws Exception {
        var h = new Harness();
        h.module.paymentFeedback(h.player, PaymentTax.calculate(com.shotzok.economy.money.MoneyAmount.ofCents(100_000), 0), "Steve");
        verify(h.player, never()).sendActionBar(any(Component.class));
    }

    @Test void disconnectSuppressesDelayedTaxFeedback() throws Exception {
        var h = new Harness();
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getScheduler).thenReturn(h.scheduler);
            bukkit.when(() -> Bukkit.getPlayer(h.id)).thenReturn(h.player);
            h.module.taxReservedMessage(h.player); when(h.player.isOnline()).thenReturn(false);
            h.snapshot.complete(new BankSnapshot(h.id, 590_442, 210_751, 379_691, 500, 86_400_000));
            verify(h.player, never()).sendActionBar(any(Component.class));
        }
    }

    private static final class Harness {
        final UUID id = UUID.randomUUID();
        final ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        final ShotzokBankModule module = new ShotzokBankModule(plugin, mock(ShotzokMoneyModule.class));
        final Player player = mock(Player.class);
        final BankPersistenceService store = mock(BankPersistenceService.class);
        final BukkitScheduler scheduler = mock(BukkitScheduler.class);
        final CompletableFuture<BankSnapshot> snapshot = new CompletableFuture<>();
        Harness() throws Exception {
            when(plugin.isEnabled()).thenReturn(true);
            when(player.getUniqueId()).thenReturn(id); when(player.isOnline()).thenReturn(true);
            field(module, "active", true); field(module, "config", BankConfig.read(BankConfigTest.defaults())); field(module, "store", store);
            when(store.bankSnapshot(id)).thenReturn(snapshot);
            when(scheduler.runTask(eq(plugin), any(Runnable.class))).thenAnswer(call -> {
                ((Runnable) call.getArgument(1)).run(); return null;
            });
        }
    }
    private static void field(Object target, String name, Object value) throws Exception {
        var field = target.getClass().getDeclaredField(name); field.setAccessible(true); field.set(target, value);
    }
}
