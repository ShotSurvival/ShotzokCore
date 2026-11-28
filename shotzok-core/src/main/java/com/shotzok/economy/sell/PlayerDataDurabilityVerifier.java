package com.shotzok.economy.sell;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Acknowledges that an exact sell recovery marker reached the primary
 * playerdata file. Bukkit's {@code Player#saveData()} is deliberately not an
 * acknowledgement: Purpur logs and swallows storage failures.
 */
public interface PlayerDataDurabilityVerifier {
    CompletableFuture<Result> verify(UUID playerId, Marker marker);

    ShutdownResult shutdown(int timeoutMillis);

    record Marker(
            UUID saleId,
            String phase,
            byte[] manifestSha256,
            String identityKey,
            String phaseKey,
            String manifestKey
    ) {
        public Marker(UUID saleId, String phase, byte[] manifestSha256) {
            this(
                    saleId,
                    phase,
                    manifestSha256,
                    PlayerDataFileDurabilityVerifier.SALE_KEY,
                    PlayerDataFileDurabilityVerifier.PHASE_KEY,
                    PlayerDataFileDurabilityVerifier.MANIFEST_KEY);
        }

        public Marker {
            Objects.requireNonNull(saleId, "saleId");
            Objects.requireNonNull(phase, "phase");
            Objects.requireNonNull(manifestSha256, "manifestSha256");
            if (!phase.equals("PLACEHOLDERS")
                    && !phase.equals("NATIVE_OPEN")
                    && !phase.equals("ESCROWED")
                    && !phase.equals("RETURNED")
                    && !phase.equals("AUCTION_ESCROWED")
                    && !phase.equals("AUCTION_RETAINED")
                    && !phase.equals("AUCTION_DELIVERED")
                    && !phase.equals("AUCTION_RECLAIMED")
                    && !phase.equals("MONEY_SHOP_DELIVERED")
                    && !phase.equals("CASH_TRANSFERRED")
                    && !phase.equals("EVENT_RESTORED")) {
                throw new IllegalArgumentException("Unknown playerdata recovery phase.");
            }
            if (manifestSha256.length != 32) {
                throw new IllegalArgumentException(
                        "Sell playerdata manifest must be SHA-256.");
            }
            if (!validKey(identityKey) || !validKey(phaseKey) || !validKey(manifestKey)
                    || identityKey.equals(phaseKey)
                    || identityKey.equals(manifestKey)
                    || phaseKey.equals(manifestKey)) {
                throw new IllegalArgumentException("Invalid playerdata recovery marker keys.");
            }
            manifestSha256 = manifestSha256.clone();
        }

        @Override
        public byte[] manifestSha256() {
            return manifestSha256.clone();
        }

        private static boolean validKey(String key) {
            return key != null
                    && key.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")
                    && key.length() <= 128;
        }
    }

    record Result(Status status, String failureCode) {
        public Result {
            Objects.requireNonNull(status, "status");
            failureCode = failureCode == null ? "" : failureCode;
        }

        public boolean verified() {
            return status == Status.VERIFIED;
        }
    }

    enum Status {
        VERIFIED,
        NOT_DURABLE,
        UNAVAILABLE
    }

    record ShutdownResult(boolean clean, int abandonedTasks) {
        public ShutdownResult {
            if (abandonedTasks < 0) {
                throw new IllegalArgumentException("abandonedTasks");
            }
        }
    }
}
