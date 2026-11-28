package com.shotzok.economy.money.persistence;

import java.util.List;

record MoneySchemaMigration(
        int version,
        String name,
        boolean destructive,
        List<String> statements,
        List<String> targetSchemaStatements
) {
    MoneySchemaMigration(int version, String name, boolean destructive, List<String> statements) {
        this(version, name, destructive, statements, List.of());
    }

    MoneySchemaMigration {
        if (version < 1 || name == null || name.isBlank()) {
            throw new IllegalArgumentException("Invalid Money schema migration.");
        }
        statements = List.copyOf(statements);
        targetSchemaStatements = List.copyOf(targetSchemaStatements);
        if (statements.isEmpty()) {
            throw new IllegalArgumentException("Money schema migration cannot be empty.");
        }
        if (destructive && targetSchemaStatements.isEmpty()) {
            throw new IllegalArgumentException(
                    "A destructive Money migration requires an explicit target schema manifest.");
        }
    }
}
