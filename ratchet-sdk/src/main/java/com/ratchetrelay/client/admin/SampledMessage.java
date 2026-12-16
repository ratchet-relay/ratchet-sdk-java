package com.ratchetrelay.client.admin;

import com.ratchetrelay.client.internal.impl.Values;
import com.ratchetrelay.client.messaging.MessageId;
import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * One committed message of a topic, read by {@link Topics#sample(String)} to show what a topic
 * holds. Its value is left out when it does not fit the byte budget of the request.
 */
public final class SampledMessage {

    static {
        Values.registerSampledMessage(SampledMessage::new);
    }

    private final long sequence;
    private final Instant commitTime;
    private final MessageId messageId;
    private final byte[] value;
    private final Map<String, byte[]> headers;
    private final long valueSize;
    private final long schemaVersion;

    private SampledMessage(
            long sequence,
            Instant commitTime,
            MessageId messageId,
            byte[] value,
            Map<String, byte[]> headers,
            long valueSize,
            long schemaVersion) {
        this.sequence = sequence;
        this.commitTime = commitTime;
        this.messageId = messageId;
        this.value = value;
        this.headers = headers;
        this.valueSize = valueSize;
        this.schemaVersion = schemaVersion;
    }

    /**
     * The position of the message in the topic.
     *
     * @return the topic sequence
     */
    public long sequence() {
        return sequence;
    }

    /**
     * When the message was committed, to the microsecond.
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
     * @return the value, or empty when it did not fit the byte budget
     */
    public Optional<byte[]> value() {
        return Optional.ofNullable(value);
    }

    /**
     * The headers the publisher sent, also when {@link #value()} is empty: an unmodifiable map in
     * the order sent, that looks names up ignoring ASCII case ({@code get("trace-id")} finds {@code Trace-Id}). It may hold more than 8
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
     * The size of the value, also when {@link #value()} is empty.
     *
     * @return the size in bytes
     */
    public long valueSize() {
        return valueSize;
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

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }

        if (!(o instanceof SampledMessage)) {
            return false;
        }

        SampledMessage other = (SampledMessage) o;
        return sequence == other.sequence
                && valueSize == other.valueSize
                && schemaVersion == other.schemaVersion
                && commitTime.equals(other.commitTime)
                && messageId.equals(other.messageId)
                && Arrays.equals(value, other.value)
                && headers.equals(other.headers);
    }

    @Override
    public int hashCode() {
        return Objects.hash(sequence, commitTime, messageId, valueSize, schemaVersion) * 31
                + Arrays.hashCode(value) * 17
                + headers.hashCode();
    }

    @Override
    public String toString() {
        return "SampledMessage{sequence="
                + sequence
                + ", commitTime="
                + commitTime
                + ", messageId="
                + messageId
                + ", valueSize="
                + valueSize
                + (value == null ? " (omitted)" : "")
                + (headers.isEmpty() ? "" : ", headers=" + headers.size())
                + ", schemaVersion="
                + schemaVersion
                + "}";
    }
}
