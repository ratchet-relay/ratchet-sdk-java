package com.ratchetrelay.client.internal.protocol;

import java.nio.charset.StandardCharsets;

/**
 * {@code EXT_COMMAND}: request id (4), extension name length (1), op length (1), topic length (2),
 * body length (4), then the extension name, the op, the topic (empty for a GLOBAL op) and the body
 * (at most 1 MiB). And its reply {@code EXT_COMMAND_OK}: request id (4), code (4, 0 for success),
 * text length (2), reserved (2), reply length (4), then the text (an error only, at most 255 bytes)
 * and the reply (success only, at most 1 MiB). From {@code src/net/client_ext_frame.c}.
 */
public final class ExtCommand {

    /** Most bytes of a body or a reply. */
    public static final int BODY_MAX = 1024 * 1024;

    /** Most bytes of an op name. */
    public static final int OP_MAX = 31;

    private static final int FIXED = 12;
    private static final int OK_FIXED = 16;
    private static final int TEXT_MAX = 255;
    private static final byte[] NONE = new byte[0];

    private final int requestId;
    private final long code;
    private final String text;
    private final byte[] reply;

    /** Makes an {@code EXT_COMMAND_OK}. Tests use it to play a server. */
    public ExtCommand(int requestId, long code, String text, byte[] reply) {
        this.requestId = requestId;
        this.code = code;
        this.text = text;
        this.reply = reply;
    }

    /**
     * Checks an op name: lowercase letters, digits and {@code _}, 1 to 31 bytes.
     *
     * @param op the op
     * @return the op
     * @throws IllegalArgumentException when it breaks the rule
     */
    public static String opName(String op) {
        if (op == null) {
            throw new NullPointerException("op");
        }

        if (op.isEmpty() || op.length() > OP_MAX) {
            throw new IllegalArgumentException(
                    "an extension op must have 1 to " + OP_MAX + " characters: '" + op + "'");
        }

        for (int i = 0; i < op.length(); i++) {
            char c = op.charAt(i);

            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_')) {
                throw new IllegalArgumentException(
                        "an extension op may hold only lowercase letters, digits and '_': '"
                                + op
                                + "'");
            }
        }

