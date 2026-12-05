package com.ratchetrelay.client.internal.protocol;

/**
 * {@code SAMPLE}: request id (4), flags (2, zero), name length (2), byte budget (4, 0 for the server
 * default), topic name. And its reply {@code SAMPLE_OK}: request id (4), count (1: 0 or 1), flags (1:
 * bit 0 VALUE_OMITTED), reserved (2); with a count of 1: topic sequence (8), commit time in
 * microseconds (8), value size (4), then one record ({@code include/ratchet/format/record.h}, zero
 * deltas): three deltas (4 each), payload tag (4, the schema version), id (16), header block, key
 * length (4), value length (4), key, value. With VALUE_OMITTED the value is empty and the value size
 * is the real size. From {@code src/net/client_sample_frame.c}. The key and headers are skipped.
 */
public final class Sample {

    private static final int FIXED = 12;
    private static final int OK_FIXED = 8;
    private static final int ENTRY_FIXED = 20;
    private static final int RECORD_FIXED = 32;
    private static final int ID_OFFSET = 16;
    private static final int ID_BYTES = 16;
    private static final int VALUE_OMITTED = 1;
    // include/ratchet/format/hdrblock.h
    private static final int HEADER_NAME_MAX = 32;
    private static final int HEADER_VALUE_MAX = 512;
    private static final int HEADER_ENTRIES_MAX_BYTES = 5408;
    private static final byte[] NONE = new byte[0];

    private final int requestId;
    private final boolean found;
    private final boolean valueOmitted;
    private final long sequence;
    private final long commitTimeMicros;
    private final long valueSize;
    private final long schemaVersion;
    private final byte[] id;
    private final byte[] value;

    /** Makes a {@code SAMPLE_OK}. Tests use it to play a server; {@code id} null for no message. */
    public Sample(int requestId, boolean valueOmitted, long sequence, long commitTimeMicros, long valueSize,
                  long schemaVersion, byte[] id, byte[] value) {
        this.requestId = requestId;
        this.found = id != null;
        this.valueOmitted = valueOmitted;
        this.sequence = sequence;
        this.commitTimeMicros = commitTimeMicros;
        this.valueSize = valueSize;
        this.schemaVersion = schemaVersion;
        this.id = id;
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
        if (body.length < OK_FIXED || (body[4] & 0xFF) > 1 || LittleEndian.getShort(body, 6) != 0
            || (body[5] & ~VALUE_OMITTED) != 0 || (body[4] == 0 && body[5] != 0)) {
            throw FrameCodec.corrupt("SAMPLE_OK of " + body.length + " bytes, count " + (body.length > 4 ? body[4] : -1)
                + ", or with unknown flags or reserved bytes set");
        }
        int requestId = LittleEndian.getInt(body, 0);
        if (body[4] == 0) {
            if (body.length != OK_FIXED) {
                throw FrameCodec.corrupt("SAMPLE_OK with no message and " + body.length + " bytes");
            }
            return new Sample(requestId, false, 0, 0, 0, 0, null, null);
        }
        boolean omitted = (body[5] & VALUE_OMITTED) != 0;
        int e = OK_FIXED;
        int r = e + ENTRY_FIXED;
        if (body.length < r + RECORD_FIXED + 2 + 8) {
            throw FrameCodec.corrupt("SAMPLE_OK of " + body.length + " bytes");
        }
        long sequence = LittleEndian.getLong(body, e);
        long commitTime = LittleEndian.getLong(body, e + 8);
        long valueSize = LittleEndian.getUnsignedInt(body, e + 16);
        if (LittleEndian.getInt(body, r) != 0 || LittleEndian.getInt(body, r + 4) != 0
            || LittleEndian.getInt(body, r + 8) != 0) {
            throw FrameCodec.corrupt("SAMPLE_OK with a record delta");
        }
        long schemaVersion = LittleEndian.getUnsignedInt(body, r + 12);
        byte[] id = new byte[ID_BYTES];
        System.arraycopy(body, r + ID_OFFSET, id, 0, ID_BYTES);
        int p = skipHeaders(body, r + RECORD_FIXED);
        if (body.length - p < 8) {
            throw FrameCodec.corrupt("SAMPLE_OK ends inside its record");
        }
        long keyLength = LittleEndian.getUnsignedInt(body, p);
        long valueLength = LittleEndian.getUnsignedInt(body, p + 4);
        p += 8;
        if (keyLength > Protocol.MESSAGE_HARD_MAX_BYTES || valueLength > Protocol.MESSAGE_HARD_MAX_BYTES
            || keyLength + valueLength > Protocol.MESSAGE_HARD_MAX_BYTES
            || body.length - p != keyLength + valueLength) {
            throw FrameCodec.corrupt("SAMPLE_OK of " + body.length + " bytes with a key of " + keyLength
                + " and a value of " + valueLength + " bytes");
        }
        if (omitted ? valueLength != 0 : valueSize != valueLength) {
            throw FrameCodec.corrupt("SAMPLE_OK with a value of " + valueLength + " bytes, value size " + valueSize
                + (omitted ? " and VALUE_OMITTED" : ""));
        }
        byte[] value = NONE;
        if (valueLength > 0) {
            value = new byte[(int) valueLength];
            System.arraycopy(body, p + (int) keyLength, value, 0, value.length);
        }
        return new Sample(requestId, omitted, sequence, commitTime, valueSize, schemaVersion, id, value);
    }

