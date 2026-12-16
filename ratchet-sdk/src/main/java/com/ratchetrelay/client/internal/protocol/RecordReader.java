package com.ratchetrelay.client.internal.protocol;

import java.util.Map;

/**
 * Reads one record of a frame the server sends ({@code include/ratchet/format/record.h}, checked as
 * {@code rr_record_decode} does, with zero deltas as the client frames require): three deltas (4
 * each), payload tag (4), id (16), header block (count (2), then per header name length (2), name,
 * value length (2), value), key length (4), value length (4), key, value. The key is checked and
 * skipped: the SDK does not expose it. The headers are checked as {@code rr_hdrblock_parse} does
 * ({@link HeaderBlock}).
 */
final class RecordReader {

    static final int FIXED = 32;
    private static final int ID_OFFSET = 16;
    private static final int ID_BYTES = 16;

    final long payloadTag;
    final byte[] id;

    /** The headers, in the order sent; a repeated name keeps its first value. */
    final HeaderMap headers;

    /** Where the value starts in the body. */
    final int valueAt;

    final int valueLength;

    /** Where the record ends in the body. */
    final int end;

    private RecordReader(
            long payloadTag, byte[] id, HeaderMap headers, int valueAt, int valueLength, int end) {
        this.payloadTag = payloadTag;
        this.id = id;
        this.headers = headers;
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
        int p = HeaderBlock.end(body, at + FIXED, frame);
        HeaderMap headers = HeaderBlock.read(body, at + FIXED);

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
        return new RecordReader(
                tag, id, headers, valueAt, (int) valueLength, valueAt + (int) valueLength);
    }

    /** A copy of the value. */
    byte[] value(byte[] body) {
        byte[] v = new byte[valueLength];
        System.arraycopy(body, valueAt, v, 0, valueLength);
        return v;
    }

    /**
     * Writes a record with no key. Tests use it to play a server.
     *
     * @return the bytes it takes
     */
    static int write(
            byte[] out,
            int at,
            long payloadTag,
            byte[] id,
            Map<String, byte[]> headers,
            byte[] value) {
        LittleEndian.putInt(out, at + 12, (int) payloadTag);
        System.arraycopy(id, 0, out, at + ID_OFFSET, ID_BYTES);
        int p = HeaderBlock.write(out, at + FIXED, headers);
        LittleEndian.putInt(out, p + 4, value.length);
        System.arraycopy(value, 0, out, p + 8, value.length);
        return p + 8 + value.length - at;
    }

    /** The size {@link #write} takes. */
    static int size(Map<String, byte[]> headers, byte[] value) {
        return FIXED + HeaderBlock.size(headers) + 8 + value.length;
    }
}
