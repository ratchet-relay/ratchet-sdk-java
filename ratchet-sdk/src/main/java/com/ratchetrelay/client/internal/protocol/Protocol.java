package com.ratchetrelay.client.internal.protocol;

/**
 * Raw constants of the wire protocol, from the server's {@code include/ratchet/net/protocol.h}.
 */
public final class Protocol {

    /** The frame format version, byte 0 of every header. */
    public static final int FRAME_VERSION = 1;

    /** Header: version (1), type (1), reserved (2), group id (4), body length (4), CRC32C (4). */
    public static final int HEADER_BYTES = 16;

    /** The bytes of the header the CRC covers, before the CRC itself. */
    public static final int HEADER_CRC_COVERED = 12;

    /** The client protocol version sent in {@code CLIENT_HELLO} and expected in {@code SERVER_HELLO}. */
    public static final int CLIENT_VERSION = 1;

    /**
     * The oldest client protocol version this SDK still speaks. Raising it retires the versions below
     * it: their {@code ClientProtocol<N>} tests go in the same change (the test guard fails until
     * then).
     */
    public static final int CLIENT_VERSION_OLDEST = 1;

    /** The largest message: {@code RR_MESSAGE_HARD_MAX_BYTES}. */
    public static final int MESSAGE_HARD_MAX_BYTES = 8 * 1024 * 1024;

    /** Room above the largest message in a client frame for its other fields. */
    public static final int CLIENT_BODY_SLACK = 64 * 1024;

    /** The largest body of a client frame: {@code RR_NET_CLIENT_BODY_MAX}. */
    public static final int CLIENT_BODY_MAX = MESSAGE_HARD_MAX_BYTES + CLIENT_BODY_SLACK;

    /** The largest node host: the DNS limit. */
    public static final int HOST_MAX = 253;

    /** Body sizes of the fixed-size frames. */
    public static final int CLIENT_HELLO_BYTES = 8;

    /** See {@link #CLIENT_HELLO_BYTES}. */
    public static final int SERVER_HELLO_BYTES = 36;

    /** See {@link #CLIENT_HELLO_BYTES}. */
    public static final int ERROR_BYTES = 8;

    /** See {@link #CLIENT_HELLO_BYTES}. */
    public static final int PING_BYTES = 8;

    /** The longest topic or data group name: {@code RR_NET_TOPIC_NAME_BYTES}. */
    public static final int TOPIC_NAME_MAX = 255;

    /** The longest principal pattern of an ACL frame: {@code RR_NET_ACL_PRINCIPAL_MAX}. */
    public static final int ACL_PRINCIPAL_MAX = 2048;

    /** The longest topic pattern of an ACL or topic list frame: {@code RR_NET_ACL_TOPIC_MAX}. */
    public static final int ACL_TOPIC_MAX = 256;

    /** The most rows of one {@code ACL_CHANGE}: {@code RR_NET_ACL_BATCH_MAX}. */
    public static final int ACL_BATCH_MAX = 64;

    /** The most extensions in one list: {@code RR_NET_EXTS_MAX}. */
    public static final int EXTS_MAX = 8;

    /** The longest extension name: {@code RR_NET_EXT_NAME_BYTES}. */
    public static final int EXT_NAME_MAX = 63;

    /** Values of the encryption byte of {@code TOPIC_CREATE}. */
    public static final int ENC_DEFAULT = 0;

    /** See {@link #ENC_DEFAULT}. */
    public static final int ENC_ON = 1;

    /** See {@link #ENC_DEFAULT}. */
    public static final int ENC_OFF = 2;

    /** Retention of {@code TOPIC_CREATE}: 0 takes the server default. */
    public static final long CREATE_RETENTION_DEFAULT = 0L;

    /** Retention of {@code TOPIC_CREATE}: all bits set keep for ever. */
    public static final long CREATE_RETENTION_FOREVER = -1L;

    /** Retention of {@code TOPIC_INFO}: 0 keeps for ever. */
    public static final long INFO_RETENTION_FOREVER = 0L;

    /** Operations of an {@code ACL_CHANGE} row. */
    public static final int ACL_OP_ADD = 1;

    /** See {@link #ACL_OP_ADD}. */
    public static final int ACL_OP_REMOVE = 2;

    /** See {@link #ACL_OP_ADD}. */
    public static final int ACL_OP_REMOVE_PRINCIPAL = 3;

    /** Bits of the actions byte of an ACL frame. */
    public static final int ACL_PUBLISH = 1;

    /** See {@link #ACL_PUBLISH}. */
    public static final int ACL_CONSUME = 2;

    /** See {@link #ACL_PUBLISH}. */
    public static final int ACL_ADMIN = 4;

    /** See {@link #ACL_PUBLISH}. */
    public static final int ACL_MONITOR = 8;

    /** Every bit a rule may carry. */
    public static final int ACL_ACTIONS_VALID = 15;

    private Protocol() {}

    /**
     * The request id of a reply: its first 4 bytes, in every reply frame.
     *
     * @param body the body
     * @return the request id, as 32 bits
     * @throws com.ratchetrelay.client.exception.ConnectionException when the body is shorter than 4 bytes
     */
    public static int requestId(byte[] body) {
        if (body.length < 4) {
            throw FrameCodec.corrupt("a reply of " + body.length + " bytes has no request id");
        }

        return LittleEndian.getInt(body, 0);
    }
}
