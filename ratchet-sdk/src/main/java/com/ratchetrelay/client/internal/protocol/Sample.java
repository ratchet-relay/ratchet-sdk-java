package com.ratchetrelay.client.internal.protocol;

import java.util.Map;

/**
 * {@code SAMPLE}: request id (4), flags (2, zero), name length (2), byte budget (4, 0 for the server
 * default), topic name. And its reply {@code SAMPLE_OK}: request id (4), count (1: 0 or 1), flags (1:
 * bit 0 VALUE_OMITTED), reserved (2); with a count of 1: topic sequence (8), commit time in
 * microseconds (8), value size (4), then one record ({@code include/ratchet/format/record.h}, zero
 * deltas): three deltas (4 each), payload tag (4, the schema version), id (16), header block, key
 * length (4), value length (4), key, value. With VALUE_OMITTED the value is empty and the value size
 * is the real size; the headers are sent also then. From {@code src/net/client_sample_frame.c}. The
 * key is skipped.
 */
public final class Sample {

    private static final int FIXED = 12;
    private static final int OK_FIXED = 8;
    private static final int ENTRY_FIXED = 20;
    private static final int VALUE_OMITTED = 1;
    private static final byte[] NONE = new byte[0];

    private final int requestId;
    private final boolean found;
    private final boolean valueOmitted;
    private final long sequence;
    private final long commitTimeMicros;
    private final long valueSize;
    private final long schemaVersion;
    private final byte[] id;
    private final Map<String, byte[]> headers;
    private final byte[] value;

    /**
     * Makes a {@code SAMPLE_OK} with no header. Tests use it to play a server; {@code id} null for
     * no message.
     */
    public Sample(
            int requestId,
            boolean valueOmitted,
            long sequence,
            long commitTimeMicros,
            long valueSize,
            long schemaVersion,
            byte[] id,
            byte[] value) {
        this(
                requestId,
                valueOmitted,
                sequence,
                commitTimeMicros,
                valueSize,
                schemaVersion,
                id,
                HeaderMap.EMPTY,
                value);
    }

    /**
     * Makes a {@code SAMPLE_OK}. Tests use it to play a server; {@code id} null for no message;
     * {@code headers} are encoded in their iteration order, unchecked.
     */
    public Sample(
            int requestId,
            boolean valueOmitted,
            long sequence,
            long commitTimeMicros,
            long valueSize,
            long schemaVersion,
            byte[] id,
            Map<String, byte[]> headers,
            byte[] value) {
        this.requestId = requestId;
        this.found = id != null;
        this.valueOmitted = valueOmitted;
        this.sequence = sequence;
        this.commitTimeMicros = commitTimeMicros;
        this.valueSize = valueSize;
        this.schemaVersion = schemaVersion;
        this.id = id;
        this.headers = headers;
        this.value = value;
    }

    /**
     * Encodes a {@code SAMPLE}.
     *
     * @param requestId   the request id
     * @param name        a name that passed {@link Names#topicName(String, String)}
     * @param budgetBytes the most value bytes to send, 0 for the server default
     * @return the body
     */
    public static byte[] encodeRequest(int requestId, String name, int budgetBytes) {
        byte[] n = Names.bytes(name);
        byte[] out = new byte[FIXED + n.length];
        LittleEndian.putInt(out, 0, requestId);
        LittleEndian.putShort(out, 6, n.length);
        LittleEndian.putInt(out, 8, budgetBytes);
        System.arraycopy(n, 0, out, FIXED, n.length);
        return out;
    }

