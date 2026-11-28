package com.shotzok.economy.money.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import com.shotzok.economy.sell.SellPayloadCodec;
import com.shotzok.economy.sell.SellPreparedItem;
import com.shotzok.economy.sell.SellPreparedSale;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.bukkit.Material;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MoneyNativeSellMigrationTest {
    @TempDir Path directory;

    @BeforeAll
    static void installPaperRegistry() {
        PaperRegistryTestBootstrap.install();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void existingEscrowSurvivesUpgradeOrRollbackWithItsHashesAndGuards(boolean injectFailure)
            throws Exception {
        List<MoneySchemaMigration> old = MoneySchema.migrations().subList(0, 7);
        Path backups = directory.resolve("backups");
        MoneyBackupManager manager = new MoneyBackupManager(backups, 3, MoneyTestFixture.CLOCK);
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + directory.resolve("money.db"))) {
            MoneySql.execute(connection, "PRAGMA foreign_keys = ON");
            new MoneySchemaMigrator(old, manager, MoneyTestFixture.CLOCK).migrate(connection, true);
            SellPreparedSale sale = insertLegacySale(connection);
            assertTrue(new MoneyIntegrityChecker(connection, new MoneyPayloadCodec(), MoneyTestFixture.CLOCK)
                    .check("STARTUP").healthy());
            List<MoneySchemaMigration> upgrade = new ArrayList<>(MoneySchema.migrations().subList(0, 8));
            if (injectFailure) {
                MoneySchemaMigration eighth = upgrade.removeLast();
                List<String> broken = new ArrayList<>(eighth.statements());
                // Fail after the old table was replaced and all rows copied back.
                broken.add("THIS IS DELIBERATELY INVALID SQL");
                upgrade.add(new MoneySchemaMigration(8, eighth.name(), true,
                        broken, eighth.targetSchemaStatements()));
                assertThrows(SQLException.class, () -> new MoneySchemaMigrator(
                        upgrade, manager, MoneyTestFixture.CLOCK).migrate(connection, false));
                MoneySchemaValidator.validate(connection, old, 7);
            } else {
                new MoneySchemaMigrator(upgrade, manager, MoneyTestFixture.CLOCK).migrate(connection, false);
                MoneySchemaValidator.validate(connection, upgrade, 8);
            }
            assertEquals(injectFailure ? 7 : 8, MoneySql.queryInt(connection, "PRAGMA user_version"));
            assertEquals(1, MoneySql.queryInt(connection, "SELECT COUNT(*) FROM sell_escrow_items"));
            assertEquals(35, MoneySql.queryInt(connection, "SELECT source_slot FROM sell_escrow_items"));
            assertEquals(HexFormat.of().formatHex(sale.items().getFirst().itemBytes()).toUpperCase(java.util.Locale.ROOT),
                    MoneySql.queryString(connection, "SELECT hex(item_bytes) FROM sell_escrow_items"));
            assertEquals(SellPayloadCodec.hex(sale.itemManifestSha256()),
                    MoneySql.queryString(connection, "SELECT lower(hex(item_manifest_sha256)) FROM sell_sagas"));
            assertEquals(SellPayloadCodec.hex(sale.requestSha256()),
                    MoneySql.queryString(connection, "SELECT lower(hex(request_sha256)) FROM sell_sagas"));
            assertThrows(SQLException.class, () -> MoneySql.execute(connection,
                    "DELETE FROM sell_escrow_items"));
            assertThrows(SQLException.class, () -> MoneySql.execute(connection,
                    "UPDATE sell_escrow_items SET source_slot = 34"));
            assertTrue(new MoneyIntegrityChecker(connection, new MoneyPayloadCodec(), MoneyTestFixture.CLOCK)
                    .check("STARTUP").healthy());
            try (var files = Files.list(backups)) {
                assertTrue(files.anyMatch(path -> path.getFileName().toString().endsWith(".db")));
            }
        }
    }

    private static SellPreparedSale insertLegacySale(Connection connection) throws SQLException {
        byte[] bytes = {1, 2, 3, 64};
        SellPreparedItem item = new SellPreparedItem(0, 0, 35, Material.STONE, 64,
                bytes, SellPayloadCodec.sha256(bytes), MoneyAmount.ofCents(5), MoneyAmount.ofCents(320));
        SellPreparedSale sale = new SellPreparedSale(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), "a".repeat(64), List.of(item));
        byte[] saleId = MoneySql.uuidBytes(sale.saleId());
        long now = MoneyTestFixture.CLOCK.millis();
        execute(connection, """
                INSERT INTO sell_sagas(sale_id, receipt_id, event_id, money_operation_id, player_uuid,
                    request_sha256, item_manifest_sha256, price_catalog_sha256,
                    item_count, total_quantity, total_cents, state, revision, created_at_ms)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 1, 64, 320, 'PREPARED', 0, ?)
                """, saleId, MoneySql.uuidBytes(sale.receiptId()), MoneySql.uuidBytes(sale.eventId()),
                saleId, MoneySql.uuidBytes(sale.playerId()), sale.requestSha256(), sale.itemManifestSha256(),
                sale.priceCatalogFingerprint(), now);
        execute(connection, """
                INSERT INTO sell_escrow_items(sale_id, ordinal, display_slot, source_slot, material_key,
                    quantity, serialization_version, item_bytes, item_sha256, unit_price_cents, line_total_cents)
                VALUES (?, 0, 0, 35, 'minecraft:stone', 64, 1, ?, ?, 5, 320)
                """, saleId, bytes, item.itemSha256());
        execute(connection, """
                INSERT INTO sell_saga_transitions(sale_id, revision, from_state, to_state,
                    cause_code, proof_sha256, happened_at_ms)
                VALUES (?, 0, NULL, 'PREPARED', 'DURABLE_PREPARE', ?, ?)
                """, saleId, sale.itemManifestSha256(), now);
        execute(connection, """
                INSERT INTO sell_saga_attempts(sale_id, attempted_at_ms, request_sha256,
                    result_code, matched_existing, failure_code)
                VALUES (?, ?, ?, 'APPLIED', 0, NULL)
                """, saleId, now, sale.requestSha256());
        return sale;
    }

    private static void execute(Connection connection, String sql, Object... values) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < values.length; index++) {
                statement.setObject(index + 1, values[index]);
            }
            assertEquals(1, statement.executeUpdate());
        }
    }
}
