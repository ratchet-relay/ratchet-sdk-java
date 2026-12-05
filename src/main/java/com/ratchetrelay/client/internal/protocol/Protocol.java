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

    private Protocol() {
    }
}
