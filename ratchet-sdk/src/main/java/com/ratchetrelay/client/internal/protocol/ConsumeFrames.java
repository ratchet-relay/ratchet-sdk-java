package com.ratchetrelay.client.internal.protocol;

/**
 * The small consume frames, from {@code src/net/client_consume_frame.c}:
 * <ul>
 * <li>{@code ACK} (20 bytes, no reply): request id (4), subscription id (4), generation (4), topic
 * sequence (8). Cumulative.</li>
 * <li>{@code SEEK} (20 bytes): request id (4), subscription id (4), kind (1), reserved (3), value (8):
 * a sequence for SEQUENCE, a commit time in microseconds for TIME, zero for EARLIEST and LATEST.</li>
 * <li>{@code SEEK_OK} (16 bytes): request id (4), generation (4), cursor (8).</li>
 * </ul>
 */
public final class ConsumeFrames {

    /** Seek kind: the next message sent has this sequence. */
    public static final int SEEK_SEQUENCE = 0;
    /** Seek kind: the first message left. */
    public static final int SEEK_EARLIEST = 1;
    /** Seek kind: after the last message. */
    public static final int SEEK_LATEST = 2;
    /** Seek kind: the first message committed at or after a time. */
    public static final int SEEK_TIME = 3;

    private static final int ACK_BYTES = 20;
    private static final int SEEK_BYTES = 20;
    private static final int SEEK_OK_BYTES = 16;

    private ConsumeFrames() {
    }

    /**
     * Encodes an {@code ACK}.
     *
     * @param requestId      the request id (no reply comes)
     * @param subscriptionId the subscription
     * @param generation     the generation of the acked batch
     * @param sequence       the last sequence acked
     * @return the body
     */
    public static byte[] ack(int requestId, long subscriptionId, long generation, long sequence) {
        byte[] out = new byte[ACK_BYTES];
        LittleEndian.putInt(out, 0, requestId);
        LittleEndian.putInt(out, 4, (int) subscriptionId);
        LittleEndian.putInt(out, 8, (int) generation);
        LittleEndian.putLong(out, 12, sequence);
        return out;
    }

    /**
     * Encodes a {@code SEEK}.
     *
     * @param requestId      the request id
     * @param subscriptionId the subscription
     * @param kind           a {@code SEEK_} kind
     * @param value          the sequence or time, 0 for EARLIEST and LATEST
     * @return the body
     */
    public static byte[] seek(int requestId, long subscriptionId, int kind, long value) {
        byte[] out = new byte[SEEK_BYTES];
        LittleEndian.putInt(out, 0, requestId);
        LittleEndian.putInt(out, 4, (int) subscriptionId);
        out[8] = (byte) kind;
        LittleEndian.putLong(out, 12, value);
        return out;
    }

    /**
     * Decodes the generation of a {@code SEEK_OK}.
     *
     * @param body the body
     * @return the generation that deliveries after the seek carry
     * @throws com.ratchetrelay.client.exception.ConnectionException for a body the C decoder refuses
     */
    public static long seekOkGeneration(byte[] body) {
        if (body.length != SEEK_OK_BYTES) {
            throw FrameCodec.corrupt("SEEK_OK of " + body.length + " bytes");
        }
        return LittleEndian.getUnsignedInt(body, 4);
    }

    /**
     * Encodes a {@code SEEK_OK}. Tests use it to play a server.
     *
     * @return the body
     */
    public static byte[] seekOk(int requestId, long generation, long cursor) {
        byte[] out = new byte[SEEK_OK_BYTES];
        LittleEndian.putInt(out, 0, requestId);
        LittleEndian.putInt(out, 4, (int) generation);
        LittleEndian.putLong(out, 8, cursor);
        return out;
    }

    /** The subscription id of an {@code ACK} or a {@code SEEK}. Tests use it. */
    public static long subscriptionIdOf(byte[] body) {
        return LittleEndian.getUnsignedInt(body, 4);
    }

    /** The generation of an {@code ACK}. Tests use it. */
    public static long ackGeneration(byte[] body) {
        return LittleEndian.getUnsignedInt(body, 8);
    }

    /** The sequence of an {@code ACK}. Tests use it. */
    public static long ackSequence(byte[] body) {
        return LittleEndian.getLong(body, 12);
    }

    /** The kind of a {@code SEEK}. Tests use it. */
    public static int seekKind(byte[] body) {
        return body[8];
    }

    /** The value of a {@code SEEK}. Tests use it. */
    public static long seekValue(byte[] body) {
        return LittleEndian.getLong(body, 12);
    }
}