        return op;
    }

    /**
     * Encodes an {@code EXT_COMMAND}.
     *
     * @param requestId the request id
     * @param extension a name that passed {@link Names#extensionName(String)}
     * @param op        an op that passed {@link #opName(String)}
     * @param topic     a topic that passed {@link Names#topicName(String, String)}, or empty
     * @param body      at most {@link #BODY_MAX} bytes
     * @return the frame body
     */
    public static byte[] encodeRequest(
            int requestId, String extension, String op, String topic, byte[] body) {
        if (body.length > BODY_MAX) {
            throw new IllegalArgumentException(
                    "EXT_COMMAND with a body of " + body.length + " bytes");
        }

        byte[] e = Names.bytes(extension);
        byte[] o = Names.bytes(op);
        byte[] t = Names.bytes(topic);
        byte[] out = new byte[FIXED + e.length + o.length + t.length + body.length];
        LittleEndian.putInt(out, 0, requestId);
        out[4] = (byte) e.length;
        out[5] = (byte) o.length;
        LittleEndian.putShort(out, 6, t.length);
        LittleEndian.putInt(out, 8, body.length);
        int p = FIXED;
        System.arraycopy(e, 0, out, p, e.length);
        p += e.length;
        System.arraycopy(o, 0, out, p, o.length);
        p += o.length;
        System.arraycopy(t, 0, out, p, t.length);
        p += t.length;
        System.arraycopy(body, 0, out, p, body.length);
        return out;
    }

    /**
     * Decodes an {@code EXT_COMMAND_OK}.
     *
     * @param body the frame body
     * @return the reply; an empty array for no reply bytes
     * @throws com.ratchetrelay.client.exception.ConnectionException for a body the C decoder refuses
     */
    public static ExtCommand decode(byte[] body) {
        if (body.length < OK_FIXED || LittleEndian.getShort(body, 10) != 0) {
            throw FrameCodec.corrupt(
                    "EXT_COMMAND_OK of " + body.length + " bytes or with reserved bytes set");
        }

        long code = LittleEndian.getUnsignedInt(body, 4);
        int textLength = LittleEndian.getShort(body, 8);
        long replyLength = LittleEndian.getUnsignedInt(body, 12);

        if (textLength > TEXT_MAX
                || replyLength > BODY_MAX
                || body.length != OK_FIXED + textLength + replyLength
                || (code == 0 && textLength != 0)
                || (code != 0 && replyLength != 0)) {
            throw FrameCodec.corrupt(
                    "EXT_COMMAND_OK of "
                            + body.length
                            + " bytes, code "
                            + code
                            + ", text "
                            + textLength
                            + " and reply "
                            + replyLength
                            + " bytes");
        }

        String text = new String(body, OK_FIXED, textLength, StandardCharsets.UTF_8);
        byte[] reply = NONE;

        if (replyLength > 0) {
            reply = new byte[(int) replyLength];
            System.arraycopy(body, OK_FIXED + textLength, reply, 0, reply.length);
        }

        return new ExtCommand(LittleEndian.getInt(body, 0), code, text, reply);
    }

    /** Encodes the {@code EXT_COMMAND_OK}. Tests use it to play a server. */
    public byte[] encode() {
        byte[] t = text.getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[OK_FIXED + t.length + reply.length];
        LittleEndian.putInt(out, 0, requestId);
        LittleEndian.putInt(out, 4, (int) code);
        LittleEndian.putShort(out, 8, t.length);
        LittleEndian.putInt(out, 12, reply.length);
        System.arraycopy(t, 0, out, OK_FIXED, t.length);
        System.arraycopy(reply, 0, out, OK_FIXED + t.length, reply.length);
        return out;
    }

    /** A decoded {@code EXT_COMMAND}. Tests use it to play a server. */
    public static final class Request {
        private final int requestId;
        private final String extension;
        private final String op;
        private final String topic;
        private final byte[] body;

        Request(int requestId, String extension, String op, String topic, byte[] body) {
            this.requestId = requestId;
            this.extension = extension;
            this.op = op;
            this.topic = topic;
            this.body = body;
        }

        public int requestId() {
            return requestId;
        }

        public String extension() {
            return extension;
        }

        public String op() {
            return op;
        }

        /** Empty for a GLOBAL op. */
        public String topic() {
            return topic;
        }

        public byte[] body() {
            return body;
        }
    }

    /**
     * Decodes an {@code EXT_COMMAND} made by {@link #encodeRequest}. Tests use it to play a server.
     *
     * @param body the frame body
     * @return the request
     */
    public static Request decodeRequest(byte[] body) {
        int e = body[4] & 0xFF;
        int o = body[5] & 0xFF;
        int t = LittleEndian.getShort(body, 6);
        int n = LittleEndian.getInt(body, 8);
        int p = FIXED;

        if (body.length != FIXED + e + o + t + n) {
            throw FrameCodec.corrupt("EXT_COMMAND of " + body.length + " bytes");
        }

        byte[] payload = new byte[n];
        System.arraycopy(body, p + e + o + t, payload, 0, n);
        return new Request(
                LittleEndian.getInt(body, 0),
                Names.text(body, p, e),
                Names.text(body, p + e, o),
                Names.text(body, p + e + o, t),
                payload);
    }

    public int requestId() {
        return requestId;
    }

    /** 0 for success, else the code of the handler (an unsigned 32-bit number). */
    public long code() {
        return code;
    }

    /** The error text, empty on success. */
    public String text() {
        return text;
    }

    /** The reply bytes, empty on an error. */
    public byte[] reply() {
        return reply;
    }
}
