package com.ratchetrelay.client.internal.protocol;

/**
 * {@code HEALTH}: request id (4). And its reply {@code HEALTH_OK}: request id (4), state (1: 0 ok, 1
 * degraded, 2 unhealthy), reserved (3, zero), reasons (4, {@link NodeRow} reason bits). From
 * {@code src/net/client_health_frame.c}. The reasons are kept as {@code long} (unsigned 32 bits).
 */
public final class HealthFrames {

    private static final int HEALTH_BYTES = 4;
    private static final int OK_BYTES = 12;

    private final int requestId;
    private final int state;
    private final long reasons;

    /**
     * Makes a {@code HEALTH_OK}. Tests use it to play a server.
     */
    public HealthFrames(int requestId, int state, long reasons) {
        this.requestId = requestId;
        this.state = state;
        this.reasons = reasons;
    }

    /**
     * Encodes a {@code HEALTH}.
     *
     * @param requestId the request id
     * @return the body
     */
    public static byte[] encodeRequest(int requestId) {
        byte[] out = new byte[HEALTH_BYTES];
        LittleEndian.putInt(out, 0, requestId);
        return out;
    }

    /**
     * Decodes a {@code HEALTH_OK} with the rules of the C decoder: its exact size, a state of at most
     * unhealthy (no unknown state here), zero reserved bytes.
     *
     * @param body the body
     * @return the reply
     * @throws com.ratchetrelay.client.exception.ConnectionException for a body the C decoder refuses
     */
    public static HealthFrames decode(byte[] body) {
        if (body.length != OK_BYTES
                || (body[4] & 0xFF) > NodeRow.STATE_UNHEALTHY
                || body[5] != 0
                || body[6] != 0
                || body[7] != 0) {
            throw FrameCodec.corrupt(
                    "HEALTH_OK of "
                            + body.length
                            + " bytes, with an unknown state or reserved bytes set");
        }

        return new HealthFrames(
                LittleEndian.getInt(body, 0), body[4] & 0xFF, LittleEndian.getUnsignedInt(body, 8));
    }

    /**
     * Encodes the {@code HEALTH_OK}. Tests use it to play a server.
     *
     * @return the body
     */
    public byte[] encode() {
        byte[] out = new byte[OK_BYTES];
        LittleEndian.putInt(out, 0, requestId);
        out[4] = (byte) state;
        LittleEndian.putInt(out, 8, (int) reasons);
        return out;
    }

    public int requestId() {
        return requestId;
    }

    /** A {@link NodeRow} state: ok, degraded or unhealthy. */
    public int state() {
        return state;
    }

    public long reasons() {
        return reasons;
    }
}
