package com.ratchetrelay.client.internal.protocol;

/**
 * Reads one record of a frame the server sends ({@code include/ratchet/format/record.h}, checked as
 * {@code rr_record_decode} does, with zero deltas as the client frames require): three deltas (4
 * each), payload tag (4), id (16), header block (count (2), then per header name length (2), name,
 * value length (2), value), key length (4), value length (4), key, value. The key and headers are
 * checked and skipped: the SDK does not expose them yet.
 */
final class RecordReader {

    static final int FIXED = 32;
    private static final int ID_OFFSET = 16;
    private static final int ID_BYTES = 16;
    // include/ratchet/format/hdrblock.h
    private static final int HEADER_NAME_MAX = 32;
    private static final int HEADER_VALUE_MAX = 512;
    private static final int HEADER_ENTRIES_MAX_BYTES = 5408;

    final long payloadTag;
    final byte[] id;

    /** Where the value starts in the body. */
    final int valueAt;

    final int valueLength;

    /** Where the record ends in the body. */
    final int end;

    private RecordReader(long payloadTag, byte[] id, int valueAt, int valueLength, int end) {
        this.payloadTag = payloadTag;
        this.id = id;
        this.valueAt = valueAt;
        this.valueLength = valueLength;
        this.end = end;
    }

    /**
     * Reads the record that starts at {@code at}.
     *
     * @param body  the frame body
     * @param at    where the record starts
     * @param frame the frame name, for messages
     * @return the record
     * @throws com.ratchetrelay.client.exception.ConnectionException for a record the C decoder refuses
     */
    static RecordReader read(byte[] body, int at, String frame) {
        if (body.length - at < FIXED + 2 + 8) {
            throw FrameCodec.corrupt(frame + " ends inside a record");
        }

        if (LittleEndian.getInt(body, at) != 0
                || LittleEndian.getInt(body, at + 4) != 0
                || LittleEndian.getInt(body, at + 8) != 0) {
            throw FrameCodec.corrupt(frame + " with a record delta");
        }

        long tag = LittleEndian.getUnsignedInt(body, at + 12);
        byte[] id = new byte[ID_BYTES];
        System.arraycopy(body, at + ID_OFFSET, id, 0, ID_BYTES);
        int p = skipHeaders(body, at + FIXED, frame);

        if (body.length - p < 8) {
            throw FrameCodec.corrupt(frame + " ends inside a record");
        }

        long keyLength = LittleEndian.getUnsignedInt(body, p);
        long valueLength = LittleEndian.getUnsignedInt(body, p + 4);
        p += 8;

        if (keyLength > Protocol.MESSAGE_HARD_MAX_BYTES
                || valueLength > Protocol.MESSAGE_HARD_MAX_BYTES
                || keyLength + valueLength > Protocol.MESSAGE_HARD_MAX_BYTES
                || body.length - p < keyLength + valueLength) {
            throw FrameCodec.corrupt(
                    frame
                            + " with a record key of "
                            + keyLength
                            + " and a value of "
                            + valueLength
                            + " bytes in "
                            + (body.length - p)
                            + " bytes");
        }

        int valueAt = p + (int) keyLength;
        return new RecordReader(tag, id, valueAt, (int) valueLength, valueAt + (int) valueLength);
    }

    /** A copy of the value. */
    byte[] value(byte[] body) {
        byte[] v = new byte[valueLength];
        System.arraycopy(body, valueAt, v, 0, valueLength);
        return v;
    }

    private static int skipHeaders(byte[] body, int at, String frame) {
        int count = LittleEndian.getShort(body, at);
        int p = at + 2;

        for (int i = 0; i < count; i++) {
            if (body.length - p < 2) {
                throw FrameCodec.corrupt(frame + " ends inside its headers");
            }

            int nameLength = LittleEndian.getShort(body, p);

            if (nameLength == 0
                    || nameLength > HEADER_NAME_MAX
                    || body.length - p - 2 < nameLength + 2) {
                throw FrameCodec.corrupt(frame + " with a header name of " + nameLength + " bytes");
            }

            p += 2 + nameLength;
            int valueLength = LittleEndian.getShort(body, p);

            if (valueLength > HEADER_VALUE_MAX || body.length - p - 2 < valueLength) {
                throw FrameCodec.corrupt(
                        frame + " with a header value of " + valueLength + " bytes");
            }

            p += 2 + valueLength;

            if (p - at - 2 > HEADER_ENTRIES_MAX_BYTES) {
                throw FrameCodec.corrupt(
                        frame
                                + " with more than "
                                + HEADER_ENTRIES_MAX_BYTES
                                + " bytes of headers");
            }
        }

        return p;
    }

    /**
     * Writes a record with no key and no header. Tests use it to play a server.
     *
     * @return the bytes it takes
     */
    static int write(byte[] out, int at, long payloadTag, byte[] id, byte[] value) {
        LittleEndian.putInt(out, at + 12, (int) payloadTag);
        System.arraycopy(id, 0, out, at + ID_OFFSET, ID_BYTES);
        int p = at + FIXED + 2;
        LittleEndian.putInt(out, p + 4, value.length);
        System.arraycopy(value, 0, out, p + 8, value.length);
        return FIXED + 2 + 8 + value.length;
    }

    /** The size {@link #write} takes. */
    static int size(byte[] value) {
        return FIXED + 2 + 8 + value.length;
    }
}
