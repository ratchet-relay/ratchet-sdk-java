package com.ratchetrelay.client.messaging;

import com.ratchetrelay.client.internal.impl.Values;
import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.Objects;

/**
 * One message delivered to a subscription, as part of a {@link Batch}.
 */
public final class IncomingMessage {

    static {
        Values.registerDelivery(IncomingMessage::new);
    }

    private final long sequence;
    private final Instant commitTime;
    private final MessageId messageId;
    private final byte[] value;
    private final Map<String, byte[]> headers;
    private final long schemaVersion;
    private final boolean redelivered;
    private final boolean transactionStart;
    private final boolean transactionEnd;

    private IncomingMessage(
            long sequence,
            Instant commitTime,
            MessageId messageId,
            byte[] value,
            Map<String, byte[]> headers,
            long schemaVersion,
            boolean redelivered,
            boolean transactionStart,
            boolean transactionEnd) {
        this.sequence = sequence;
        this.commitTime = commitTime;
        this.messageId = messageId;
        this.value = value;
        this.headers = headers;
        this.schemaVersion = schemaVersion;
        this.redelivered = redelivered;
        this.transactionStart = transactionStart;
        this.transactionEnd = transactionEnd;
    }

    /**
     * The position of the message in the topic: rising, without gaps inside a batch.
     *
     * @return the topic sequence
     */
    public long sequence() {
        return sequence;
    }

    /**
     * When the message was committed, to the microsecond. Messages of one transaction share it.
     *
     * @return the commit time
     */
    public Instant commitTime() {
        return commitTime;
    }

    /**
     * The id the publisher gave the message.
     *
     * @return the id
     */
    public MessageId messageId() {
        return messageId;
    }

    /**
     * The value. The array is the SDK's own, not a copy.
     *
     * @return the value
     */
    public byte[] value() {
        return value;
    }

    /**
     * The headers the publisher sent: an unmodifiable map in the order sent, that looks names up
     * ignoring ASCII case ({@code get("trace-id")} finds {@code Trace-Id}). It may hold more than 8
     * headers and names that start with {@code rr.}, which the broker may add. A message stored
     * before the server refused repeated names may repeat one: the map keeps its first value. Its
     * {@code equals} compares names without case and values by content, so it is not symmetric with
     * the {@code equals} of a map that compares otherwise.
     *
     * @return the headers, empty for none; the values are the SDK's own arrays, not copies
     */
    public Map<String, byte[]> headers() {
        return headers;
    }

    /**
     * The schema version an extension stamped on the message, such as the {@code rr_protobuf}
     * version it was valid under.
     *
     * @return the version, 0 for none
     */
    public long schemaVersion() {
        return schemaVersion;
    }

    /**
     * Whether the message may have been delivered before: after a reconnect, a seek back, or a
     * consumer that took over. A hint, not a guarantee: the server remembers what it sent per node,
     * so a repeat after the subscription moved to another node is not marked. The server marks each
     * message of a batch on its own; a server older than ratchet-server {@code 9fe9e03} (2026-12-15)
     * marks none, so there this is always {@code false}. Handle messages idempotently, by
     * {@link #messageId()} or {@link #sequence()}.
     *
     * @return {@code true} when it may be a repeat
     */
    public boolean isRedelivered() {
        return redelivered;
    }

    /**
     * Whether this is the first message of its transaction. A message published alone is both first
     * and last.
     *
     * @return {@code true} for the first
     */
    public boolean isTransactionStart() {
        return transactionStart;
    }

    /**
     * Whether this is the last message of its transaction, as far as the server could tell when it
     * built the batch.
     *
     * @return {@code true} for the last
     */
    public boolean isTransactionEnd() {
        return transactionEnd;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }

        if (!(o instanceof IncomingMessage)) {
            return false;
        }

        IncomingMessage other = (IncomingMessage) o;
        return sequence == other.sequence
                && schemaVersion == other.schemaVersion
                && redelivered == other.redelivered
                && transactionStart == other.transactionStart
                && transactionEnd == other.transactionEnd
                && commitTime.equals(other.commitTime)
                && messageId.equals(other.messageId)
                && Arrays.equals(value, other.value)
                && headers.equals(other.headers);
    }

    @Override
    public int hashCode() {
        return Objects.hash(
                                sequence,
                                commitTime,
                                messageId,
                                schemaVersion,
                                redelivered,
                                transactionStart,
                                transactionEnd)
                        * 31
                + Arrays.hashCode(value) * 17
                + headers.hashCode();
    }

    @Override
    public String toString() {
        return "IncomingMessage{sequence="
                + sequence
                + ", commitTime="
                + commitTime
                + ", messageId="
                + messageId
                + ", "
                + value.length
                + " bytes"
                + (headers.isEmpty() ? "" : ", headers=" + headers.size())
                + (schemaVersion != 0 ? ", schemaVersion=" + schemaVersion : "")
                + (redelivered ? ", redelivered" : "")
                + (transactionStart ? ", txnStart" : "")
                + (transactionEnd ? ", txnEnd" : "")
                + "}";
    }
}
