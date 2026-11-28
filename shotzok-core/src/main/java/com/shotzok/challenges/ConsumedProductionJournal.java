package com.shotzok.challenges;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.zip.CRC32C;

/**
 * Small, synchronous write-ahead journal for the automatic-farm production ledger.
 *
 * <p>Each frame is independently checksummed and contains the complete resulting
 * state for the affected production IDs. This keeps replay idempotent and makes a
 * two-ID merge one durable operation. A store transaction collapses all final
 * states for one inventory scan into one frame; {@link #append(Mutation)} then
 * performs exactly one durability barrier for that complete scan.</p>
 */
final class ConsumedProductionJournal {
    private static final int MAGIC = 0x53435057; // "SCPW"
    private static final int FORMAT_VERSION = 1;
    private static final int HEADER_BYTES = Integer.BYTES * 2;
    private static final int TRAILER_BYTES = Integer.BYTES;
    private static final int MAXIMUM_PAYLOAD_BYTES = 64 * 1024;
    private static final int MAXIMUM_STRING_BYTES = 8 * 1024;
    private static final int MAXIMUM_STATES_PER_MUTATION = 64;

    private final Path file;

    ConsumedProductionJournal(Path file) {
        this.file = file;
    }

    Replay replay(long checkpointSequence) throws IOException {
        if (!Files.exists(file)) {
            return new Replay(List.of(), Math.max(0L, checkpointSequence), 0, false);
        }

        List<Mutation> mutations = new ArrayList<>();
        long maximumSequence = Math.max(0L, checkpointSequence);
        long previousSequence = 0L;
        int recordsAfterCheckpoint = 0;
        boolean truncatedTail = false;

        try (FileChannel channel = FileChannel.open(
                file,
                StandardOpenOption.READ,
                StandardOpenOption.WRITE)) {
            while (true) {
                long frameStart = channel.position();
                ByteBuffer header = ByteBuffer.allocate(HEADER_BYTES);
                int headerBytes = readAvailable(channel, header);
                if (headerBytes == 0) {
                    break;
                }
                if (headerBytes < HEADER_BYTES) {
                    truncateTail(channel, frameStart);
                    truncatedTail = true;
                    break;
                }
                header.flip();
                int magic = header.getInt();
                int payloadLength = header.getInt();
                if (magic != MAGIC) {
                    throw new IOException("Invalid automatic-farm journal frame marker at byte " + frameStart);
                }
                if (payloadLength <= 0 || payloadLength > MAXIMUM_PAYLOAD_BYTES) {
                    throw new IOException(
                            "Invalid automatic-farm journal payload length "
                                    + payloadLength
                                    + " at byte "
                                    + frameStart);
                }

                ByteBuffer body = ByteBuffer.allocate(payloadLength + TRAILER_BYTES);
                int bodyBytes = readAvailable(channel, body);
                if (bodyBytes < payloadLength + TRAILER_BYTES) {
                    truncateTail(channel, frameStart);
                    truncatedTail = true;
                    break;
                }
                body.flip();
                byte[] payload = new byte[payloadLength];
                body.get(payload);
                int storedChecksum = body.getInt();
                if (checksum(payload) != storedChecksum) {
                    throw new IOException("Invalid automatic-farm journal checksum at byte " + frameStart);
                }

                Mutation mutation = decode(payload);
                if (mutation.sequence() <= previousSequence) {
                    throw new IOException(
                            "Non-increasing automatic-farm journal sequence "
                                    + mutation.sequence()
                                    + " at byte "
                                    + frameStart);
                }
                previousSequence = mutation.sequence();
                maximumSequence = Math.max(maximumSequence, mutation.sequence());
                if (mutation.sequence() > checkpointSequence) {
                    mutations.add(mutation);
                    recordsAfterCheckpoint++;
                }
            }
        }
        return new Replay(List.copyOf(mutations), maximumSequence, recordsAfterCheckpoint, truncatedTail);
    }

    void append(Mutation mutation) throws IOException {
        byte[] payload = encode(mutation);
        ByteBuffer frame = ByteBuffer.allocate(HEADER_BYTES + payload.length + TRAILER_BYTES);
        frame.putInt(MAGIC);
        frame.putInt(payload.length);
        frame.put(payload);
        frame.putInt(checksum(payload));
        frame.flip();

        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        long originalLength = Files.exists(file) ? Files.size(file) : 0L;
        try (FileChannel channel = FileChannel.open(
                file,
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
                StandardOpenOption.APPEND)) {
            while (frame.hasRemaining()) {
                channel.write(frame);
            }
            channel.force(true);
        } catch (IOException exception) {
            try {
                rollbackAppend(originalLength);
            } catch (IOException rollbackFailure) {
                exception.addSuppressed(rollbackFailure);
            }
            throw exception;
        }
    }

    void truncate() throws IOException {
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        try (FileChannel channel = FileChannel.open(
                file,
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING)) {
            channel.force(true);
        }
    }

    Path path() {
        return file;
    }

