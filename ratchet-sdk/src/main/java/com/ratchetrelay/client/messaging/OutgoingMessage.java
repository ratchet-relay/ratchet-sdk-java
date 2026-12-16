package com.ratchetrelay.client.messaging;

import java.util.Arrays;
import java.util.Objects;

/**
 * A message to publish: an id and a value. The value is any bytes; the application serializes it.
 * The array is kept as given, not copied: do not change it until the publish returns. Headers come
 * later.
 */
public final class OutgoingMessage {

    private final MessageId id;
    private final byte[] value;

    private OutgoingMessage(MessageId id, byte[] value) {
        this.id = id;
        this.value = value;
    }

    /**
     * Makes a message.
     *
     * @param id    the id, which the server uses to drop a message it already has
     * @param value the value, possibly empty; kept, not copied
     * @return the message
     */
    public static OutgoingMessage of(MessageId id, byte[] value) {
        return new OutgoingMessage(
                Objects.requireNonNull(id, "id"), Objects.requireNonNull(value, "value"));
    }

    /**
     * The id.
     *
     * @return the id
     */
    public MessageId id() {
        return id;
    }

    /**
     * The value.
     *
     * @return the array given to {@link #of(MessageId, byte[])}, not a copy
     */
    public byte[] value() {
        return value;
    }

    /** Equal when the ids are equal and the values hold the same bytes. */
    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }

        if (!(o instanceof OutgoingMessage)) {
            return false;
        }

        OutgoingMessage other = (OutgoingMessage) o;
        return id.equals(other.id) && Arrays.equals(value, other.value);
    }

    @Override
    public int hashCode() {
        return id.hashCode() * 31 + Arrays.hashCode(value);
    }

    /** The id and the size of the value; never the value itself. */
    @Override
    public String toString() {
        return "OutgoingMessage{id=" + id + ", value=" + value.length + " bytes}";
    }
}
