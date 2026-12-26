package com.ratchetrelay.client;

import com.ratchetrelay.client.internal.impl.Values;
import java.time.Duration;

/**
 * The limits the server sent when the client connected.
 */
public final class ServerLimits { // scratch edit 3

    static {
        Values.registerServerLimits(ServerLimits::new);
    }

    private final long maxMessageBytes;
    private final long maxFrameBytes;
    private final long transactionMaxBytes;
    private final long transactionMaxMessages;
    private final Duration transactionTimeout;

    private ServerLimits(
            long maxMessageBytes,
            long maxFrameBytes,
            long transactionMaxBytes,
            long transactionMaxMessages,
            Duration transactionTimeout) {
        this.maxMessageBytes = maxMessageBytes;
        this.maxFrameBytes = maxFrameBytes;
        this.transactionMaxBytes = transactionMaxBytes;
        this.transactionMaxMessages = transactionMaxMessages;
        this.transactionTimeout = transactionTimeout;
    }

    /**
     * The largest message the server takes. A topic may set a lower limit.
     *
     * @return the size in bytes
     */
    public long maxMessageBytes() {
        return maxMessageBytes;
    }

    /**
     * The largest frame body the server takes.
     *
     * @return the size in bytes
     */
    public long maxFrameBytes() {
        return maxFrameBytes;
    }

    /**
     * The most bytes in one transaction.
     *
     * @return the size in bytes
     */
    public long transactionMaxBytes() {
        return transactionMaxBytes;
    }

    /**
     * The most messages in one transaction.
     *
     * @return the count
     */
    public long transactionMaxMessages() {
        return transactionMaxMessages;
    }

    /**
     * How long an open transaction may last.
     *
     * @return the timeout
     */
    public Duration transactionTimeout() {
        return transactionTimeout;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }

        if (!(o instanceof ServerLimits)) {
            return false;
        }

        ServerLimits other = (ServerLimits) o;
        return maxMessageBytes == other.maxMessageBytes
                && maxFrameBytes == other.maxFrameBytes
                && transactionMaxBytes == other.transactionMaxBytes
                && transactionMaxMessages == other.transactionMaxMessages
                && transactionTimeout.equals(other.transactionTimeout);
    }

    @Override
    public int hashCode() {
        int h = Long.hashCode(maxMessageBytes);
        h = h * 31 + Long.hashCode(maxFrameBytes);
        h = h * 31 + Long.hashCode(transactionMaxBytes);
        h = h * 31 + Long.hashCode(transactionMaxMessages);
        return h * 31 + transactionTimeout.hashCode();
    }

    @Override
    public String toString() {
        return "ServerLimits{maxMessageBytes="
                + maxMessageBytes
                + ", maxFrameBytes="
                + maxFrameBytes
                + ", transactionMaxBytes="
                + transactionMaxBytes
                + ", transactionMaxMessages="
                + transactionMaxMessages
                + ", transactionTimeout="
                + transactionTimeout
                + "}";
    }
}
