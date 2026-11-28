package com.shotzok.challenges.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.challenges.phase3.ChallengeCycleSnapshot;
import com.shotzok.challenges.phase3.ChallengeMutationResult;
import com.shotzok.challenges.phase3.ChallengePhase3Config;
import com.shotzok.challenges.phase3.ChallengePhase3Status;
import com.shotzok.challenges.phase3.ChallengeSelectionEvent;
import com.shotzok.challenges.phase3.ChallengeSellDefinition;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.sell.CompletedSellOutboxEvent;
import com.shotzok.economy.sell.CompletedSellReceipt;
import com.shotzok.economy.sell.CompletedSellStreamHead;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class ChallengeReceiptRandomizedModelTest {
    private static final Instant START =
            Instant.parse("2026-07-30T00:00:00Z");
    private static final String DATABASE_ID =
            "11111111111111112222222222222222";

    @TempDir
    Path temporaryDirectory;

    @Test
    void threeThousandReceiptsReplaysAndResetsMatchTrustedModel()
            throws Exception {
        SQLiteChallengePhase3Service service =
                new SQLiteChallengePhase3Service(
                        temporaryDirectory,
                        new ChallengePhase3Config(
                                1_000,
                                128,
                                5_000,
                                3),
                        Logger.getLogger(getClass().getName()),
                        Clock.fixed(
                                START.plus(Duration.ofHours(12)),
                                ZoneOffset.UTC),
                        ChallengeStoreFaultInjector.NONE);
        await(service.start());
        await(service.installCycle(cycle()));
        await(service.appendSelection(selection()));

        Random random = new Random(0x5E11C0DEL);
        List<UUID> players = java.util.stream.IntStream.range(0, 8)
                .mapToObj(index -> new UUID(7L, index + 1L))
                .toList();
        List<CompletedSellOutboxEvent> uniqueEvents = new ArrayList<>();
        List<Operation> operations = new ArrayList<>();
        Map<UUID, long[]> model = new HashMap<>();
        long sequence = 0L;
        for (int index = 0; index < 3_000; index++) {
            int choice = random.nextInt(100);
            if (uniqueEvents.isEmpty()
                    || (choice < 64 && sequence < 2_000L)) {
                sequence++;
                UUID player = players.get(random.nextInt(players.size()));
                long dirt = random.nextLong(1L, 51L);
                long stone = random.nextLong(1L, 76L);
                CompletedSellOutboxEvent event = event(
                        random,
                        sequence,
                        player,
                        dirt,
                        stone);
                uniqueEvents.add(event);
                operations.add(new Consume(event));
                long[] expected =
                        model.computeIfAbsent(player, ignored -> new long[2]);
                expected[0] = Math.addExact(expected[0], dirt);
                expected[1] = Math.addExact(expected[1], stone);
            } else if (choice < 90) {
                operations.add(new Consume(uniqueEvents.get(
                        random.nextInt(uniqueEvents.size()))));
            } else {
                UUID player = players.get(random.nextInt(players.size()));
                operations.add(new Reset(player, sequence));
                model.put(player, new long[2]);
            }
        }
        while (sequence < 2_000L) {
            sequence++;
            UUID player = players.get(random.nextInt(players.size()));
            long dirt = random.nextLong(1L, 51L);
            long stone = random.nextLong(1L, 76L);
            CompletedSellOutboxEvent event = event(
                    random,
                    sequence,
                    player,
                    dirt,
                    stone);
            uniqueEvents.add(event);
            operations.add(new Consume(event));
            long[] expected =
                    model.computeIfAbsent(player, ignored -> new long[2]);
            expected[0] = Math.addExact(expected[0], dirt);
            expected[1] = Math.addExact(expected[1], stone);
        }

        long highWatermark = sequence;
        await(service.bindSource(
                new CompletedSellStreamHead(DATABASE_ID, 0L),
                0L));
        List<CompletableFuture<?>> batch = new ArrayList<>();
        long observedHighWatermark = 0L;
        for (Operation operation : operations) {
            if (operation instanceof Reset reset) {
                awaitBatch(batch);
                observedHighWatermark = Math.max(
                        observedHighWatermark,
                        reset.outboxCutoff());
                await(resetPlayer(
                        service,
                        reset.playerId(),
                        observedHighWatermark));
                continue;
            }
            Consume consume = (Consume) operation;
            observedHighWatermark = Math.max(
                    observedHighWatermark,
                    consume.event().sequence());
            batch.add(service.consume(
                    new CompletedSellStreamHead(
                            DATABASE_ID,
                            observedHighWatermark),
                    consume.event()));
            if (batch.size() == 32) {
                awaitBatch(batch);
            }
        }
        awaitBatch(batch);

        for (UUID player : players) {
            Map<String, Long> actual = new HashMap<>();
            for (var progress : await(service.progress(
                    player,
                    "daily-2026-07-30"))) {
                actual.put(
                        progress.definitionId(),
                        progress.earnedCents());
            }
            long[] expected = model.getOrDefault(player, new long[2]);
            assertEquals(
                    expected[0],
                    actual.getOrDefault("sell-dirt", 0L),
                    "dirt earnings diverged for " + player);
            assertEquals(
                    expected[1],
                    actual.getOrDefault("sell-stone", 0L),
                    "stone earnings diverged for " + player);
        }
        assertEquals(
                highWatermark,
                await(service.streamState()).orElseThrow().cursor());
        assertTrue(await(service.integrityReport()).healthy());
        await(service.shutdown());
    }

    private static ChallengeCycleSnapshot cycle() {
        return new ChallengeCycleSnapshot(
                "daily-2026-07-30",
                1L,
                START,
                START.plus(Duration.ofDays(1L)),
                hash(1),
                List.of(
                        new ChallengeSellDefinition(
                                "sell-dirt",
                                100L,
                                10L,
                                List.of("minecraft:dirt"),
                                hash(2)),
                        new ChallengeSellDefinition(
                                "sell-stone",
                                100L,
                                10L,
                                List.of("minecraft:stone"),
                                hash(3))));
    }

    private static ChallengeSelectionEvent selection() {
        return new ChallengeSelectionEvent(
                UUID.fromString(
                        "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"),
                "daily-2026-07-30",
                START,
                List.of("sell-dirt", "sell-stone"),
                hash(4));
    }

    private static CompletedSellOutboxEvent event(
            Random random,
            long sequence,
            UUID player,
            long dirt,
            long stone
    ) {
        UUID saleId = uuid(random);
        UUID receiptId = uuid(random);
        List<CompletedSellReceipt.Line> lines = List.of(
                new CompletedSellReceipt.Line(
                        "minecraft:dirt",
                        1L,
                        MoneyAmount.ofCents(dirt)),
                new CompletedSellReceipt.Line(
                        "minecraft:stone",
                        1L,
                        MoneyAmount.ofCents(stone)));
        CompletedSellReceipt provisional = new CompletedSellReceipt(
                sequence,
                saleId,
                receiptId,
                saleId,
                player,
                MoneyAmount.ofCents(Math.addExact(dirt, stone)),
                lines,
                hash(5),
                "ab".repeat(32),
                START.plusSeconds(sequence),
                hash(6));
        ChallengePayloadCodec codec = new ChallengePayloadCodec();
        byte[] receiptHash =
                codec.sha256(codec.receiptCanonical(provisional));
        return new CompletedSellOutboxEvent(
                sequence,
                uuid(random),
                new CompletedSellReceipt(
                        sequence,
                        saleId,
                        receiptId,
                        saleId,
                        player,
                        provisional.total(),
                        lines,
                        provisional.itemManifestSha256(),
                        provisional.priceCatalogFingerprint(),
                        provisional.completedAt(),
                        receiptHash));
    }

    private static UUID uuid(Random random) {
        return new UUID(random.nextLong(), random.nextLong());
    }

    private static byte[] hash(int value) {
        byte[] hash = new byte[32];
        Arrays.fill(hash, (byte) value);
        return hash;
    }

    private static CompletableFuture<ChallengeMutationResult> resetPlayer(
            SQLiteChallengePhase3Service service,
            UUID playerId,
            long outboxCutoff
    ) {
        UUID resetId = UUID.randomUUID();
        return service.preparePlayerReset(
                        resetId,
                        playerId,
                        new CompletedSellStreamHead(
                                DATABASE_ID,
                                outboxCutoff))
                .thenCompose(prepared ->
                        prepared.status() == ChallengePhase3Status.APPLIED
                                || prepared.status()
                                == ChallengePhase3Status.ALREADY_APPLIED
                                ? service.completePlayerReset(
                                resetId,
                                playerId)
                                : CompletableFuture.completedFuture(prepared));
    }

    private static void awaitBatch(List<CompletableFuture<?>> batch)
            throws Exception {
        if (batch.isEmpty()) {
            return;
        }
        CompletableFuture.allOf(
                        batch.toArray(CompletableFuture[]::new))
                .get(30, TimeUnit.SECONDS);
        batch.clear();
    }

    private static <T> T await(CompletableFuture<T> future)
            throws Exception {
        return future.get(30, TimeUnit.SECONDS);
    }

    private sealed interface Operation permits Consume, Reset {
    }

    private record Consume(CompletedSellOutboxEvent event)
            implements Operation {
    }

    private record Reset(UUID playerId, long outboxCutoff)
            implements Operation {
    }
}
