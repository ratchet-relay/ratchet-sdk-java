package com.ratchetrelay.client.messaging;

import com.ratchetrelay.client.internal.protocol.HeaderBlock;
import com.ratchetrelay.client.internal.protocol.HeaderMap;
import java.util.Arrays;
import java.util.Map;
import java.util.Objects;

/**
 * A message to publish: an id, a value and headers. The value is any bytes; the application
 * serializes it. The value and the header values are kept as given, not copied: do not change them
 * until the publish returns.
 */
public final class OutgoingMessage {

    private final MessageId id;
    private final byte[] value;
    private final HeaderMap headers;

    private OutgoingMessage(MessageId id, byte[] value, HeaderMap headers) {
        this.id = id;
        this.value = value;
        this.headers = headers;
    }

    /**
     * Makes a message without headers.
     *
     * @param id    the id, which the server uses to drop a message it already has
     * @param value the value, possibly empty; kept, not copied
     * @return the message
     */
    public static OutgoingMessage of(MessageId id, byte[] value) {
        return new OutgoingMessage(
                Objects.requireNonNull(id, "id"),
                Objects.requireNonNull(value, "value"),
                HeaderMap.EMPTY);
    }

    /**
     * Makes a message with headers, checked against the rules of the server here, so a header it
     * would refuse is never sent. A message carries at most 8 headers. A name is 1 to 32 characters
     * of {@code [A-Za-z0-9._-]} and does not start with {@code rr.} in any case (those names are
     * kept for the broker). Names compare without case: {@code Trace-Id} and {@code trace-id} are
     * the same name, so a message cannot carry both. Write names in lower case: the server delivers
     * them as sent. A value is 0 to 512 bytes.
     *
     * <p>The headers are sent in the map's iteration order: a {@code LinkedHashMap} keeps the order
     * it was filled in, {@code Map.of} has none. The map is copied; the values are kept,
     * not copied. Header bytes count in the frame, not against the topic's maximum message size.
     *
     * @param id      the id, which the server uses to drop a message it already has
     * @param value   the value, possibly empty; kept, not copied
     * @param headers header names and values, possibly empty
     * @return the message
     * @throws IllegalArgumentException for more than 8 headers, a name that breaks the rules above
     *                                  or repeats another in any case, a value above 512 bytes, or a
     *                                  null name or value
     */
    public static OutgoingMessage of(MessageId id, byte[] value, Map<String, byte[]> headers) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(value, "value");
        return new OutgoingMessage(
                id, value, HeaderBlock.checkOutgoing(Objects.requireNonNull(headers, "headers")));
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
     * @return the array given to {@code of}, not a copy
     */
    public byte[] value() {
        return value;
    }

    /**
     * The headers: an unmodifiable map in the order given to {@code of}, that looks names up
     * ignoring ASCII case ({@code get("trace-id")} finds {@code Trace-Id}). Its {@code equals}
     * compares names without case and values by content, so it is not symmetric with the {@code
     * equals} of a map that compares otherwise.
     *
     * @return the headers, empty for none; the values are the arrays given, not copies
     */
    public Map<String, byte[]> headers() {
        return headers;
    }

    /** Equal when the ids are equal and the values and headers hold the same bytes. */
    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }

        if (!(o instanceof OutgoingMessage)) {
            return false;
        }

        OutgoingMessage other = (OutgoingMessage) o;
        return id.equals(other.id)
                && Arrays.equals(value, other.value)
                && headers.equals(other.headers);
    }

    @Override
    public int hashCode() {
        return (id.hashCode() * 31 + Arrays.hashCode(value)) * 31 + headers.hashCode();
    }

    /** The id, the size of the value and the number of headers; never a value. */
    @Override
    public String toString() {
        return "OutgoingMessage{id="
                + id
                + ", value="
                + value.length
                + " bytes"
                + (headers.isEmpty() ? "" : ", headers=" + headers.size())
                + "}";
    }
}
