package com.ratchetrelay.client.internal.protocol;

/**
 * {@code SUBSCRIBE}: request id (4), form (1), start (1), subscription name length (1), topic name
 * length (1), batch max messages (4), batch max bytes (4), flags (2, zero), extension length (2,
 * zero), subscription name, topic name. And its reply {@code SUBSCRIBE_OK} (32 bytes): request id
 * (4), subscription id (4), generation (4), cursor (8), batch max messages (4), batch max bytes (4),
 * flags (2, zero), reserved (2). From {@code src/net/client_consume_frame.c}. The SDK always asks for
 * the BATCH form.
 */
public final class SubscribeFrame {

    /** Form: one frame per run of messages. */
    public static final int FORM_BATCH = 1;

    /**
     * Start: resume from the cursor; a new subscription starts at the first message left, a cursor
     * behind retention is refused with {@code CURSOR_BEHIND_RETENTION}.
     */
    public static final int START_RESUME = 0;

    /**
     * Start: a name with a usable cursor opens on it; a new name at the first message left; a
     * cursor behind retention moves to the first message left.
     */
    public static final int START_EARLIEST = 1;

    /**
     * Start: a name with a usable cursor opens on it; a new name with no open consumer, or a cursor
     * behind retention, moves after the last message.
     */
    public static final int START_LATEST = 2;

    /** Most bytes of a subscription name. */
    public static final int NAME_MAX = 127;

    private static final int FIXED = 20;
    private static final int OK_BYTES = 32;

    private final int requestId;
    private final long subscriptionId;
    private final long generation;
    private final long cursor;
    private final long batchMaxMessages;
    private final long batchMaxBytes;

    /** Makes a {@code SUBSCRIBE_OK}. Tests use it to play a server. */
    public SubscribeFrame(
            int requestId,
            long subscriptionId,
            long generation,
            long cursor,
            long batchMaxMessages,
            long batchMaxBytes) {
        this.requestId = requestId;
        this.subscriptionId = subscriptionId;
        this.generation = generation;
        this.cursor = cursor;
        this.batchMaxMessages = batchMaxMessages;
        this.batchMaxBytes = batchMaxBytes;
    }

    /**
     * Encodes a {@code SUBSCRIBE} of the BATCH form.
     *
     * @param requestId        the request id
     * @param start            {@link #START_RESUME}, {@link #START_EARLIEST} or {@link
     *                         #START_LATEST}
     * @param name             a subscription name that passed {@link Names#topicName(String, String)}
     *                         and has at most {@link #NAME_MAX} bytes
     * @param topic            a topic name that passed {@link Names#topicName(String, String)}
     * @param batchMaxMessages 0 for the server default
     * @param batchMaxBytes    0 for the server default
     * @return the body
     */
    public static byte[] encodeRequest(
            int requestId,
            int start,
            String name,
            String topic,
            int batchMaxMessages,
            int batchMaxBytes) {
        byte[] n = Names.bytes(name);
        byte[] t = Names.bytes(topic);

        if (n.length > NAME_MAX) {
            throw new IllegalArgumentException("a subscription name of " + n.length + " bytes");
        }

        byte[] out = new byte[FIXED + n.length + t.length];
        LittleEndian.putInt(out, 0, requestId);
        out[4] = FORM_BATCH;
        out[5] = (byte) start;
        out[6] = (byte) n.length;
        out[7] = (byte) t.length;
        LittleEndian.putInt(out, 8, batchMaxMessages);
        LittleEndian.putInt(out, 12, batchMaxBytes);
        System.arraycopy(n, 0, out, FIXED, n.length);
        System.arraycopy(t, 0, out, FIXED + n.length, t.length);
        return out;
    }

    /**
     * Decodes a {@code SUBSCRIBE_OK}.
     *
     * @param body the body
     * @return the reply
     * @throws com.ratchetrelay.client.exception.ConnectionException for a body the C decoder refuses
     */
    public static SubscribeFrame decode(byte[] body) {
        if (body.length != OK_BYTES
                || LittleEndian.getShort(body, 28) != 0
                || LittleEndian.getShort(body, 30) != 0) {
            throw FrameCodec.corrupt(
                    "SUBSCRIBE_OK of "
                            + body.length
                            + " bytes or with flags or reserved bytes set");
        }

        return new SubscribeFrame(
                LittleEndian.getInt(body, 0),
                LittleEndian.getUnsignedInt(body, 4),
                LittleEndian.getUnsignedInt(body, 8),
                LittleEndian.getLong(body, 12),
                LittleEndian.getUnsignedInt(body, 20),
                LittleEndian.getUnsignedInt(body, 24));
    }

    /** Encodes the {@code SUBSCRIBE_OK}. Tests use it to play a server. */
    public byte[] encode() {
        byte[] out = new byte[OK_BYTES];
        LittleEndian.putInt(out, 0, requestId);
        LittleEndian.putInt(out, 4, (int) subscriptionId);
        LittleEndian.putInt(out, 8, (int) generation);
        LittleEndian.putLong(out, 12, cursor);
        LittleEndian.putInt(out, 20, (int) batchMaxMessages);
        LittleEndian.putInt(out, 24, (int) batchMaxBytes);
        return out;
    }

    /** A decoded {@code SUBSCRIBE}. Tests use it to play a server. */
    public static final class Request {
        private final int requestId;
        private final int form;
        private final int start;
        private final String name;
        private final String topic;
        private final long batchMaxMessages;
        private final long batchMaxBytes;

        Request(
                int requestId,
                int form,
                int start,
                String name,
                String topic,
                long batchMaxMessages,
                long batchMaxBytes) {
            this.requestId = requestId;
            this.form = form;
            this.start = start;
            this.name = name;
            this.topic = topic;
            this.batchMaxMessages = batchMaxMessages;
            this.batchMaxBytes = batchMaxBytes;
        }

        public int requestId() {
            return requestId;
        }

        public int form() {
            return form;
        }

        public int start() {
            return start;
        }

        public String name() {
            return name;
        }

        public String topic() {
            return topic;
        }

        public long batchMaxMessages() {
            return batchMaxMessages;
        }

        public long batchMaxBytes() {
            return batchMaxBytes;
        }
    }

    /**
     * Decodes a {@code SUBSCRIBE} made by {@link #encodeRequest}. Tests use it to play a server.
     *
     * @param body the body
     * @return the request
     */
    public static Request decodeRequest(byte[] body) {
        int n = body[6] & 0xFF;
        int t = body[7] & 0xFF;

        if (body.length != FIXED + n + t) {
            throw FrameCodec.corrupt("SUBSCRIBE of " + body.length + " bytes");
        }

        return new Request(
                LittleEndian.getInt(body, 0),
                body[4],
                body[5],
                Names.text(body, FIXED, n),
                Names.text(body, FIXED + n, t),
                LittleEndian.getUnsignedInt(body, 8),
                LittleEndian.getUnsignedInt(body, 12));
    }

    public int requestId() {
        return requestId;
    }

    public long subscriptionId() {
        return subscriptionId;
    }

    public long generation() {
        return generation;
    }

    /** The first message sent has the sequence cursor + 1. */
    public long cursor() {
        return cursor;
    }

    public long batchMaxMessages() {
        return batchMaxMessages;
    }

    public long batchMaxBytes() {
        return batchMaxBytes;
    }
}
