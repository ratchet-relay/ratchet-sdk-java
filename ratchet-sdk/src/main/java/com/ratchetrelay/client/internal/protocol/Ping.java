package com.ratchetrelay.client.internal.protocol;

/**
 * The body of {@code PING} and {@code PONG}: token (8). A {@code PONG} repeats the token of its
 * {@code PING}.
 */
public final class Ping {

    private Ping() {
    }

    /**
     * Encodes a body.
     *
     * @param token the token
     * @return the body
     */
    public static byte[] encode(long token) {
        byte[] out = new byte[Protocol.PING_BYTES];
        LittleEndian.putLong(out, 0, token);
        return out;
    }

    /**
     * Decodes a body.
     *
     * @param body the body
     * @return the token
     * @throws com.ratchetrelay.client.exception.ConnectionException for a wrong length
     */
    public static long decode(byte[] body) {
        if (body.length != Protocol.PING_BYTES) {
            throw FrameCodec.corrupt("PING or PONG of " + body.length + " bytes");
        }
        return LittleEndian.getLong(body, 0);
    }
}
