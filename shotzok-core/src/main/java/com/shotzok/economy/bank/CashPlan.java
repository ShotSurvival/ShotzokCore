package com.shotzok.economy.bank;

import java.io.*;
import java.util.*;

/** Immutable inventory exchange and retry identity, persisted before player items change. */
public record CashPlan(UUID operation, UUID player, Kind kind, List<CashToken> inputs,
                       List<CashToken> outputs, byte[] before, byte[] after, CashCheckout checkout) {
    // REBUNDLE remains readable for pending journals created before its player controls were retired.
    public enum Kind { WITHDRAW, DEPOSIT, REBUNDLE, REISSUE, CHECKOUT }
    public CashPlan(UUID operation, UUID player, Kind kind, List<CashToken> inputs, List<CashToken> outputs, byte[] before, byte[] after) {
        this(operation, player, kind, inputs, outputs, before, after, null);
    }
    private static final int MAX_BYTES = 4_194_304;
    public CashPlan {
        Objects.requireNonNull(operation); Objects.requireNonNull(player); Objects.requireNonNull(kind);
        inputs = List.copyOf(inputs); outputs = List.copyOf(outputs);
        if (inputs.size() > 2304 || outputs.size() > 2304 || before == null || after == null
                || before.length == 0 || after.length == 0 || before.length > MAX_BYTES || after.length > MAX_BYTES) {
            throw new IllegalArgumentException("Invalid cash inventory plan");
        }
        if ((long) before.length + after.length + (inputs.size() + outputs.size()) * 128L + 4096 > 8_421_376)
            throw new IllegalArgumentException("Cash plan exceeds durable storage limit");
        Set<UUID> serials = new HashSet<>();
        for (CashToken token : inputs) if (!serials.add(token.serial())) throw new IllegalArgumentException("Duplicate input serial");
        for (CashToken token : outputs) if (!serials.add(token.serial())) throw new IllegalArgumentException("Duplicate output serial");
        long in = total(inputs), out = total(outputs);
        com.shotzok.economy.money.MoneyAmount.ofCents(Math.max(in, out));
        if (kind == Kind.WITHDRAW && (in != 0 || out <= 0)
                || (kind == Kind.DEPOSIT || kind == Kind.REISSUE || kind == Kind.CHECKOUT) && (in <= 0 || out != 0)
                || kind == Kind.REBUNDLE && (in <= 0 || in != out)) throw new IllegalArgumentException("Unbalanced cash plan");
        if ((kind == Kind.CHECKOUT) != (checkout != null) || checkout != null
                && (!operation.equals(checkout.cashOperation()) || !player.equals(checkout.player()))) throw new IllegalArgumentException("Checkout identity mismatch");
        before = before.clone(); after = after.clone();
    }
    @Override public byte[] before() { return before.clone(); }
    @Override public byte[] after() { return after.clone(); }
    public long valueCents() { return total(kind == Kind.WITHDRAW ? outputs : inputs); }
    public byte[] hash() { return CashToken.sha256(encode()); }
    public byte[] encode() {
        try {
            var bytes = new ByteArrayOutputStream(); var out = new DataOutputStream(bytes);
            out.writeInt(2); out.writeUTF(operation.toString()); out.writeUTF(player.toString()); out.writeUTF(kind.name());
            writeTokens(out, inputs); writeTokens(out, outputs);
            out.writeInt(before.length); out.write(before); out.writeInt(after.length); out.write(after);
            out.writeBoolean(checkout != null); if (checkout != null) checkout.write(out);
            return bytes.toByteArray();
        } catch (IOException impossible) { throw new UncheckedIOException(impossible); }
    }
    public static CashPlan decode(byte[] bytes) throws IOException {
        if (bytes.length > MAX_BYTES * 2 + 600_000) throw new IOException("Oversized cash plan");
        try (var in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            if (in.readInt() != 2) throw new IOException("Unknown cash format");
            UUID op = UUID.fromString(in.readUTF()), player = UUID.fromString(in.readUTF());
            Kind kind = Kind.valueOf(in.readUTF());
            var inputs = readTokens(in); var outputs = readTokens(in);
            var before = readBytes(in); var after = readBytes(in);
            var checkout = in.readBoolean() ? CashCheckout.read(in) : null;
            if (in.available() != 0) throw new IOException("Trailing cash plan data");
            return new CashPlan(op, player, kind, inputs, outputs, before, after, checkout);
        } catch (RuntimeException exception) { throw new IOException("Invalid cash plan", exception); }
    }
    private static void writeTokens(DataOutputStream out, List<CashToken> tokens) throws IOException {
        out.writeInt(tokens.size());
        for (var token : tokens) {
            out.writeUTF(token.serial().toString()); out.writeLong(token.denominationCents());
            out.writeInt(token.bills()); out.writeUTF(token.authentication());
        }
    }
    private static List<CashToken> readTokens(DataInputStream in) throws IOException {
        int count = in.readInt(); if (count < 0 || count > 2304) throw new IOException("Invalid token count");
        List<CashToken> result = new ArrayList<>();
        for (int i = 0; i < count; i++) result.add(new CashToken(UUID.fromString(in.readUTF()), in.readLong(), in.readInt(), in.readUTF()));
        return List.copyOf(result);
    }
    private static byte[] readBytes(DataInputStream in) throws IOException {
        int length = in.readInt(); if (length < 1 || length > MAX_BYTES) throw new IOException("Invalid inventory size");
        byte[] bytes = in.readNBytes(length); if (bytes.length != length) throw new EOFException(); return bytes;
    }
    private static long total(List<CashToken> tokens) {
        long result = 0; for (var token : tokens) result = Math.addExact(result, token.valueCents()); return result;
    }
    @Override public String toString() { return "CashPlan[operation=" + operation + ", kind=" + kind + "]"; }
}
