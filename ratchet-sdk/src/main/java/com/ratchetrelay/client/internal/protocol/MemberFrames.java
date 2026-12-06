package com.ratchetrelay.client.internal.protocol;

/**
 * The membership frames, from {@code src/net/client_member_frame.c}. {@code MEMBER_ADD}: request id
 * (4), port (2), flags (1: {@link #READ_ONLY}), host length (1), host. {@code MEMBER_PROMOTE} and
 * {@code MEMBER_REMOVE}: request id (4), port (2), host length (1), host. The host follows
 * {@link Names#memberHost}. {@code MEMBER_OK}: request id (4), node id (4, 1 to
 * {@link Integer#MAX_VALUE}): the id the leader derived from the address.
 */
public final class MemberFrames {

    /** The flag bit of {@code MEMBER_ADD}: the node stays non-voting until promoted. */
    public static final int READ_ONLY = 1;

    private static final int ADD_FIXED = 8;
    private static final int CHANGE_FIXED = 7;
    private static final int OK_BYTES = 8;

    private MemberFrames() {}

    /**
     * Encodes a {@code MEMBER_ADD}. The caller checked the host with {@link Names#memberHost}.
     *
     * @param requestId the request id
     * @param host      the host of the node, as in its certificate
     * @param port      its port
     * @param readOnly  whether it stays non-voting until promoted
     * @return the body
     */
    public static byte[] encodeAdd(int requestId, String host, int port, boolean readOnly) {
        byte[] h = Names.bytes(host);
        byte[] out = new byte[ADD_FIXED + h.length];
        LittleEndian.putInt(out, 0, requestId);
        LittleEndian.putShort(out, 4, port);
        out[6] = (byte) (readOnly ? READ_ONLY : 0);
        out[7] = (byte) h.length;
        System.arraycopy(h, 0, out, ADD_FIXED, h.length);
        return out;
    }

    /**
     * Encodes a {@code MEMBER_PROMOTE} or {@code MEMBER_REMOVE}: the two share a body. The caller
     * checked the host with {@link Names#memberHost}.
     *
     * @param requestId the request id
     * @param host      the host of the member
     * @param port      its port
     * @return the body
     */
    public static byte[] encodeChange(int requestId, String host, int port) {
        byte[] h = Names.bytes(host);
        byte[] out = new byte[CHANGE_FIXED + h.length];
        LittleEndian.putInt(out, 0, requestId);
        LittleEndian.putShort(out, 4, port);
        out[6] = (byte) h.length;
        System.arraycopy(h, 0, out, CHANGE_FIXED, h.length);
        return out;
    }

    /**
     * Decodes a {@code MEMBER_OK} with the rules of the C decoder.
     *
     * @param body the body
     * @return the node id the leader derived
     * @throws com.ratchetrelay.client.exception.ConnectionException for another size, or a node id
     *                                                               of 0 or above
     *                                                               {@link Integer#MAX_VALUE}
     */
    public static int decodeOk(byte[] body) {
        if (body.length != OK_BYTES) {
            throw FrameCodec.corrupt("MEMBER_OK of " + body.length + " bytes");
        }

        int id = LittleEndian.getInt(body, 4);

        if (id <= 0) {
            throw FrameCodec.corrupt("MEMBER_OK with node id " + Integer.toUnsignedString(id));
        }

        return id;
    }

    /** Encodes a {@code MEMBER_OK}. Tests use it to play a server. */
    public static byte[] encodeOk(int requestId, int nodeId) {
        byte[] out = new byte[OK_BYTES];
        LittleEndian.putInt(out, 0, requestId);
        LittleEndian.putInt(out, 4, nodeId);
        return out;
    }

    /**
     * Reads a {@code MEMBER_ADD}, {@code MEMBER_PROMOTE} or {@code MEMBER_REMOVE} back, without
     * checks. Tests use it to play a server.
     *
     * @param type the frame type
     * @param body the body
     * @return the request
     */
    public static Request decodeRequest(int type, byte[] body) {
        boolean add = type == FrameType.MEMBER_ADD;
        int fixed = add ? ADD_FIXED : CHANGE_FIXED;
        int length = body[fixed - 1] & 0xFF;
        return new Request(
                LittleEndian.getInt(body, 0),
                Names.text(body, fixed, length),
                LittleEndian.getShort(body, 4),
                add && (body[6] & READ_ONLY) != 0);
    }

    /** A membership request as a server reads it. */
    public static final class Request {
        private final int requestId;
        private final String host;
        private final int port;
        private final boolean readOnly;

        Request(int requestId, String host, int port, boolean readOnly) {
            this.requestId = requestId;
            this.host = host;
            this.port = port;
            this.readOnly = readOnly;
        }

        public int requestId() {
            return requestId;
        }

        public String host() {
            return host;
        }

        public int port() {
            return port;
        }

        /** Only a {@code MEMBER_ADD} has the flag. */
        public boolean readOnly() {
            return readOnly;
        }
    }
}
