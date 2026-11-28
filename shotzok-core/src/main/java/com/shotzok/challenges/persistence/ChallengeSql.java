package com.shotzok.challenges.persistence;

import java.nio.ByteBuffer;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

final class ChallengeSql {
    private ChallengeSql() {
    }

    static void execute(Connection connection, String sql) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.execute();
        }
    }

    static int queryInt(Connection connection, String sql) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet result = statement.executeQuery()) {
            if (!result.next()) {
                throw new SQLException("Challenge query returned no rows.");
            }
            int value = result.getInt(1);
            if (result.next()) {
                throw new SQLException("Challenge scalar query returned multiple rows.");
            }
            return value;
        }
    }

    static long queryLong(Connection connection, String sql) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet result = statement.executeQuery()) {
            if (!result.next()) {
                throw new SQLException("Challenge query returned no rows.");
            }
            long value = result.getLong(1);
            if (result.next()) {
                throw new SQLException("Challenge scalar query returned multiple rows.");
            }
            return value;
        }
    }

    static String queryString(Connection connection, String sql) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet result = statement.executeQuery()) {
            if (!result.next()) {
                throw new SQLException("Challenge query returned no rows.");
            }
            String value = result.getString(1);
            if (result.next()) {
                throw new SQLException("Challenge scalar query returned multiple rows.");
            }
            return value;
        }
    }

    static byte[] uuidBytes(UUID uuid) {
        return ByteBuffer.allocate(16)
                .putLong(uuid.getMostSignificantBits())
                .putLong(uuid.getLeastSignificantBits())
                .array();
    }

    static UUID uuid(byte[] bytes) throws SQLException {
        if (bytes == null || bytes.length != 16) {
            throw new SQLException("Stored Challenge UUID is not 16 bytes.");
        }
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        return new UUID(buffer.getLong(), buffer.getLong());
    }

    static void requireOne(int updated, String operation) throws SQLException {
        if (updated != 1) {
            throw new SQLException("Could not " + operation + ".");
        }
    }
}
