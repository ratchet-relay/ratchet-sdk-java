package com.ratchetrelay.client.internal.protocol;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * {@code BATCH}, pushed by the server: subscription id (4), generation (4), flags (1: bit 0
 * REDELIVERED, for the first message), reserved (1), delivery count (2, of the first message), first
 * topic sequence (8), count (4, 1 to 4096), then count entries: topic sequence (8), commit time in
 * microseconds (8), flags (1: bit 0 REDELIVERED, bit 1 first and bit 2 last of its transaction),
 * reserved (1), record (zero deltas, headers read as {@link HeaderBlock} says). From {@code src/net/client_consume_frame.c}; the flags as
 * {@code src/server/server_deliver.c} sets them: each entry carries its own REDELIVERED (server
 * {@code 9fe9e03}), and the head's flag and delivery count follow the first entry.
 */
public final class BatchFrame {

    /** Flag: the message was sent before. */
    public static final int REDELIVERED = 1;

    /** Flag: the first message of its transaction. */
    public static final int TXN_FIRST = 2;

    /** Flag: the last message of its transaction. */
    public static final int TXN_LAST = 4;

    /** Most entries. */
    public static final int COUNT_MAX = 4096;

    private static final int FIXED = 24;
    private static final int ENTRY_FIXED = 18;

    /** One delivered message. */
    public static final class Entry {
        private final long sequence;
        private final long commitTimeMicros;
        private final int flags;
        private final long schemaVersion;
        private final byte[] id;
        private final Map<String, byte[]> headers;
        private final byte[] value;

        /** Makes one with no header. Tests use it to play a server. */
        public Entry(
                long sequence,
                long commitTimeMicros,
                int flags,
                long schemaVersion,
                byte[] id,
                byte[] value) {
            this(sequence, commitTimeMicros, flags, schemaVersion, id, HeaderMap.EMPTY, value);
        }

        /**
         * Makes one. Tests use it to play a server: {@code headers} are encoded in their iteration
         * order, unchecked.
         */
        public Entry(
                long sequence,
                long commitTimeMicros,
                int flags,
                long schemaVersion,
                byte[] id,
                Map<String, byte[]> headers,
                byte[] value) {
            this.sequence = sequence;
            this.commitTimeMicros = commitTimeMicros;
            this.flags = flags;
            this.schemaVersion = schemaVersion;
            this.id = id;
            this.headers = headers;
            this.value = value;
        }

        public long sequence() {
            return sequence;
        }

        public long commitTimeMicros() {
            return commitTimeMicros;
        }

        /** {@link #REDELIVERED}, {@link #TXN_FIRST} and {@link #TXN_LAST} bits of this message. */
        public int flags() {
            return flags;
        }

        /** The payload tag of the record. */
        public long schemaVersion() {
            return schemaVersion;
        }

        public byte[] id() {
            return id;
        }

        /**
         * The headers, in the order sent, looked up ignoring case; a repeated name keeps its first
         * value.
         */
        public Map<String, byte[]> headers() {
            return headers;
        }

        public byte[] value() {
            return value;
        }
    }

    private final long subscriptionId;
    private final long generation;
    private final int flags;
    private final int deliveryCount;
    private final List<Entry> entries;

    /** Makes a {@code BATCH}. Tests use it to play a server. */
    public BatchFrame(
            long subscriptionId,
            long generation,
            int flags,
            int deliveryCount,
            List<Entry> entries) {
        this.subscriptionId = subscriptionId;
        this.generation = generation;
        this.flags = flags;
        this.deliveryCount = deliveryCount;
        this.entries = entries;
    }

    /**
     * Decodes a {@code BATCH}.
     *
     * @param body the body
     * @return the batch
     * @throws com.ratchetrelay.client.exception.ConnectionException for a body the C decoder refuses
     */
    public static BatchFrame decode(byte[] body) {
        if (body.length < FIXED || body[9] != 0) {
            throw FrameCodec.corrupt(
                    "BATCH of " + body.length + " bytes or with a reserved byte set");
        }

        long count = LittleEndian.getUnsignedInt(body, 20);

        if (count == 0 || count > COUNT_MAX) {
            throw FrameCodec.corrupt("BATCH of " + count + " messages");
        }

        List<Entry> entries = new ArrayList<>((int) count);
        int p = FIXED;

        for (int i = 0; i < count; i++) {
            if (body.length - p < ENTRY_FIXED || body[p + 17] != 0) {
                throw FrameCodec.corrupt(
                        "BATCH ends inside entry " + (i + 1) + " or has a reserved byte set");
            }

            long seq = LittleEndian.getLong(body, p);
            long ts = LittleEndian.getLong(body, p + 8);
            int entryFlags = body[p + 16] & 0xFF;
            RecordReader r = RecordReader.read(body, p + ENTRY_FIXED, "BATCH");
            entries.add(
                    new Entry(seq, ts, entryFlags, r.payloadTag, r.id, r.headers, r.value(body)));
            p = r.end;
        }

        if (p != body.length) {
            throw FrameCodec.corrupt(
                    "BATCH with " + (body.length - p) + " bytes after its messages");
        }

        return new BatchFrame(
                LittleEndian.getUnsignedInt(body, 0),
                LittleEndian.getUnsignedInt(body, 4),
                body[8] & 0xFF,
                LittleEndian.getShort(body, 10),
                Collections.unmodifiableList(entries));
    }

    /** Encodes the {@code BATCH}: records with no key. Tests use it to play a server. */
    public byte[] encode() {
        int size = FIXED;

        for (Entry e : entries) {
            size += ENTRY_FIXED + RecordReader.size(e.headers, e.value);
        }

        byte[] out = new byte[size];
        LittleEndian.putInt(out, 0, (int) subscriptionId);
        LittleEndian.putInt(out, 4, (int) generation);
        out[8] = (byte) flags;
        LittleEndian.putShort(out, 10, deliveryCount);
        LittleEndian.putLong(out, 12, entries.get(0).sequence);
        LittleEndian.putInt(out, 20, entries.size());
        int p = FIXED;

        for (Entry e : entries) {
            LittleEndian.putLong(out, p, e.sequence);
            LittleEndian.putLong(out, p + 8, e.commitTimeMicros);
            out[p + 16] = (byte) e.flags;
            p += ENTRY_FIXED;
            p += RecordReader.write(out, p, e.schemaVersion, e.id, e.headers, e.value);
        }

        return out;
    }

    public long subscriptionId() {
        return subscriptionId;
    }

    public long generation() {
        return generation;
    }

    /** {@link #REDELIVERED} for the first message. */
    public int flags() {
        return flags;
    }

    /** The delivery count of the first message: 1, or 2 for one sent before. */
    public int deliveryCount() {
        return deliveryCount;
    }

    /** At least one, in sequence order. */
    public List<Entry> entries() {
        return entries;
    }

    /** The sequence of the last message: what a cumulative ack of the batch names. */
    public long lastSequence() {
        return entries.get(entries.size() - 1).sequence;
    }
}
