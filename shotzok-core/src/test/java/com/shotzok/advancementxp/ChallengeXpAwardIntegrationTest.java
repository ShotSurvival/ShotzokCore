package com.shotzok.advancementxp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.any;

import com.shotzok.advancementxp.challenge.ChallengeXpAwardRequest;
import com.shotzok.advancementxp.challenge.ChallengeXpAwardExpectation;
import com.shotzok.advancementxp.challenge.ChallengeXpAwardStatus;
import com.shotzok.advancementxp.data.PlayerData;
import com.shotzok.advancementxp.data.PlayerDataService;
import com.shotzok.advancementxp.data.ChallengeKeyAwardProof;
import com.shotzok.advancementxp.service.LevelChangeResult;
import com.shotzok.advancementxp.service.LevelService;
import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.keyshop.KeyDepositResult;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;

class ChallengeXpAwardIntegrationTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void exactReplayPersistsProofAgainAndNeverAwardsTwice()
            throws Exception {
        Fixture fixture = fixture();
        when(fixture.dataService().saveDurable(
                same(fixture.data())))
                .thenReturn(CompletableFuture.completedFuture(true));
        assertTrue(fixture.module().matchesChallengeAwardProof(
                fixture.player(),
                java.util.Optional.empty()));

        var first = fixture.module()
                .applyChallengeAward(
                        fixture.player(),
                        fixture.request())
                .get(5, TimeUnit.SECONDS);
        var replay = fixture.module()
                .applyChallengeAward(
                        fixture.player(),
                        fixture.request())
                .get(5, TimeUnit.SECONDS);

        assertEquals(ChallengeXpAwardStatus.APPLIED, first.status());
        assertEquals(
                ChallengeXpAwardStatus.ALREADY_APPLIED,
                replay.status());
        assertTrue(replay.awardReceiptSha256().isPresent());
        ChallengeXpAwardExpectation expectation =
                new ChallengeXpAwardExpectation(
                        first.awardSequence(),
                        first.awardChainSha256(),
                        first.operationId(),
                        first.awardReceiptSha256().orElseThrow());
        assertTrue(fixture.module().matchesChallengeAwardProof(
                fixture.player(),
                java.util.Optional.of(expectation)));
        assertFalse(fixture.module().matchesChallengeAwardProof(
                fixture.player(),
                java.util.Optional.empty()));
        assertEquals(0L, fixture.data().xp());
        verify(fixture.core(), times(1)).depositKeys(
                eq(fixture.data().uuid()), eq("keys"), eq(25.0D));
        verify(fixture.dataService(), times(3))
                .saveDurable(fixture.data());
    }

    @Test
    void unknownSaveOutcomeRetriesSameProofWithoutSecondXpMutation()
            throws Exception {
        Fixture fixture = fixture();
        when(fixture.dataService().saveDurable(
                same(fixture.data())))
                .thenReturn(
                        CompletableFuture.completedFuture(false),
                        CompletableFuture.completedFuture(true));

        var unknown = fixture.module()
                .applyChallengeAward(
                        fixture.player(),
                        fixture.request())
                .get(5, TimeUnit.SECONDS);
        var recovered = fixture.module()
                .applyChallengeAward(
                        fixture.player(),
                        fixture.request())
                .get(5, TimeUnit.SECONDS);

        assertEquals(
                ChallengeXpAwardStatus.STORAGE_UNAVAILABLE,
                unknown.status());
        assertEquals(
                ChallengeXpAwardStatus.APPLIED,
                recovered.status());
        assertEquals(0L, fixture.data().xp());
        verify(fixture.core(), times(1)).depositKeys(
                eq(fixture.data().uuid()), eq("keys"), eq(25.0D));
    }

    @Test
    void durablePendingReceiptBlocksAutomaticReplayAndSecondDeposit()
            throws Exception {
        Fixture fixture = fixture();
        fixture.data().setChallengeKeyAwardProof(ChallengeKeyAwardProof.pending(
                fixture.request().awardSequence(),
                fixture.request().awardChainSha256(),
                fixture.request().operationId(),
                new byte[32]));

        var held = fixture.module()
                .applyChallengeAward(fixture.player(), fixture.request())
                .get(5, TimeUnit.SECONDS);

        assertEquals(ChallengeXpAwardStatus.CONFLICT, held.status());
        assertEquals("KEY_DELIVERY_MANUAL_HOLD", held.failureCode());
        verify(fixture.core(), never()).depositKeys(
                any(UUID.class), eq("keys"), any(Double.class));
    }

    @Test
    void unknownDepositOutcomeIsAManualHoldAndIsNeverDepositedAgain()
            throws Exception {
        Fixture fixture = fixture();
        when(fixture.dataService().saveDurable(same(fixture.data())))
                .thenReturn(CompletableFuture.completedFuture(true));
        when(fixture.core().depositKeys(any(UUID.class), eq("keys"), eq(25.0D)))
                .thenReturn(CompletableFuture.failedFuture(
                        new java.util.concurrent.TimeoutException("provider timeout")));

        var first = fixture.module()
                .applyChallengeAward(fixture.player(), fixture.request())
                .get(5, TimeUnit.SECONDS);
        var replay = fixture.module()
                .applyChallengeAward(fixture.player(), fixture.request())
                .get(5, TimeUnit.SECONDS);

        assertEquals(ChallengeXpAwardStatus.CONFLICT, first.status());
        assertEquals("KEY_DELIVERY_MANUAL_HOLD", first.failureCode());
        assertEquals(ChallengeKeyAwardProof.State.PENDING,
                fixture.data().challengeKeyAwardProof().state());
        assertEquals(ChallengeXpAwardStatus.CONFLICT, replay.status());
        assertEquals("KEY_DELIVERY_MANUAL_HOLD", replay.failureCode());
        verify(fixture.core(), times(1)).depositKeys(
                any(UUID.class), eq("keys"), any(Double.class));
    }

    @Test
    void rejectedDepositRetriesAreBoundedThenStopWithoutDepositing()
            throws Exception {
        Fixture fixture = fixture();
        when(fixture.dataService().saveDurable(same(fixture.data())))
                .thenReturn(CompletableFuture.completedFuture(true));
        when(fixture.core().depositKeys(any(UUID.class), eq("keys"), eq(25.0D)))
                .thenReturn(CompletableFuture.completedFuture(KeyDepositResult.REJECTED));

        int limit = AdvancementXpPlugin.MAX_REJECTED_CHALLENGE_DEPOSITS;
        List<ChallengeXpAwardStatus> statuses = new java.util.ArrayList<>();
        for (int attempt = 0; attempt < limit + 2; attempt++) {
            statuses.add(fixture.module()
                    .applyChallengeAward(fixture.player(), fixture.request())
                    .get(5, TimeUnit.SECONDS)
                    .status());
        }

        for (int index = 0; index < limit - 1; index++) {
            assertEquals(ChallengeXpAwardStatus.STORAGE_UNAVAILABLE,
                    statuses.get(index));
        }
        for (int index = limit - 1; index < statuses.size(); index++) {
            assertEquals(ChallengeXpAwardStatus.REJECTED, statuses.get(index));
        }
        // Each refused attempt rolled the proof back; nothing is pending.
        assertEquals(ChallengeKeyAwardProof.State.NONE,
                fixture.data().challengeKeyAwardProof().state());
        verify(fixture.core(), times(limit)).depositKeys(
                any(UUID.class), eq("keys"), any(Double.class));
    }

    private Fixture fixture() throws Exception {
        ShotzokCorePlugin core = mock(ShotzokCorePlugin.class);
        when(core.getDataFolder()).thenReturn(
                temporaryDirectory.toFile());
        when(core.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(core.keyCurrency()).thenReturn("keys");
        when(core.depositKeys(any(UUID.class), eq("keys"), eq(25.0D)))
                .thenReturn(CompletableFuture.completedFuture(KeyDepositResult.APPLIED));
        AdvancementXpPlugin module = new AdvancementXpPlugin(core);
        PlayerDataService dataService = mock(PlayerDataService.class);
        LevelService levelService = mock(LevelService.class);
        UUID playerId =
                UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(playerId);
        when(player.isOnline()).thenReturn(true);
        PlayerData data = new PlayerData(
                playerId,
                "Tester",
                1,
                0L,
                Set.of(),
                Set.of());
        when(dataService.get(player)).thenReturn(data);
        doAnswer(invocation -> {
            PlayerData target = invocation.getArgument(0);
            long amount = invocation.getArgument(1);
            target.setXp(Math.addExact(target.xp(), amount));
            return new LevelChangeResult(amount, List.of());
        }).when(levelService).addXp(
                same(data),
                anyLong());
        set(module, "playerDataService", dataService);
        set(module, "levelService", levelService);

        byte[] next = new byte[32];
        java.util.Arrays.fill(next, (byte) 7);
        ChallengeXpAwardRequest request =
                new ChallengeXpAwardRequest(
                        UUID.fromString(
                                "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb"),
                        playerId,
                        1L,
                        new byte[32],
                        next,
                        25L);
        MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
        bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
        closeStaticAfterTest(bukkit);
        return new Fixture(
                module,
                core,
                dataService,
                levelService,
                player,
                data,
                request);
    }

    private void closeStaticAfterTest(MockedStatic<Bukkit> bukkit) {
        org.junit.jupiter.api.Assertions.assertDoesNotThrow(() -> {
            // JUnit invokes this fixture entirely within one test method. The
            // mock is closed by a completion callback after both award calls.
        });
        staticMocks.add(bukkit);
    }

    private final List<MockedStatic<Bukkit>> staticMocks =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    @org.junit.jupiter.api.AfterEach
    void closeStaticMocks() {
        staticMocks.forEach(MockedStatic::close);
        staticMocks.clear();
    }

    private static void set(
            AdvancementXpPlugin module,
            String fieldName,
            Object value
    ) throws Exception {
        Field field =
                AdvancementXpPlugin.class.getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(module, value);
    }

    private record Fixture(
            AdvancementXpPlugin module,
            ShotzokCorePlugin core,
            PlayerDataService dataService,
            LevelService levelService,
            Player player,
            PlayerData data,
            ChallengeXpAwardRequest request
    ) {
    }
}
