package com.shotzok.economy.bank;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.money.ShotzokMoneyModule;
import java.util.*;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BankTransfersTest {
    @BeforeAll static void registry() { com.shotzok.economy.sell.PaperRegistryTestBootstrap.install(); }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void cashRightClickDepositsOneOrOnlyTheWholeMainHandStack(boolean sneaking) throws Exception {
        try (var h = new Harness()) {
            var held = CashStacksTest.bills(5); h.items[5] = physical(held);
            h.items[0] = physical(CashStacksTest.bills(2));
            when(h.player.isSneaking()).thenReturn(sneaking);
            h.module.depositHeldFromClick(h.player);
            assertEquals(sneaking ? held : held.subList(0, 1), h.plan().inputs());
            assertSame(h.items[0], h.after()[0]);
            if (sneaking) assertNull(h.after()[5]);
            else assertEquals(held.subList(1, 5), CashItems.claims(h.after()[5]).orElseThrow());
        }
    }

    @Test void rightClickDuringAnotherTransferOrWithoutPermissionCannotStartAnotherDeposit() throws Exception {
        try (var h = new Harness()) {
            h.items[5] = physical(CashStacksTest.bills(5));
            when(h.transfers.blocked(any())).thenReturn(true); h.module.depositHeldFromClick(h.player);
            when(h.transfers.blocked(any())).thenReturn(false);
            when(h.player.hasPermission(anyString())).thenReturn(false); h.module.depositHeldFromClick(h.player);
            verify(h.transfers, never()).begin(any()); assertTrue(h.serialized.isEmpty());
        }
    }

    @ParameterizedTest @ValueSource(ints = {1, 22})
    void depositingOneHalfNeverConsumesTheOtherSplitStack(int count) throws Exception {
        try (var h = new Harness()) {
            var original = CashStacksTest.bills(count * 2);
            h.items[5] = physical(original.subList(0, count));
            h.items[14] = physical(original.subList(count, count * 2));
            h.command("deposit");
            CashPlan plan = h.plan();
            assertEquals(original.subList(0, count), plan.inputs());
            assertEquals(count * 100_000L, plan.valueCents());
            assertNull(h.after()[5]);
            assertEquals(original.subList(count, count * 2), CashItems.claims(h.after()[14]).orElseThrow());
            assertEquals(count, h.items[5].getAmount()); // Only the durable coordinator may apply the plan.
        }
    }

    @ParameterizedTest @ValueSource(strings = {"bank", "deposit"})
    void depositingThreeOfFivePreservesTheOtherTwoIdentitiesAndEveryOtherSlot(String command) throws Exception {
        try (var h = new Harness()) {
            var held = CashStacksTest.bills(5); h.items[5] = physical(held);
            h.items[0] = physical(CashStacksTest.bills(44));
            assertTrue(h.module.onCommand(h.player, command, command.equals("bank") ? new String[]{"deposit", "3"} : new String[]{"3"}));
            assertEquals(held.subList(0, 3), h.plan().inputs());
            assertEquals(300_000, h.plan().valueCents());
            assertEquals(held.subList(3, 5), CashItems.claims(h.after()[5]).orElseThrow());
            assertSame(h.items[0], h.after()[0]);
        }
    }

    @ParameterizedTest @ValueSource(strings = {"bank", "deposit"})
    void omittedCountDepositsAllFiveHeldBills(String command) throws Exception {
        try (var h = new Harness()) {
            var held = CashStacksTest.bills(5); h.items[5] = physical(held);
            assertTrue(h.module.onCommand(h.player, command, command.equals("bank") ? new String[]{"deposit"} : new String[0]));
            assertEquals(held, h.plan().inputs()); assertNull(h.after()[5]);
            assertEquals(500_000, h.plan().valueCents());
        }
    }

    @Test void emptyAndNonCashHandsDoNotFallBackToOtherInventoryCash() throws Exception {
        try (var h = new Harness()) {
            h.items[0] = physical(CashStacksTest.bills(5)); h.command("deposit");
            h.items[5] = mock(ItemStack.class); when(h.items[5].getType()).thenReturn(Material.DIAMOND);
            when(h.items[5].clone()).thenReturn(h.items[5]); h.command("deposit", "1");
            verify(h.transfers, never()).begin(any()); assertTrue(h.serialized.isEmpty());
        }
    }

    @ParameterizedTest @ValueSource(strings = {"0", "-1", "6", "2k", "1.5", "2147483648"})
    void invalidOrExcessBillCountCannotChangeFiveHeldBills(String count) throws Exception {
        try (var h = new Harness()) {
            h.items[5] = physical(CashStacksTest.bills(5)); h.command("deposit", count);
            verify(h.transfers, never()).begin(any()); assertTrue(h.serialized.isEmpty());
            assertEquals(5, h.items[5].getAmount());
        }
    }

    @ParameterizedTest @ValueSource(strings = {"bank", "withdraw"})
    void withdrawNinetyThousandProducesSixtyFourAndTwentySixBills(String command) throws Exception {
        try (var h = new Harness()) {
            assertTrue(h.module.onCommand(h.player, command, command.equals("bank") ? new String[]{"withdraw", "90k"} : new String[]{"90k"}));
            assertEquals(CashPlan.Kind.WITHDRAW, h.plan().kind()); assertEquals(9_000_000, h.plan().valueCents());
            assertEquals(90, h.plan().outputs().size());
            assertEquals(64, h.after()[0].getAmount()); assertEquals(26, h.after()[1].getAmount());
            assertEquals(90, h.plan().outputs().stream().map(CashToken::serial).distinct().count());
        }
    }

    @Test void withdrawalTopsUpExistingBillsOfTheSameDenominationBeforeUsingAnEmptySlot() throws Exception {
        try (var h = new Harness()) {
            var held = CashStacksTest.bills(17); h.items[3] = physical(held);
            h.command("withdraw", "17k");
            ItemStack[] after = h.after();
            var merged = CashItems.claims(after[3]).orElseThrow();
            assertEquals(34, merged.size()); assertTrue(merged.containsAll(held), "existing identities are kept");
            for (int slot = 0; slot < after.length; slot++) if (slot != 3) assertNull(after[slot], "no new stack at " + slot);
        }
        try (var h = new Harness()) {
            var held = CashStacksTest.bills(60); h.items[2] = physical(held);
            h.command("withdraw", "17k");
            ItemStack[] after = h.after();
            assertEquals(64, CashItems.claims(after[2]).orElseThrow().size());
            assertEquals(13, CashItems.claims(after[0]).orElseThrow().size(), "the rest goes to the first empty slot");
        }
    }

    @Test void depositAllTakesEveryCashStackInTheInventoryNotOnlyTheHeldOne() throws Exception {
        try (var h = new Harness()) {
            var first = CashStacksTest.bills(17); var second = CashStacksTest.bills(40);
            var stone = mock(ItemStack.class); when(stone.getType()).thenReturn(Material.STONE); when(stone.clone()).thenReturn(stone);
            h.items[3] = physical(first); h.items[20] = physical(second); h.items[7] = stone;
            h.command("deposit", "all");
            var plan = h.plan();
            assertEquals(57, plan.inputs().size());
            assertTrue(plan.inputs().containsAll(first)); assertTrue(plan.inputs().containsAll(second));
            ItemStack[] after = h.after();
            assertNull(after[3]); assertNull(after[20]); assertSame(stone, after[7], "non-cash items stay");
        }
    }

    @Test void depositAllWithoutCashChangesNothing() throws Exception {
        try (var h = new Harness()) {
            h.command("deposit", "all"); verify(h.transfers, never()).begin(any()); assertTrue(h.serialized.isEmpty());
        }
    }

    @Test void withdrawAllIsLimitedByBalanceSpaceAndTheHardMaximum() throws Exception {
        assertEquals(12, ShotzokBankModule.withdrawAllBills(1_250_000, 100_000, 2304, 2304), "pays for 12 whole bills");
        assertEquals(80, ShotzokBankModule.withdrawAllBills(999_999_999, 100_000, 80, 2304), "fills the inventory");
        assertEquals(50, ShotzokBankModule.withdrawAllBills(999_999_999, 100_000, 80, 50));
        assertEquals(0, ShotzokBankModule.withdrawAllBills(99_999, 100_000, 80, 2304));
        try (var h = new Harness()) {
            var stone = mock(ItemStack.class); when(stone.getType()).thenReturn(Material.STONE);
            Arrays.fill(h.items, stone); h.items[0] = null; h.items[5] = physical(CashStacksTest.bills(60));
            assertEquals(64 + 4, h.module.withdrawalCapacity(h.items), "one empty slot plus the free space in the bill stack");
        }
    }

    @Test void tooLittleInventorySpaceCannotWithdrawEvenTheFirstStack() throws Exception {
        try (var h = new Harness()) {
            var stone = mock(ItemStack.class); when(stone.getType()).thenReturn(Material.STONE); when(stone.clone()).thenReturn(stone);
            Arrays.fill(h.items, stone); h.items[0] = null; h.command("withdraw", "90k");
            verify(h.transfers, never()).begin(any()); assertTrue(h.serialized.isEmpty()); assertNull(h.items[0]);
        }
    }

    @ParameterizedTest @ValueSource(strings = {"0", "-2k", "2", "1.5k", "2001", "bad", "999999999999999999999999999999999999"})
    void invalidWithdrawalCannotReachTheLedger(String amount) throws Exception {
        try (var h = new Harness()) {
            h.command("withdraw", amount); verify(h.transfers, never()).begin(any()); assertTrue(h.serialized.isEmpty());
        }
    }

    @Test void legacyBundlesRemainFullyRedeemableAndPartialRequestsNeverRedeemTheWholeBundle() {
        var bundle = CashItemsTest.cash(5);
        assertEquals(500_000, CashDeposit.select(bundle, 0).inputs().getFirst().valueCents());
        assertEquals(500_000, CashDeposit.select(bundle, 5).inputs().getFirst().valueCents());
        assertEquals("legacy-deposit", assertThrows(CashDeposit.Rejected.class, () -> CashDeposit.select(bundle, 3)).getMessage());
    }

    @Test void amountParserAndSuccessLabelsUseExactMoneyValues() {
        assertEquals(2, ShotzokBankModule.withdrawalBills("2k", 100_000));
        assertEquals(90, ShotzokBankModule.withdrawalBills("90K", 100_000));
        assertEquals(1500, ShotzokBankModule.withdrawalBills("1.5m", 100_000));
        assertEquals(3, ShotzokBankModule.withdrawalBills("1500", 50_000));
        assertEquals("$2k", ShotzokBankModule.transferAmount(200_000, "$"));
        assertEquals("$3k", ShotzokBankModule.transferAmount(300_000, "$"));
        assertEquals("$2.304m", ShotzokBankModule.transferAmount(230_400_000, "$"), "all-amounts abbreviate exactly");
        assertEquals("$1.5m", ShotzokBankModule.transferAmount(150_000_000, "$"));
        assertEquals("$234k", ShotzokBankModule.transferAmount(23_400_000, "$"));
        assertEquals("$1,000.01", ShotzokBankModule.transferAmount(100_001, "$"), "never rounded, grouped instead");
        assertEquals("$1,234,567", ShotzokBankModule.transferAmount(123_456_700, "$"));
        assertEquals("$999.5", ShotzokBankModule.transferAmount(99_950, "$"));
    }

    @Test void taxCountdownShowsTheTwoLargestUnits() {
        long hour = 3_600_000L, minute = 60_000L;
        assertEquals("1d 5h", ShotzokBankModule.taxCountdown(0, 29 * hour, "d", "h", "m"));
        assertEquals("2d", ShotzokBankModule.taxCountdown(0, 48 * hour, "d", "h", "m"));
        assertEquals("5h 20m", ShotzokBankModule.taxCountdown(0, 5 * hour + 20 * minute, "d", "h", "m"));
        assertEquals("3h", ShotzokBankModule.taxCountdown(0, 3 * hour, "d", "h", "m"));
        assertEquals("1m", ShotzokBankModule.taxCountdown(0, 10_000, "d", "h", "m"), "rounds up to a whole minute");
        assertEquals("1m", ShotzokBankModule.taxCountdown(5_000, 1_000, "d", "h", "m"), "never negative");
        assertEquals("4u 30min", ShotzokBankModule.taxCountdown(0, 4 * hour + 30 * minute, "d", "u", "min"));
    }

    @Test void bankMenuAbbreviatesLargeAmounts() {
        assertEquals("$12.1m", ShotzokBankModule.compactAmount(1_212_121_212L, "$"));
        assertEquals("$12k", ShotzokBankModule.compactAmount(1_200_000L, "$"));
        assertEquals("$1.5b", ShotzokBankModule.compactAmount(150_000_000_000L, "$"));
        assertEquals("$500", ShotzokBankModule.compactAmount(50_000L, "$"));
    }

    private static ItemStack physical(List<CashToken> tokens) {
        ItemStack item = CashStacksTest.physical(tokens);
        if (item != null) when(item.clone()).thenReturn(item);
        return item;
    }
    static final class Harness implements AutoCloseable {
        final ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        final ShotzokBankModule module = spy(new ShotzokBankModule(plugin, mock(ShotzokMoneyModule.class)));
        final Player player = mock(Player.class); final ItemStack[] items = new ItemStack[36];
        final CashTransfers transfers = mock(CashTransfers.class);
        final List<ItemStack[]> serialized = new ArrayList<>();
        final MockedStatic<ItemStack> serialization = mockStatic(ItemStack.class);
        Harness() throws Exception {
            field(module, "config", BankConfig.read(BankConfigTest.defaults())); field(module, "active", true); field(module, "transfers", transfers);
            when(player.getUniqueId()).thenReturn(UUID.randomUUID()); when(player.isOnline()).thenReturn(true); when(player.hasPermission(anyString())).thenReturn(true);
            PlayerInventory inventory = mock(PlayerInventory.class); when(player.getInventory()).thenReturn(inventory);
            when(inventory.getStorageContents()).thenReturn(items); when(inventory.getHeldItemSlot()).thenReturn(5);
            var view = mock(InventoryView.class); var top = mock(Inventory.class);
            when(player.getOpenInventory()).thenReturn(view); when(view.getTopInventory()).thenReturn(top);
            when(top.getType()).thenReturn(org.bukkit.event.inventory.InventoryType.CRAFTING);
            doAnswer(call -> physical(call.getArgument(0))).when(module).stack(anyList());
            serialization.when(() -> ItemStack.serializeItemsAsBytes(any(ItemStack[].class))).thenAnswer(call -> {
                ItemStack[] image = call.getArgument(0); serialized.add(image.clone()); return new byte[]{(byte) serialized.size()};
            });
        }
        void command(String... args) { assertTrue(module.onCommand(player, "bank", args)); }
        CashPlan plan() { var argument = org.mockito.ArgumentCaptor.forClass(CashPlan.class); verify(transfers).begin(argument.capture()); return argument.getValue(); }
        ItemStack[] after() { assertEquals(2, serialized.size()); return serialized.get(1); }
        public void close() { serialization.close(); }
    }
    private static void field(Object target, String name, Object value) throws Exception {
        var field = ShotzokBankModule.class.getDeclaredField(name); field.setAccessible(true); field.set(target, value);
    }
}
