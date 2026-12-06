package com.ratchetrelay.client.internal.protocol;

/**
 * {@code ERROR}: request id (4), code (2), reserved (2).
 */
public final class ErrorFrame {

    private final int requestId;
    private final int code;

    /**
     * Makes an error. Tests use it to play a server.
     *
     * @param requestId the request id, as 32 bits
     * @param code      the error code number
     */
    public ErrorFrame(int requestId, int code) {
        this.requestId = requestId;
        this.code = code;
    }

    /**
     * Decodes a body.
     *
     * @param body the body
     * @return the error
     * @throws com.ratchetrelay.client.exception.ConnectionException for a wrong length or a reserved
     *                                                                field that is not zero
     */
    public static ErrorFrame decode(byte[] body) {
        if (body.length != Protocol.ERROR_BYTES) {
            throw FrameCodec.corrupt("ERROR of " + body.length + " bytes");
        }

        if (LittleEndian.getShort(body, 6) != 0) {
            throw FrameCodec.corrupt("ERROR reserved bytes are not zero");
        }

        return new ErrorFrame(LittleEndian.getInt(body, 0), LittleEndian.getShort(body, 4));
    }

    /**
     * Encodes the body. Tests use it to play a server.
     *
     * @return the body
     */
    public byte[] encode() {
        byte[] out = new byte[Protocol.ERROR_BYTES];
        LittleEndian.putInt(out, 0, requestId);
        LittleEndian.putShort(out, 4, code);
        return out;
    }

    /**
     * The request id, as the 32 bits the frame holds.
     *
     * @return the request id
     */
    public int requestId() {
        return requestId;
    }

    /**
     * The code number, 0 to 65535.
     *
     * @return the code
     */
    public int code() {
        return code;
    }
}
