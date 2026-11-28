package com.shotzok.economy.bank;

import com.shotzok.economy.auction.AuctionPurchaseRequest;
import com.shotzok.economy.money.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Frozen checkout payload. Its ordinary purchase operation is replayed after cash settlement. */
public record CashCheckout(UUID operation, UUID player, Kind kind, long priceCents,
                           String material, int quantity, UUID listing, int revision) {
    public enum Kind { SHOP, AUCTION }
    public CashCheckout {
        Objects.requireNonNull(operation); Objects.requireNonNull(player); Objects.requireNonNull(kind);
        Objects.requireNonNull(material); MoneyAmount.ofCents(priceCents);
        if (priceCents <= 0 || material.length() > 128 || quantity < 0 || revision < 0
                || kind == Kind.AUCTION && listing == null
                || kind == Kind.SHOP && (material.isBlank() || quantity < 1)) throw new IllegalArgumentException("Invalid checkout");
    }
    public UUID cashOperation() { return UUID.nameUUIDFromBytes(("cash-checkout:" + operation).getBytes(StandardCharsets.UTF_8)); }
    public MoneyTransactionRequest shopRequest() {
        if (kind != Kind.SHOP) throw new IllegalStateException();
        var amount = MoneyAmount.ofCents(priceCents);
        return new MoneyTransactionRequest(operation, MoneyOperationType.DEBIT_TO_SYSTEM, MoneyTransactionReason.MONEY_SHOP_PURCHASE,
                List.of(new LedgerPosting(new PlayerMoneyAccount(player), LedgerDirection.DEBIT, amount),
                        new LedgerPosting(MoneySystemAccount.MONEY_SHOP_SINK, LedgerDirection.CREDIT, amount)),
                MoneyMetadata.of(Map.of("module", "money-shop", "material", material, "quantity", "" + quantity)));
    }
    public AuctionPurchaseRequest auctionRequest() { return new AuctionPurchaseRequest(operation, listing, revision, player); }
    void write(DataOutputStream out) throws IOException {
        out.writeUTF(operation.toString()); out.writeUTF(player.toString()); out.writeUTF(kind.name());
        out.writeLong(priceCents); out.writeUTF(material); out.writeInt(quantity);
        out.writeUTF(listing == null ? "" : listing.toString()); out.writeInt(revision);
    }
    static CashCheckout read(DataInputStream in) throws IOException {
        UUID operation = UUID.fromString(in.readUTF()), player = UUID.fromString(in.readUTF());
        Kind kind = Kind.valueOf(in.readUTF()); long price = in.readLong(); String material = in.readUTF(); int quantity = in.readInt();
        String listing = in.readUTF(); return new CashCheckout(operation, player, kind, price, material, quantity,
                listing.isEmpty() ? null : UUID.fromString(listing), in.readInt());
    }
}
