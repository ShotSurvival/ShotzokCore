package com.shotzok.challenges.sell;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.challenges.ChallengeCategory;
import com.shotzok.economy.money.MoneyAmount;
import java.util.Set;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

class SellChallengeProgressViewTest {
    private static final SellChallengeDefinition DEFINITION =
            new SellChallengeDefinition(
                    "farming_carrots",
                    "carrots",
                    ChallengeCategory.FARMING,
                    true,
                    "Carrots",
                    "Earn %target% by selling carrots",
                    Material.CARROT,
                    Set.of(Material.CARROT),
                    MoneyAmount.ofCents(100L),
                    50L,
                    "a".repeat(64));

    @Test
    void incompleteProgressUsesExactCentsAndIntegerPercent() {
        SellChallengeProgressView view =
                new SellChallengeProgressView(
                        DEFINITION,
                        33L,
                        0L,
                        false,
                        false);

        assertFalse(view.ready());
        assertEquals(MoneyAmount.ofCents(33L), view.displayedProgress());
        assertEquals(MoneyAmount.ofCents(67L), view.remaining());
        assertEquals(33, view.percent());
    }

    @Test
    void overflowEarningsRemainForRepeatableClaims() {
        SellChallengeProgressView first =
                new SellChallengeProgressView(
                        DEFINITION,
                        250L,
                        0L,
                        false,
                        false);
        SellChallengeProgressView second =
                new SellChallengeProgressView(
                        DEFINITION,
                        250L,
                        1L,
                        false,
                        false);
        SellChallengeProgressView third =
                new SellChallengeProgressView(
                        DEFINITION,
                        250L,
                        2L,
                        false,
                        false);

        assertTrue(first.ready());
        assertTrue(second.ready());
        assertFalse(third.ready());
        assertEquals(100L, first.displayedProgress().cents());
        assertEquals(100L, second.displayedProgress().cents());
        assertEquals(50L, third.displayedProgress().cents());
    }

    @Test
    void impossibleClaimCountFailsClosed() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new SellChallengeProgressView(
                        DEFINITION,
                        99L,
                        1L,
                        false,
                        false));
    }

    @Test
    void percentCalculationDoesNotOverflowAtMoneyMaximum() {
        SellChallengeDefinition maximum = new SellChallengeDefinition(
                "mining_stone",
                "stone",
                ChallengeCategory.MINING,
                true,
                "Stone",
                "Earn %target%",
                Material.STONE,
                Set.of(Material.STONE),
                MoneyAmount.ofCents(MoneyAmount.HARD_MAX_CENTS),
                1L,
                "b".repeat(64));
        SellChallengeProgressView view =
                new SellChallengeProgressView(
                        maximum,
                        MoneyAmount.HARD_MAX_CENTS - 1L,
                        0L,
                        false,
                        false);

        assertEquals(99, view.percent());
    }
}
