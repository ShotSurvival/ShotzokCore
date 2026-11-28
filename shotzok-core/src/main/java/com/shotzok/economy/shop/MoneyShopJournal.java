package com.shotzok.economy.shop;

import com.shotzok.core.AtomicConfigWriter;
import com.shotzok.economy.money.MoneyAmount;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Durable single outstanding purchase per player. Never deletes an unresolved intent. */
final class MoneyShopJournal implements MoneyShopPurchases.Journal {
    private final Path directory;

    MoneyShopJournal(Path directory) throws IOException {
        this.directory = directory;
        Files.createDirectories(directory);
        if (Files.isSymbolicLink(directory)) throw new IOException("Shop journal must not be a symlink.");
    }

    @Override
    public Map<UUID, Purchase> load() throws IOException {
        Map<UUID, Purchase> pending = new HashMap<>();
        try (var files = Files.newDirectoryStream(directory, "*.purchase")) {
            for (Path path : files) {
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > 4096) {
                    throw new IOException("Invalid shop purchase journal: " + path.getFileName());
                }
                Purchase purchase = decode(Files.readAllBytes(path));
                if (!path.getFileName().toString().equals(purchase.player() + ".purchase")) {
                    throw new IOException("Shop purchase owner does not match journal filename.");
                }
                if (purchase.stage() != Stage.DONE) pending.put(purchase.player(), purchase);
            }
        }
        return pending;
    }

    @Override
    public void save(Purchase purchase) throws IOException {
        AtomicConfigWriter.write(directory.resolve(purchase.player() + ".purchase"), encode(purchase));
    }

    static byte[] encode(Purchase purchase) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            out.writeInt(1);
            out.writeUTF(purchase.player().toString());
            out.writeUTF(purchase.operation().toString());
            out.writeUTF(purchase.material());
            out.writeInt(purchase.quantity());
            out.writeLong(purchase.total().cents());
            out.writeUTF(purchase.stage().name());
            out.writeUTF(purchase.beforeHash());
        }
        byte[] body = bytes.toByteArray();
        bytes.write(digest(body));
        return bytes.toByteArray();
    }

    static Purchase decode(byte[] data) throws IOException {
        if (data.length < 33 || data.length > 4096) throw new IOException("Invalid shop journal size.");
        byte[] body = Arrays.copyOf(data, data.length - 32);
        if (!MessageDigest.isEqual(digest(body), Arrays.copyOfRange(data, body.length, data.length))) {
            throw new IOException("Shop journal checksum mismatch.");
        }
        try (var in = new DataInputStream(new ByteArrayInputStream(body))) {
            if (in.readInt() != 1) throw new IOException("Unsupported shop journal version.");
            Purchase purchase = new Purchase(UUID.fromString(in.readUTF()), UUID.fromString(in.readUTF()),
                    in.readUTF(), in.readInt(), MoneyAmount.ofCents(in.readLong()),
                    Stage.valueOf(in.readUTF()), in.readUTF());
            if (in.available() != 0) throw new IOException("Trailing shop journal data.");
            return purchase;
        } catch (IllegalArgumentException exception) {
            throw new IOException("Invalid shop purchase journal.", exception);
        }
    }

    static byte[] digest(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    enum Stage { PENDING, PAID, INTENT, DONE }

    record Purchase(UUID player, UUID operation, String material, int quantity, MoneyAmount total,
                    Stage stage, String beforeHash) {
        Purchase {
            Objects.requireNonNull(player);
            Objects.requireNonNull(operation);
            Objects.requireNonNull(stage);
            Objects.requireNonNull(beforeHash);
            // Preserve orders accepted before a product's new-purchase limit was lowered.
            ShopQuantity.require(quantity);
            if (material == null || !material.matches("[A-Z][A-Z0-9_]{0,79}") || total == null || !total.isPositive()) {
                throw new IllegalArgumentException("Invalid shop purchase.");
            }
            if (!beforeHash.isEmpty() && !beforeHash.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("Invalid inventory proof.");
            }
            if (stage == Stage.INTENT && beforeHash.isEmpty()) {
                throw new IllegalArgumentException("Delivery intent requires inventory proof.");
            }
        }

        Purchase at(Stage value, String hash) {
            return new Purchase(player, operation, material, quantity, total, value, hash);
        }
    }
}
