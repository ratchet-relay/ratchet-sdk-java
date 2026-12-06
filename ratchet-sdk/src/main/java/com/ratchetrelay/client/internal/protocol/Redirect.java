package com.ratchetrelay.client.internal.protocol;

/**
 * {@code REDIRECT}: request id (4), term (8), port (2), host length (1), host. This node is not the
 * leader; the host and port are the leader's member address from the node table.
 */
public final class Redirect {

    private static final int FIXED = 15;

    private final int requestId;
    private final long term;
    private final int port;
    private final String host;

    /**
     * Makes a redirect. Tests use it to play a server.
     *
     * @param requestId the request id
     * @param term      the term of the leader
     * @param port      the leader's port
     * @param host      the leader's host, at most {@link Protocol#HOST_MAX} bytes
     */
    public Redirect(int requestId, long term, int port, String host) {
        this.requestId = requestId;
        this.term = term;
        this.port = port;
        this.host = host;
    }

    /**
     * Decodes a body.
     *
     * @param body the body
     * @return the redirect
     * @throws com.ratchetrelay.client.exception.ConnectionException for a wrong length or a host that
     *                                                                is too long
     */
    public static Redirect decode(byte[] body) {
        if (body.length < FIXED) {
            throw FrameCodec.corrupt("REDIRECT of " + body.length + " bytes");
        }

        int hostLength = body[14] & 0xFF;

        if (hostLength > Protocol.HOST_MAX || body.length != FIXED + hostLength) {
            throw FrameCodec.corrupt(
                    "REDIRECT of " + body.length + " bytes with a host of " + hostLength);
        }

        return new Redirect(
                LittleEndian.getInt(body, 0),
                LittleEndian.getLong(body, 4),
                LittleEndian.getShort(body, 12),
                Names.text(body, FIXED, hostLength));
    }

    /**
     * Encodes the body. Tests use it to play a server.
     *
     * @return the body
     */
    public byte[] encode() {
        byte[] h = Names.bytes(host);
        byte[] out = new byte[FIXED + h.length];
        LittleEndian.putInt(out, 0, requestId);
        LittleEndian.putLong(out, 4, term);
        LittleEndian.putShort(out, 12, port);
        out[14] = (byte) h.length;
        System.arraycopy(h, 0, out, FIXED, h.length);
        return out;
    }

    public int requestId() {
        return requestId;
    }

    public long term() {
        return term;
    }

    public int port() {
        return port;
    }

    public String host() {
        return host;
    }
}
