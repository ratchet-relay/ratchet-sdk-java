package com.ratchetrelay.client.internal.protocol;

import java.nio.charset.StandardCharsets;

/**
 * {@code EXT_REJECTED}: request id (4), code (4, at least 1), extension name length (1), reserved
 * (1), text length (2), then the name and the text (at most 255 bytes). It answers a
 * {@code PUBLISH} whose message a validate hook refused. From {@code src/net/client_ext_frame.c}.
 */
public final class ExtRejected {

    private static final int FIXED = 12;
    private static final int TEXT_MAX = 255;

    private final int requestId;
    private final long code;
    private final String extension;
    private final String text;

    /** Makes one. Tests use it to play a server. */
    public ExtRejected(int requestId, long code, String extension, String text) {
        this.requestId = requestId;
        this.code = code;
        this.extension = extension;
        this.text = text;
    }

    /**
     * Decodes one.
     *
     * @param body the body
     * @return the refusal
     * @throws com.ratchetrelay.client.exception.ConnectionException for a body the C decoder refuses
     */
    public static ExtRejected decode(byte[] body) {
        if (body.length < FIXED || body[9] != 0) {
            throw FrameCodec.corrupt(
                    "EXT_REJECTED of " + body.length + " bytes or with a reserved byte set");
        }

        int nameLength = body[8] & 0xFF;
        int textLength = LittleEndian.getShort(body, 10);
        long code = LittleEndian.getUnsignedInt(body, 4);

        if (code == 0
                || nameLength == 0
                || nameLength > Protocol.EXT_NAME_MAX
                || textLength > TEXT_MAX
                || body.length != FIXED + nameLength + textLength) {
            throw FrameCodec.corrupt(
                    "EXT_REJECTED of "
                            + body.length
                            + " bytes, code "
                            + code
                            + ", name "
                            + nameLength
                            + " and text "
                            + textLength
                            + " bytes");
        }

        String name = Names.text(body, FIXED, nameLength);

        try {
            Names.extensionName(name);
        } catch (IllegalArgumentException e) {
            throw FrameCodec.corrupt("EXT_REJECTED: " + e.getMessage());
        }

        String text = new String(body, FIXED + nameLength, textLength, StandardCharsets.UTF_8);
        return new ExtRejected(LittleEndian.getInt(body, 0), code, name, text);
    }

    /** Encodes it. Tests use it to play a server. */
    public byte[] encode() {
        byte[] n = Names.bytes(extension);
        byte[] t = text.getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[FIXED + n.length + t.length];
        LittleEndian.putInt(out, 0, requestId);
        LittleEndian.putInt(out, 4, (int) code);
        out[8] = (byte) n.length;
        LittleEndian.putShort(out, 10, t.length);
        System.arraycopy(n, 0, out, FIXED, n.length);
        System.arraycopy(t, 0, out, FIXED + n.length, t.length);
        return out;
    }

    public int requestId() {
        return requestId;
    }

    /** The code of the extension, at least 1 (unsigned 32 bits). */
    public long code() {
        return code;
    }

    public String extension() {
        return extension;
    }

    public String text() {
        return text;
    }
}
