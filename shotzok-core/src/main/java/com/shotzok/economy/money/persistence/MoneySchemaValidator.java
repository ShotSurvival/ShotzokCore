package com.shotzok.economy.money.persistence;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class MoneySchemaValidator {
    private MoneySchemaValidator() {
    }

    static void validate(
            Connection connection,
            List<MoneySchemaMigration> migrations,
            int version
    ) throws SQLException {
        Map<String, MoneySchema.SchemaObject> expected =
                MoneySchema.expectedSchemaObjects(migrations, version);
        Map<String, MoneySchema.SchemaObject> actual = new HashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT name, type, sql
                FROM sqlite_schema
                WHERE sql IS NOT NULL
                  AND name NOT LIKE 'sqlite_%'
                """);
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                String name = result.getString("name");
                if (actual.put(
                        name,
                        new MoneySchema.SchemaObject(
                                result.getString("type"),
                                result.getString("sql"))) != null) {
                    throw new SQLException("Duplicate Money schema object: " + name);
                }
            }
        }
        if (!actual.keySet().equals(expected.keySet())) {
            throw new SQLException("Money schema object set does not match schema version " + version + ".");
        }
        for (Map.Entry<String, MoneySchema.SchemaObject> entry : expected.entrySet()) {
            MoneySchema.SchemaObject stored = actual.get(entry.getKey());
            if (!entry.getValue().type().equals(stored.type())
                    || !normalize(entry.getValue().sql()).equals(normalize(stored.sql()))) {
                throw new SQLException("Money schema object was altered: " + entry.getKey());
            }
        }
        try (PreparedStatement statement = connection.prepareStatement("PRAGMA foreign_key_check");
             ResultSet result = statement.executeQuery()) {
            if (result.next()) {
                throw new SQLException("Money schema contains a foreign-key violation.");
            }
        }
    }

    private static String normalize(String sql) {
        return sql == null ? "" : sql.replaceAll("\\s+", " ").trim();
    }
}
