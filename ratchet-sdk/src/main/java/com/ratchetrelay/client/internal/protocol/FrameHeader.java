package com.ratchetrelay.client.internal.protocol;

/**
 * A decoded frame header. Made by {@link FrameCodec#decodeHeader(byte[])}.
 */
public final class FrameHeader {

    private final int type;
    private final int bodyLength;
    private final int crc;

    FrameHeader(int type, int bodyLength, int crc) {
        this.type = type;
        this.bodyLength = bodyLength;
        this.crc = crc;
    }

    /**
     * The frame type, a {@link FrameType} constant.
     *
     * @return the type byte
     */
    public int type() {
        return type;
    }

    /**
     * The body length, at most {@link Protocol#CLIENT_BODY_MAX}.
     *
     * @return the body length in bytes
     */
    public int bodyLength() {
        return bodyLength;
    }

    /**
     * The CRC32C in the header, over the first 12 header bytes and the body.
     *
     * @return the CRC as the 32 bits the header holds
     */
    public int crc() {
        return crc;
    }

    @Override
    public String toString() {
        return FrameType.name(type) + " body=" + bodyLength;
    }
}
