package com.shotzok.economy.bank;

import com.shotzok.economy.money.MoneyAmount;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.UUID;

/** A bearer claim. Never put its authentication secret in logs, case text or webhooks. */
public record CashToken(UUID serial, long denominationCents, int bills, String authentication) {
    public CashToken {
        if (serial == null || denominationCents <= 0 || bills < 1 || bills > 64
                || authentication == null || !authentication.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Invalid cash token");
        }
        MoneyAmount.ofCents(Math.multiplyExact(denominationCents, bills));
    }
    public static CashToken issue(long denominationCents, int bills) {
        byte[] secret = new byte[32];
        new SecureRandom().nextBytes(secret);
        return new CashToken(UUID.randomUUID(), denominationCents, bills, HexFormat.of().formatHex(secret));
    }
    public long valueCents() { return Math.multiplyExact(denominationCents, bills); }
    public byte[] authenticationHash() { return sha256(authentication.getBytes(StandardCharsets.US_ASCII)); }
    public static byte[] sha256(byte[] bytes) {
        try { return MessageDigest.getInstance("SHA-256").digest(bytes); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
    @Override public String toString() { return "CashToken[serial=" + serial + ", bills=" + bills + "]"; }
}
