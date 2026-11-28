package com.shotzok.economy.money.persistence;

import com.shotzok.economy.sell.SellPreparedItem;
import java.nio.ByteBuffer;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

final class MoneySql {
    private MoneySql() {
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
                throw new SQLException("Query returned no rows.");
            }
            return result.getInt(1);
        }
    }

    static String queryString(Connection connection, String sql) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet result = statement.executeQuery()) {
            if (!result.next()) {
                throw new SQLException("Query returned no rows.");
            }
            return result.getString(1);
        }
    }

    static byte[] uuidBytes(UUID uuid) {
        return ByteBuffer.allocate(16)
                .putLong(uuid.getMostSignificantBits())
                .putLong(uuid.getLeastSignificantBits())
                .array();
    }

    static int sellSourceSlot(ResultSet result) throws SQLException {
        int slot = result.getInt("source_slot");
        return result.wasNull() ? SellPreparedItem.NO_PLAYER_SOURCE_SLOT : slot;
    }

    static UUID uuid(byte[] bytes) throws SQLException {
        if (bytes == null || bytes.length != 16) {
            throw new SQLException("Stored UUID is not 16 bytes.");
        }
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        return new UUID(buffer.getLong(), buffer.getLong());
    }
}