    /** Where the record goes on after its header block, checked as {@code rr_hdrblock_parse} does. */
    private static int skipHeaders(byte[] body, int at) {
        int count = LittleEndian.getShort(body, at);
        int p = at + 2;
        for (int i = 0; i < count; i++) {
            if (body.length - p < 2) {
                throw FrameCodec.corrupt("SAMPLE_OK ends inside its headers");
            }
            int nameLength = LittleEndian.getShort(body, p);
            if (nameLength == 0 || nameLength > HEADER_NAME_MAX || body.length - p - 2 < nameLength + 2) {
                throw FrameCodec.corrupt("SAMPLE_OK with a header name of " + nameLength + " bytes");
            }
            p += 2 + nameLength;
            int valueLength = LittleEndian.getShort(body, p);
            if (valueLength > HEADER_VALUE_MAX || body.length - p - 2 < valueLength) {
                throw FrameCodec.corrupt("SAMPLE_OK with a header value of " + valueLength + " bytes");
            }
            p += 2 + valueLength;
            if (p - at - 2 > HEADER_ENTRIES_MAX_BYTES) {
                throw FrameCodec.corrupt("SAMPLE_OK with more than " + HEADER_ENTRIES_MAX_BYTES + " bytes of headers");
            }
        }
        return p;
    }

    /** Encodes the {@code SAMPLE_OK}: no key and no header. Tests use it to play a server. */
    public byte[] encode() {
        if (!found) {
            byte[] out = new byte[OK_FIXED];
            LittleEndian.putInt(out, 0, requestId);
            return out;
        }
        int r = OK_FIXED + ENTRY_FIXED;
        byte[] out = new byte[r + RECORD_FIXED + 2 + 8 + value.length];
        LittleEndian.putInt(out, 0, requestId);
        out[4] = 1;
        out[5] = (byte) (valueOmitted ? VALUE_OMITTED : 0);
        LittleEndian.putLong(out, OK_FIXED, sequence);
        LittleEndian.putLong(out, OK_FIXED + 8, commitTimeMicros);
        LittleEndian.putInt(out, OK_FIXED + 16, (int) valueSize);
        LittleEndian.putInt(out, r + 12, (int) schemaVersion);
        System.arraycopy(id, 0, out, r + ID_OFFSET, ID_BYTES);
        int p = r + RECORD_FIXED + 2;
        LittleEndian.putInt(out, p + 4, value.length);
        System.arraycopy(value, 0, out, p + 8, value.length);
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

    /** The value, empty when omitted; null for no message. */
    public byte[] value() {
        return value;
    }
}