    private void rollbackAppend(long originalLength) throws IOException {
        if (!Files.exists(file)) {
            return;
        }
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
            channel.truncate(originalLength);
            channel.force(true);
        }
    }

    private static int readAvailable(FileChannel channel, ByteBuffer destination) throws IOException {
        int total = 0;
        while (destination.hasRemaining()) {
            int read = channel.read(destination);
            if (read < 0) {
                break;
            }
            if (read == 0) {
                continue;
            }
            total += read;
        }
        return total;
    }

    private static void truncateTail(FileChannel channel, long lastGoodOffset) throws IOException {
        channel.truncate(lastGoodOffset);
        channel.force(true);
    }

    private static int checksum(byte[] payload) {
        CRC32C checksum = new CRC32C();
        checksum.update(payload, 0, payload.length);
        return (int) checksum.getValue();
    }

    private static byte[] encode(Mutation mutation) throws IOException {
        if (mutation.sequence() <= 0L) {
            throw new IOException("Automatic-farm journal sequences must be positive");
        }
        if (mutation.states().isEmpty() || mutation.states().size() > MAXIMUM_STATES_PER_MUTATION) {
            throw new IOException("Invalid automatic-farm journal state count: " + mutation.states().size());
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(256);
        try (DataOutputStream output = new DataOutputStream(bytes)) {
            output.writeByte(FORMAT_VERSION);
            output.writeLong(mutation.sequence());
            writeString(output, mutation.batch());
            output.writeInt(mutation.states().size());
            for (ProductionState state : mutation.states()) {
                output.writeLong(state.productionId().getMostSignificantBits());
                output.writeLong(state.productionId().getLeastSignificantBits());
                int flags = 0;
                if (state.consumedExpiryMillis() != null) flags |= 1;
                if (state.merged() != null) flags |= 2;
                if (state.claimed() != null) flags |= 4;
                output.writeByte(flags);
                if (state.consumedExpiryMillis() != null) {
                    output.writeLong(state.consumedExpiryMillis());
                }
                if (state.merged() != null) {
                    writeString(output, state.merged().challengeId());
                    output.writeInt(state.merged().physicalQuantity());
                    output.writeInt(state.merged().creditQuantity());
                    output.writeLong(state.merged().expiresAtMillis());
                }
                if (state.claimed() != null) {
                    writeString(output, state.claimed().challengeId());
                    output.writeInt(state.claimed().totalPhysicalQuantity());
                    output.writeInt(state.claimed().totalCreditQuantity());
                    output.writeInt(state.claimed().claimedPhysicalQuantity());
                    output.writeInt(state.claimed().claimedCreditQuantity());
                    output.writeLong(state.claimed().expiresAtMillis());
                }
            }
        }
        byte[] payload = bytes.toByteArray();
        if (payload.length > MAXIMUM_PAYLOAD_BYTES) {
            throw new IOException("Automatic-farm journal mutation is too large: " + payload.length);
        }
        return payload;
    }

    private static Mutation decode(byte[] payload) throws IOException {
        try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(payload))) {
            int version = input.readUnsignedByte();
            if (version != FORMAT_VERSION) {
                throw new IOException("Unsupported automatic-farm journal version: " + version);
            }
            long sequence = input.readLong();
            if (sequence <= 0L) {
                throw new IOException("Invalid automatic-farm journal sequence: " + sequence);
            }
            String batch = readString(input);
            int stateCount = input.readInt();
            if (stateCount <= 0 || stateCount > MAXIMUM_STATES_PER_MUTATION) {
                throw new IOException("Invalid automatic-farm journal state count: " + stateCount);
            }
            List<ProductionState> states = new ArrayList<>(stateCount);
            for (int index = 0; index < stateCount; index++) {
                UUID productionId = new UUID(input.readLong(), input.readLong());
                int flags = input.readUnsignedByte();
                if ((flags & ~7) != 0) {
                    throw new IOException("Invalid automatic-farm journal state flags: " + flags);
                }
                Long consumedExpiry = (flags & 1) != 0 ? input.readLong() : null;
                MergedState merged = null;
                if ((flags & 2) != 0) {
                    merged = new MergedState(
                            readString(input),
                            input.readInt(),
                            input.readInt(),
                            input.readLong());
                }
                ClaimedState claimed = null;
                if ((flags & 4) != 0) {
                    claimed = new ClaimedState(
                            readString(input),
                            input.readInt(),
                            input.readInt(),
                            input.readInt(),
                            input.readInt(),
                            input.readLong());
                }
                states.add(new ProductionState(productionId, consumedExpiry, merged, claimed));
            }
            if (input.available() != 0) {
                throw new IOException("Trailing bytes in automatic-farm journal mutation");
            }
            return new Mutation(sequence, batch, List.copyOf(states));
        } catch (EOFException exception) {
            throw new IOException("Truncated automatic-farm journal payload", exception);
        }
    }

    private static void writeString(DataOutputStream output, String value) throws IOException {
        if (value == null) {
            throw new IOException("Automatic-farm journal strings cannot be null");
        }
        byte[] encoded = value.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (encoded.length > MAXIMUM_STRING_BYTES) {
            throw new IOException("Automatic-farm journal string is too large: " + encoded.length);
        }
        output.writeInt(encoded.length);
        output.write(encoded);
    }

    private static String readString(DataInputStream input) throws IOException {
        int length = input.readInt();
        if (length < 0 || length > MAXIMUM_STRING_BYTES) {
            throw new IOException("Invalid automatic-farm journal string length: " + length);
        }
        byte[] encoded = input.readNBytes(length);
        if (encoded.length != length) {
            throw new EOFException("Truncated automatic-farm journal string");
        }
        return new String(encoded, java.nio.charset.StandardCharsets.UTF_8);
    }

    record Replay(
            List<Mutation> mutations,
            long maximumSequence,
            int recordsAfterCheckpoint,
            boolean truncatedTail
    ) {
    }

    record Mutation(long sequence, String batch, List<ProductionState> states) {
    }

    record ProductionState(
            UUID productionId,
            Long consumedExpiryMillis,
            MergedState merged,
            ClaimedState claimed
    ) {
    }

    record MergedState(
            String challengeId,
            int physicalQuantity,
            int creditQuantity,
            long expiresAtMillis
    ) {
    }

    record ClaimedState(
            String challengeId,
            int totalPhysicalQuantity,
            int totalCreditQuantity,
            int claimedPhysicalQuantity,
            int claimedCreditQuantity,
            long expiresAtMillis
    ) {
    }
}