    /**
     * Decodes a {@code SAMPLE_OK}.
     *
     * @param body the body
     * @return the reply
     * @throws com.ratchetrelay.client.exception.ConnectionException for a body the C decoder refuses
     */
    public static Sample decode(byte[] body) {
        if (body.length < OK_FIXED
                || (body[4] & 0xFF) > 1
                || LittleEndian.getShort(body, 6) != 0
                || (body[5] & ~VALUE_OMITTED) != 0
                || (body[4] == 0 && body[5] != 0)) {
            throw FrameCodec.corrupt(
                    "SAMPLE_OK of "
                            + body.length
                            + " bytes, count "
                            + (body.length > 4 ? body[4] : -1)
                            + ", or with unknown flags or reserved bytes set");
        }

        int requestId = LittleEndian.getInt(body, 0);

        if (body[4] == 0) {
            if (body.length != OK_FIXED) {
                throw FrameCodec.corrupt("SAMPLE_OK with no message and " + body.length + " bytes");
            }

            return new Sample(requestId, false, 0, 0, 0, 0, null, HeaderMap.EMPTY, null);
        }

        boolean omitted = (body[5] & VALUE_OMITTED) != 0;
        int e = OK_FIXED;

        if (body.length < e + ENTRY_FIXED) {
            throw FrameCodec.corrupt("SAMPLE_OK of " + body.length + " bytes");
        }

        long sequence = LittleEndian.getLong(body, e);
        long commitTime = LittleEndian.getLong(body, e + 8);
        long valueSize = LittleEndian.getUnsignedInt(body, e + 16);
        RecordReader r = RecordReader.read(body, e + ENTRY_FIXED, "SAMPLE_OK");

        if (r.end != body.length) {
            throw FrameCodec.corrupt(
                    "SAMPLE_OK with " + (body.length - r.end) + " bytes after its record");
        }

        if (omitted ? r.valueLength != 0 : valueSize != r.valueLength) {
            throw FrameCodec.corrupt(
                    "SAMPLE_OK with a value of "
                            + r.valueLength
                            + " bytes, value size "
                            + valueSize
                            + (omitted ? " and VALUE_OMITTED" : ""));
        }

        return new Sample(
                requestId,
                omitted,
                sequence,
                commitTime,
                valueSize,
                r.payloadTag,
                r.id,
                r.headers,
                r.valueLength == 0 ? NONE : r.value(body));
    }

    /** Encodes the {@code SAMPLE_OK}: no key. Tests use it to play a server. */
    public byte[] encode() {
        if (!found) {
            byte[] out = new byte[OK_FIXED];
            LittleEndian.putInt(out, 0, requestId);
            return out;
        }

        int r = OK_FIXED + ENTRY_FIXED;
        byte[] out = new byte[r + RecordReader.size(headers, value)];
        LittleEndian.putInt(out, 0, requestId);
        out[4] = 1;
        out[5] = (byte) (valueOmitted ? VALUE_OMITTED : 0);
        LittleEndian.putLong(out, OK_FIXED, sequence);
        LittleEndian.putLong(out, OK_FIXED + 8, commitTimeMicros);
        LittleEndian.putInt(out, OK_FIXED + 16, (int) valueSize);
        RecordReader.write(out, r, schemaVersion, id, headers, value);
        return out;
    }

    public int requestId() {
        return requestId;
    }

    /** False for a topic with no message. */
    public boolean found() {
        return found;
    }

    public boolean valueOmitted() {
        return valueOmitted;
    }

    public long sequence() {
        return sequence;
    }

    public long commitTimeMicros() {
        return commitTimeMicros;
    }

    /** The real size of the value, also when it is omitted. */
    public long valueSize() {
        return valueSize;
    }

    /** The payload tag of the record: the schema version, 0 for none. */
    public long schemaVersion() {
        return schemaVersion;
    }

    /** The 16 id bytes, or null for no message. */
    public byte[] id() {
        return id;
    }

    /**
     * The headers, in the order sent, looked up ignoring case; a repeated name keeps its first value.
     * Empty for no message.
     */
    public Map<String, byte[]> headers() {
        return headers;
    }

    /** The value, empty when omitted; null for no message. */
    public byte[] value() {
        return value;
    }

    /**
     * Reads a {@code SAMPLE} back, without checks. Tests use it to play a server.
     *
     * @param body the body
     * @return the request
     */
    public static Request decodeRequest(byte[] body) {
        return new Request(
                LittleEndian.getInt(body, 0),
                Names.text(body, FIXED, LittleEndian.getShort(body, 6)),
                LittleEndian.getInt(body, 8));
    }

    /** A {@code SAMPLE} as a server reads it. */
    public static final class Request {
        private final int requestId;
        private final String name;
        private final int budgetBytes;

        Request(int requestId, String name, int budgetBytes) {
            this.requestId = requestId;
            this.name = name;
            this.budgetBytes = budgetBytes;
        }

        public int requestId() {
            return requestId;
        }

        public String name() {
            return name;
        }

        /** 0 for the server default. */
        public int budgetBytes() {
            return budgetBytes;
        }
    }
}
