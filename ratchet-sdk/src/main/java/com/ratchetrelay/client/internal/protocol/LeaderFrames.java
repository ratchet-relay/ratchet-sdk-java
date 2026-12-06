package com.ratchetrelay.client.internal.protocol;

/**
 * The leader transfer frames, from {@code src/net/client_leader_frame.c}. {@code LEADER_TRANSFER}:
 * request id (4), port (2), host length (1), group name length (1, 1 to 255), host, group name.
 * Port 0 with no host lets the leader pick the target; otherwise the host follows
 * {@link Names#memberHost}. {@code LEADER_TRANSFER_OK}: request id (4), target node id (4, 1 to
 * {@link Integer#MAX_VALUE}), term (8, of the leader that started the transfer).
 */
public final class LeaderFrames {

    private static final int FIXED = 8;
    private static final int OK_BYTES = 16;

    private LeaderFrames() {}

    /**
     * Encodes a {@code LEADER_TRANSFER}. The caller checked the group name and the host.
     *
     * @param requestId the request id
     * @param group     the group name
     * @param host      the target's host, or {@code null} to let the leader pick
     * @param port      the target's port, ignored without a host
     * @return the body
     */
    public static byte[] encodeTransfer(int requestId, String group, String host, int port) {
        byte[] h = host == null ? new byte[0] : Names.bytes(host);
        byte[] g = Names.bytes(group);
        byte[] out = new byte[FIXED + h.length + g.length];
        LittleEndian.putInt(out, 0, requestId);
        LittleEndian.putShort(out, 4, host == null ? 0 : port);
        out[6] = (byte) h.length;
        out[7] = (byte) g.length;
        System.arraycopy(h, 0, out, FIXED, h.length);
        System.arraycopy(g, 0, out, FIXED + h.length, g.length);
        return out;
    }

    /**
     * Decodes a {@code LEADER_TRANSFER_OK} with the rules of the C decoder.
     *
     * @param body the body
     * @return the reply
     * @throws com.ratchetrelay.client.exception.ConnectionException for another size, or a node id
     *                                                               of 0 or above
     *                                                               {@link Integer#MAX_VALUE}
     */
    public static Started decodeOk(byte[] body) {
        if (body.length != OK_BYTES) {
            throw FrameCodec.corrupt("LEADER_TRANSFER_OK of " + body.length + " bytes");
        }

        int id = LittleEndian.getInt(body, 4);

        if (id <= 0) {
            throw FrameCodec.corrupt(
                    "LEADER_TRANSFER_OK with node id " + Integer.toUnsignedString(id));
        }

        return new Started(LittleEndian.getInt(body, 0), id, LittleEndian.getLong(body, 8));
    }

    /** Encodes a {@code LEADER_TRANSFER_OK}. Tests use it to play a server. */
    public static byte[] encodeOk(int requestId, int nodeId, long term) {
        byte[] out = new byte[OK_BYTES];
        LittleEndian.putInt(out, 0, requestId);
        LittleEndian.putInt(out, 4, nodeId);
        LittleEndian.putLong(out, 8, term);
        return out;
    }

    /** The group name of a {@code LEADER_TRANSFER}, without checks. Tests use it to play a server. */
    public static String group(byte[] body) {
        return Names.text(body, FIXED + (body[6] & 0xFF), body[7] & 0xFF);
    }

    /** The target host of a {@code LEADER_TRANSFER}, empty for none. Tests use it to play a server. */
    public static String host(byte[] body) {
        return Names.text(body, FIXED, body[6] & 0xFF);
    }

    /** The target port of a {@code LEADER_TRANSFER}, 0 for none. Tests use it to play a server. */
    public static int port(byte[] body) {
        return LittleEndian.getShort(body, 4);
    }

    /** A {@code LEADER_TRANSFER_OK}: the transfer started. */
    public static final class Started {
        private final int requestId;
        private final int target;
        private final long term;

        Started(int requestId, int target, long term) {
            this.requestId = requestId;
            this.target = target;
            this.term = term;
        }

        public int requestId() {
            return requestId;
        }

        /** The node id of the target: the node the leader moves to. */
        public int target() {
            return target;
        }

        /** The term of the leader that started the transfer. */
        public long term() {
            return term;
        }
    }
}
