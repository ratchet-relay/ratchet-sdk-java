package com.ratchetrelay.client.admin;

import com.ratchetrelay.client.internal.impl.Values;
import com.ratchetrelay.client.messaging.MessageId;
import java.time.Instant;
import java.util.Arrays;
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
    private final long valueSize;
    private final long schemaVersion;

    private SampledMessage(
            long sequence,
            Instant commitTime,
            MessageId messageId,
            byte[] value,
            long valueSize,
            long schemaVersion) {
        this.sequence = sequence;
        this.commitTime = commitTime;
        this.messageId = messageId;
        this.value = value;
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
                && Arrays.equals(value, other.value);
    }

    @Override
    public int hashCode() {
        return Objects.hash(sequence, commitTime, messageId, valueSize, schemaVersion) * 31
                + Arrays.hashCode(value);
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
                + ", schemaVersion="
                + schemaVersion
                + "}";
    }
}
