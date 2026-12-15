package com.ratchetrelay.client.internal.protocol;

/**
 * {@code SERVER_HELLO}: version (2), reserved (2), capabilities (4), session id (8), max message
 * (4), max frame body (4), transaction max bytes (4), transaction max messages (4), transaction
 * timeout ms (4), max in flight (4). The unsigned 32-bit fields are kept as {@code long}.
 */
public final class ServerHello {

    private final int version;
    private final int capabilities;
    private final long sessionId;
    private final long maxMessageBytes;
    private final long maxFrameBytes;
    private final long transactionMaxBytes;
    private final long transactionMaxMessages;
    private final long transactionTimeoutMillis;
    private final long maxInFlight;

    /**
     * Makes a hello. Tests use it to play a server.
     *
     * @param version                  the client protocol version
     * @param capabilities             the capability bits
     * @param sessionId                the session id, also the producer id
     * @param maxMessageBytes          the largest message
     * @param maxFrameBytes            the largest body of a client frame
     * @param transactionMaxBytes      the most bytes in a transaction
     * @param transactionMaxMessages   the most messages in a transaction
     * @param transactionTimeoutMillis the transaction timeout in milliseconds
     * @param maxInFlight              the requests a client may send before it reads a reply
     */
    public ServerHello(
            int version,
            int capabilities,
            long sessionId,
            long maxMessageBytes,
            long maxFrameBytes,
            long transactionMaxBytes,
            long transactionMaxMessages,
            long transactionTimeoutMillis,
            long maxInFlight) {
        this.version = version;
        this.capabilities = capabilities;
        this.sessionId = sessionId;
        this.maxMessageBytes = maxMessageBytes;
        this.maxFrameBytes = maxFrameBytes;
        this.transactionMaxBytes = transactionMaxBytes;
        this.transactionMaxMessages = transactionMaxMessages;
        this.transactionTimeoutMillis = transactionTimeoutMillis;
        this.maxInFlight = maxInFlight;
    }

    /**
     * Decodes a body.
     *
     * @param body the body
     * @return the hello
     * @throws com.ratchetrelay.client.exception.ConnectionException for a wrong length or a reserved
     *                                                                field that is not zero
     */
    public static ServerHello decode(byte[] body) {
        if (body.length != Protocol.SERVER_HELLO_BYTES) {
            throw FrameCodec.corrupt("SERVER_HELLO of " + body.length + " bytes");
        }

        if (LittleEndian.getShort(body, 2) != 0) {
            throw FrameCodec.corrupt("SERVER_HELLO reserved bytes are not zero");
        }

        return new ServerHello(
                LittleEndian.getShort(body, 0),
                LittleEndian.getInt(body, 4),
                LittleEndian.getLong(body, 8),
                LittleEndian.getUnsignedInt(body, 16),
                LittleEndian.getUnsignedInt(body, 20),
                LittleEndian.getUnsignedInt(body, 24),
                LittleEndian.getUnsignedInt(body, 28),
                LittleEndian.getUnsignedInt(body, 32),
                LittleEndian.getUnsignedInt(body, 36));
    }

    /**
     * Encodes the body. Tests use it to play a server.
     *
     * @return the body
     */
    public byte[] encode() {
        byte[] out = new byte[Protocol.SERVER_HELLO_BYTES];
        LittleEndian.putShort(out, 0, version);
        LittleEndian.putInt(out, 4, capabilities);
        LittleEndian.putLong(out, 8, sessionId);
        LittleEndian.putInt(out, 16, (int) maxMessageBytes);
        LittleEndian.putInt(out, 20, (int) maxFrameBytes);
        LittleEndian.putInt(out, 24, (int) transactionMaxBytes);
        LittleEndian.putInt(out, 28, (int) transactionMaxMessages);
        LittleEndian.putInt(out, 32, (int) transactionTimeoutMillis);
        LittleEndian.putInt(out, 36, (int) maxInFlight);
        return out;
    }

    public int version() {
        return version;
    }

    public int capabilities() {
        return capabilities;
    }

    public long sessionId() {
        return sessionId;
    }

    public long maxMessageBytes() {
        return maxMessageBytes;
    }

    public long maxFrameBytes() {
        return maxFrameBytes;
    }

    public long transactionMaxBytes() {
        return transactionMaxBytes;
    }

    public long transactionMaxMessages() {
        return transactionMaxMessages;
    }

    public long transactionTimeoutMillis() {
        return transactionTimeoutMillis;
    }

    public long maxInFlight() {
        return maxInFlight;
    }
}
