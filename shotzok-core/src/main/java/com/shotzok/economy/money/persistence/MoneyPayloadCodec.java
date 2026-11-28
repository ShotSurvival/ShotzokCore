package com.shotzok.economy.money.persistence;

import com.shotzok.economy.money.LedgerPosting;
import com.shotzok.economy.money.MoneyTransactionRequest;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

final class MoneyPayloadCodec {
    private static final int MAGIC = 0x534D4E59;
    private static final int VERSION = 1;

    CanonicalMoneyRequest canonicalize(MoneyTransactionRequest request) {
        List<LedgerPosting> postings = request.postings().stream()
                .sorted(Comparator.comparing(posting -> posting.account().stableKey()))
                .toList();
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream output = new DataOutputStream(bytes)) {
                output.writeInt(MAGIC);
                output.writeInt(VERSION);
                output.writeLong(request.transactionId().getMostSignificantBits());
                output.writeLong(request.transactionId().getLeastSignificantBits());
                writeString(output, request.operationType().name());
                writeString(output, request.reason().name());
                output.writeInt(postings.size());
                for (LedgerPosting posting : postings) {
                    writeString(output, posting.account().stableKey());
                    writeString(output, posting.direction().name());
                    output.writeLong(posting.amount().cents());
                }
                output.writeInt(request.metadata().asMap().size());
                for (Map.Entry<String, String> entry : request.metadata().asMap().entrySet()) {
                    writeString(output, entry.getKey());
                    writeString(output, entry.getValue());
                }
            }
            byte[] canonical = bytes.toByteArray();
            return new CanonicalMoneyRequest(postings, canonical, hash(canonical));
        } catch (IOException exception) {
            throw new IllegalStateException("Could not canonicalize Money payload.", exception);
        }
    }

    private void writeString(DataOutputStream output, String value) throws IOException {
        byte[] encoded = value.getBytes(StandardCharsets.UTF_8);
        output.writeInt(encoded.length);
        output.write(encoded);
    }

    byte[] hash(byte[] input) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(input);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is not available.", exception);
        }
    }

    record CanonicalMoneyRequest(
            List<LedgerPosting> postings,
            byte[] payload,
            byte[] hash
    ) {
        CanonicalMoneyRequest {
            postings = List.copyOf(postings);
            payload = Arrays.copyOf(payload, payload.length);
            hash = Arrays.copyOf(hash, hash.length);
        }

        @Override
        public byte[] payload() {
            return Arrays.copyOf(payload, payload.length);
        }

        @Override
        public byte[] hash() {
            return Arrays.copyOf(hash, hash.length);
        }
    }
}
