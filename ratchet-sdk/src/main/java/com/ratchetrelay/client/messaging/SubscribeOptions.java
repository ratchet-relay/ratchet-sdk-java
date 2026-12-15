package com.ratchetrelay.client.messaging;

import java.util.Objects;

/**
 * The settings of a subscription. Every batch size left unset takes the server default, and the
 * start is {@link SubscribeStart#RESUME} unless set. Made by
 * {@link #builder()}, or {@link #defaults()} for no setting at all. The server caps each value at
 * its own limit.
 *
 * <pre>{@code
 * SubscribeOptions options = SubscribeOptions.builder()
 *     .batchMaxMessages(500)
 *     .build();
 * }</pre>
 */
public final class SubscribeOptions {

    /** Most messages in one batch: the protocol limit. */
    private static final int BATCH_MESSAGES_MAX = 4096;

    private static final SubscribeOptions DEFAULTS = new Builder().build();

    private final int batchMaxMessages;
    private final int batchMaxBytes;
    private final SubscribeStart start;

    private SubscribeOptions(Builder b) {
        this.batchMaxMessages = b.batchMaxMessages;
        this.batchMaxBytes = b.batchMaxBytes;
        this.start = b.start;
    }

    /**
     * Starts a builder.
     *
     * @return a new builder
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * No setting: the server default for each batch size, and {@link SubscribeStart#RESUME}.
     *
     * @return the default options
     */
    public static SubscribeOptions defaults() {
        return DEFAULTS;
    }

    /**
     * The most messages in one batch.
     *
     * @return the count, or 0 for the server default
     */
    public int batchMaxMessages() {
        return batchMaxMessages;
    }

    /**
     * The most bytes in one batch. A message larger than that comes alone.
     *
     * @return the size, or 0 for the server default
     */
    public int batchMaxBytes() {
        return batchMaxBytes;
    }

    /**
     * Where the subscription starts when its name has no usable place.
     *
     * @return the start; {@link SubscribeStart#RESUME} unless set
     */
    public SubscribeStart start() {
        return start;
    }

    @Override
    public String toString() {
        return "SubscribeOptions{batchMaxMessages="
                + batchMaxMessages
                + ", batchMaxBytes="
                + batchMaxBytes
                + ", start="
                + start
                + "}";
    }

    /** Builds {@link SubscribeOptions}. Not thread-safe. */
    public static final class Builder {

        private int batchMaxMessages;
        private int batchMaxBytes;
        private SubscribeStart start = SubscribeStart.RESUME;

        private Builder() {}

        /**
         * Sets the most messages in one batch.
         *
         * @param messages 1 to 4096
         * @return this builder
         * @throws IllegalArgumentException when out of range
         */
        public Builder batchMaxMessages(int messages) {
            if (messages < 1 || messages > BATCH_MESSAGES_MAX) {
                throw new IllegalArgumentException(
                        "batch max messages must be 1 to " + BATCH_MESSAGES_MAX + ": " + messages);
            }

            this.batchMaxMessages = messages;
            return this;
        }

        /**
         * Sets the most bytes in one batch.
         *
         * @param bytes 1 or more
         * @return this builder
         * @throws IllegalArgumentException when not positive
         */
        public Builder batchMaxBytes(int bytes) {
            if (bytes < 1) {
                throw new IllegalArgumentException("batch max bytes must be positive: " + bytes);
            }

            this.batchMaxBytes = bytes;
            return this;
        }

        /**
         * Sets where the subscription starts when its name has no usable place: a name never used,
         * or one whose next message retention deleted. A name with a usable place resumes after its
         * last ack whatever the start. {@link SubscribeStart#EARLIEST} and {@link
         * SubscribeStart#LATEST} skip the messages retention deleted; see {@link SubscribeStart}.
         *
         * @param start the start
         * @return this builder
         * @throws NullPointerException when {@code start} is null
         */
        public Builder start(SubscribeStart start) {
            this.start = Objects.requireNonNull(start, "start");
            return this;
        }

        /**
         * Builds the options.
         *
         * @return the options
         */
        public SubscribeOptions build() {
            return new SubscribeOptions(this);
        }
    }
}
