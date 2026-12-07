package com.ratchetrelay.client.internal.protocol;

/**
 * The transaction frames, from {@code src/net/client_txn_frame.c}:
 * <ul>
 * <li>{@code BEGIN}: request id (4), topic length (2), reserved (2), topic.</li>
 * <li>{@code BEGIN_OK}: request id (4), transaction timeout ms (4).</li>
 * <li>{@code COMMIT} and {@code ROLLBACK}: request id (4), transaction id (12, zeros for the open
 * transaction of the connection).</li>
 * <li>{@code COMMIT_OK}: request id (4), log index (8).</li>
 * <li>{@code ROLLBACK_OK}: request id (4).</li>
 * <li>{@code PREPARE}: request id (4).</li>
 * <li>{@code PREPARE_OK}: request id (4), transaction id (12): group id (4), log index (8).</li>
 * </ul>
 */
public final class TxnFrames {

    /** The bytes of a transaction id. */
    public static final int TXN_ID_BYTES = 12;

    private static final int BEGIN_FIXED = 8;
    private static final int BEGIN_OK_BYTES = 8;
    private static final int REF_BYTES = 4 + TXN_ID_BYTES;
    private static final int COMMIT_OK_BYTES = 12;
    private static final int ROLLBACK_OK_BYTES = 4;
    private static final int PREPARE_BYTES = 4;

    private TxnFrames() {}

    /**
     * Encodes a {@code BEGIN}.
     *
     * @param requestId the request id
     * @param topic     a name that passed {@link Names#topicName(String, String)}
     * @return the body
     */
    public static byte[] encodeBegin(int requestId, String topic) {
        byte[] n = Names.bytes(topic);
        byte[] out = new byte[BEGIN_FIXED + n.length];
        LittleEndian.putInt(out, 0, requestId);
        LittleEndian.putShort(out, 4, n.length);
        System.arraycopy(n, 0, out, BEGIN_FIXED, n.length);
        return out;
    }

    /**
     * Reads the topic of a {@code BEGIN} back, without checks. Tests use it to play a server.
     *
     * @param body the body
     * @return the topic name
     */
    public static String decodeBeginTopic(byte[] body) {
        return Names.text(body, BEGIN_FIXED, LittleEndian.getShort(body, 4));
    }

    /**
     * Decodes a {@code BEGIN_OK}.
     *
     * @param body the body
     * @return the transaction timeout in milliseconds (unsigned)
     * @throws com.ratchetrelay.client.exception.ConnectionException for a body the C decoder refuses
     */
    public static long decodeBeginOk(byte[] body) {
        if (body.length != BEGIN_OK_BYTES) {
            throw FrameCodec.corrupt("BEGIN_OK of " + body.length + " bytes");
        }

        return LittleEndian.getUnsignedInt(body, 4);
    }

    /** Encodes a {@code BEGIN_OK}. Tests use it to play a server. */
    public static byte[] encodeBeginOk(int requestId, long timeoutMs) {
        byte[] out = new byte[BEGIN_OK_BYTES];
        LittleEndian.putInt(out, 0, requestId);
        LittleEndian.putInt(out, 4, (int) timeoutMs);
        return out;
    }

    /**
     * Encodes a {@code COMMIT} or {@code ROLLBACK}: the body is the same.
     *
     * @param requestId the request id
     * @param txnId     12 bytes, or {@code null} for the open transaction of the connection
     * @return the body
     */
    public static byte[] encodeRef(int requestId, byte[] txnId) {
        byte[] out = new byte[REF_BYTES];
        LittleEndian.putInt(out, 0, requestId);

        if (txnId != null) {
            if (txnId.length != TXN_ID_BYTES) {
                throw new IllegalArgumentException(
                        "a transaction id has 12 bytes, not " + txnId.length);
            }

            System.arraycopy(txnId, 0, out, 4, TXN_ID_BYTES);
        }

        return out;
    }

    /**
     * The transaction id of a {@code COMMIT} or {@code ROLLBACK}. Tests use it to play a server.
     *
     * @param body the body
     * @return the 12 bytes, all zero for the open transaction
     */
    public static byte[] decodeRef(byte[] body) {
        if (body.length != REF_BYTES) {
            throw FrameCodec.corrupt("COMMIT or ROLLBACK of " + body.length + " bytes");
        }

        byte[] id = new byte[TXN_ID_BYTES];
        System.arraycopy(body, 4, id, 0, TXN_ID_BYTES);
        return id;
    }

    /**
     * Checks a {@code COMMIT_OK}.
     *
     * @param body the body
     * @return the log index of the commit, 0 for a transaction with no message
     * @throws com.ratchetrelay.client.exception.ConnectionException for a body the C decoder refuses
     */
    public static long decodeCommitOk(byte[] body) {
        if (body.length != COMMIT_OK_BYTES) {
            throw FrameCodec.corrupt("COMMIT_OK of " + body.length + " bytes");
        }

        return LittleEndian.getLong(body, 4);
    }

    /** Encodes a {@code COMMIT_OK}. Tests use it to play a server. */
    public static byte[] encodeCommitOk(int requestId, long index) {
        byte[] out = new byte[COMMIT_OK_BYTES];
        LittleEndian.putInt(out, 0, requestId);
        LittleEndian.putLong(out, 4, index);
        return out;
    }

    /**
     * Checks a {@code ROLLBACK_OK}.
     *
     * @param body the body
     * @throws com.ratchetrelay.client.exception.ConnectionException for a body the C decoder refuses
     */
    public static void decodeRollbackOk(byte[] body) {
        if (body.length != ROLLBACK_OK_BYTES) {
            throw FrameCodec.corrupt("ROLLBACK_OK of " + body.length + " bytes");
        }
    }

    /** Encodes a {@code ROLLBACK_OK}. Tests use it to play a server. */
    public static byte[] encodeRollbackOk(int requestId) {
        byte[] out = new byte[ROLLBACK_OK_BYTES];
        LittleEndian.putInt(out, 0, requestId);
        return out;
    }

    /**
     * Encodes a {@code PREPARE}.
     *
     * @param requestId the request id
     * @return the body
     */
    public static byte[] encodePrepare(int requestId) {
        byte[] out = new byte[PREPARE_BYTES];
        LittleEndian.putInt(out, 0, requestId);
        return out;
    }

    /**
     * Decodes a {@code PREPARE_OK}.
     *
     * @param body the body
     * @return the 12 bytes of the transaction id
     * @throws com.ratchetrelay.client.exception.ConnectionException for a body the C decoder refuses
     */
    public static byte[] decodePrepareOk(byte[] body) {
        if (body.length != REF_BYTES) {
            throw FrameCodec.corrupt("PREPARE_OK of " + body.length + " bytes");
        }

        byte[] id = new byte[TXN_ID_BYTES];
        System.arraycopy(body, 4, id, 0, TXN_ID_BYTES);
        return id;
    }

    /** Encodes a {@code PREPARE_OK}. Tests use it to play a server. */
    public static byte[] encodePrepareOk(int requestId, byte[] txnId) {
        return encodeRef(requestId, txnId);
    }
}
