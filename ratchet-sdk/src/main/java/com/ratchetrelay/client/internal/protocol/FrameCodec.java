package com.ratchetrelay.client.internal.protocol;

import com.ratchetrelay.client.exception.ConnectionException;
import java.util.zip.CRC32C;

/**
 * Encodes and decodes the 16-byte frame header: version (1), type (1), reserved (2, zero), group id
 * (4), body length (4), CRC32C (4) over the first 12 header bytes and the body. Little endian. The
 * server's reference is {@code src/net/frame.c}.
 *
 * <p>A client frame carries group id 0. The decoder refuses what the server's decoder refuses, and
 * also node frame types and the retired type 23, which a client never gets.
 */
public final class FrameCodec {

    private FrameCodec() {}

    /**
     * Builds a whole frame: header and body.
     *
     * @param type a client frame type
     * @param body the body, at most {@link Protocol#CLIENT_BODY_MAX} bytes
     * @return the frame bytes
     */
    public static byte[] encode(int type, byte[] body) {
        if (!FrameType.isClient(type)) {
            throw new IllegalArgumentException("not a client frame type: " + type);
        }

        if (body.length > Protocol.CLIENT_BODY_MAX) {
            throw new IllegalArgumentException(
                    "frame body of " + body.length + " bytes is above " + Protocol.CLIENT_BODY_MAX);
        }

        byte[] out = new byte[Protocol.HEADER_BYTES + body.length];
        out[0] = (byte) Protocol.FRAME_VERSION;
        out[1] = (byte) type;
        // Bytes 2 to 7 (reserved, group id) stay zero.
        LittleEndian.putInt(out, 8, body.length);
        System.arraycopy(body, 0, out, Protocol.HEADER_BYTES, body.length);
        LittleEndian.putInt(out, 12, crc(out, 0, out, Protocol.HEADER_BYTES, body.length));
        return out;
    }

    /**
     * Decodes a header and checks it.
     *
     * @param header the 16 header bytes
     * @return the header
     * @throws ConnectionException for a bad version, a reserved byte that is not zero, a type that is
     *                             not a client type, a group id or a body length above
     *                             {@link Protocol#CLIENT_BODY_MAX}
     */
    public static FrameHeader decodeHeader(byte[] header) {
        if (header.length != Protocol.HEADER_BYTES) {
            throw new IllegalArgumentException("a header has 16 bytes, not " + header.length);
        }

        int version = header[0] & 0xFF;
        int type = header[1] & 0xFF;

        if (version != Protocol.FRAME_VERSION) {
            throw corrupt("frame version " + version);
        }

        if (LittleEndian.getShort(header, 2) != 0) {
            throw corrupt("reserved header bytes are not zero");
        }

        if (!FrameType.isClient(type)) {
            throw corrupt("frame type " + type + " is not a client frame type");
        }

        if (LittleEndian.getInt(header, 4) != 0) {
            throw corrupt(FrameType.name(type) + " frame with a group id");
        }

        long bodyLength = LittleEndian.getUnsignedInt(header, 8);

        if (bodyLength > Protocol.CLIENT_BODY_MAX) {
            throw corrupt(
                    FrameType.name(type)
                            + " body of "
                            + bodyLength
                            + " bytes is above "
                            + Protocol.CLIENT_BODY_MAX);
        }

        return new FrameHeader(type, (int) bodyLength, LittleEndian.getInt(header, 12));
    }

    /**
     * Checks the CRC of a frame.
     *
     * @param header the 16 header bytes
     * @param h      the decoded header
     * @param body   the body, {@link FrameHeader#bodyLength()} bytes
     * @throws ConnectionException when the CRC differs
     */
    public static void checkCrc(byte[] header, FrameHeader h, byte[] body) {
        int actual = crc(header, 0, body, 0, body.length);

        if (actual != h.crc()) {
            throw corrupt(FrameType.name(h.type()) + " frame with a bad CRC");
        }
    }

    private static int crc(
            byte[] header, int headerOffset, byte[] body, int bodyOffset, int bodyLength) {
        CRC32C crc = new CRC32C();
        crc.update(header, headerOffset, Protocol.HEADER_CRC_COVERED);
        crc.update(body, bodyOffset, bodyLength);
        return (int) crc.getValue();
    }

    static ConnectionException corrupt(String what) {
        return new ConnectionException(
                "protocol error: " + what, null, ConnectionException.Failure.PROTOCOL, null, null);
    }
}
