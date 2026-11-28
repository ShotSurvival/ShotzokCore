package com.shotzok.economy.shop;

import static org.junit.jupiter.api.Assertions.*;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.shop.MoneyShopJournal.Purchase;
import com.shotzok.economy.shop.MoneyShopJournal.Stage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MoneyShopJournalTest {
    @TempDir Path directory;

    @Test void legacyPearlJournalRoundTripAndCompletedPurchaseNotReplayed() throws Exception {
        var journal = new MoneyShopJournal(directory);
        var purchase = new Purchase(UUID.randomUUID(), UUID.randomUUID(), "ENDER_PEARL", 64,
                MoneyAmount.parse("1600"), Stage.PENDING, "");
        journal.save(purchase);
        assertEquals(purchase, new MoneyShopJournal(directory).load().get(purchase.player()));
        journal.save(purchase.at(Stage.INTENT, "a".repeat(64)));
        assertEquals(Stage.INTENT, journal.load().get(purchase.player()).stage());
        journal.save(purchase.at(Stage.DONE, ""));
        assertTrue(journal.load().isEmpty());
    }

    @Test void corruptedAndTruncatedJournalFailClosed() throws Exception {
        var purchase = new Purchase(UUID.randomUUID(), UUID.randomUUID(), "OBSIDIAN", 1,
                MoneyAmount.parse("20"), Stage.PENDING, "");
        byte[] data = MoneyShopJournal.encode(purchase);
        data[12] ^= 1;
        assertThrows(IOException.class, () -> MoneyShopJournal.decode(data));
        assertThrows(IOException.class, () -> MoneyShopJournal.decode(new byte[0]));
    }

    @Test void invalidAmountsOrProofCannotBePersisted() {
        UUID player = UUID.randomUUID(), op = UUID.randomUUID();
        for (int amount : new int[] {-1, 0, 65}) {
            assertThrows(IllegalArgumentException.class, () -> new Purchase(player, op, "OBSIDIAN", amount,
                    MoneyAmount.parse("20"), Stage.PENDING, ""));
        }
        assertThrows(IllegalArgumentException.class, () -> new Purchase(player, op, "OBSIDIAN", 1,
                MoneyAmount.ZERO, Stage.PENDING, ""));
        assertThrows(IllegalArgumentException.class, () -> new Purchase(player, op, "OBSIDIAN", 1,
                MoneyAmount.parse("20"), Stage.INTENT, ""));
    }
}
