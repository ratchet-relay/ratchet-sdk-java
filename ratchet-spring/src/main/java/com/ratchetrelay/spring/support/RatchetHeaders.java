package com.ratchetrelay.spring.support;

/**
 * The names of the headers a {@link RatchetMessageConverter} puts on the spring-messaging
 * {@code Message} of a delivery. A listener method reads one with
 * {@code @Header(RatchetHeaders.SEQUENCE) long sequence}.
 */
public final class RatchetHeaders {

    /** The topic ({@code String}). */
    public static final String TOPIC = "ratchet_topic";

    /** The subscription name ({@code String}). */
    public static final String SUBSCRIPTION = "ratchet_subscription";

    /** The message id ({@code com.ratchetrelay.client.messaging.MessageId}). */
    public static final String MESSAGE_ID = "ratchet_messageId";

    /** The topic sequence ({@code Long}). */
    public static final String SEQUENCE = "ratchet_sequence";

    /** The commit time ({@code java.time.Instant}). */
    public static final String COMMIT_TIME = "ratchet_commitTime";

    /** The schema version an extension stamped, 0 for none ({@code Long}). */
    public static final String SCHEMA_VERSION = "ratchet_schemaVersion";

    /** Whether the message may have been delivered before ({@code Boolean}). */
    public static final String REDELIVERED = "ratchet_redelivered";

    /** Whether the message is the first of its transaction ({@code Boolean}). */
    public static final String TRANSACTION_START = "ratchet_transactionStart";

    /** Whether the message is the last of its transaction ({@code Boolean}). */
    public static final String TRANSACTION_END = "ratchet_transactionEnd";

    /**
     * The {@code com.ratchetrelay.spring.listener.Acknowledgment} of the batch; only with the
     * {@code MANUAL} ack mode.
     */
    public static final String ACKNOWLEDGMENT = "ratchet_acknowledgment";

    private RatchetHeaders() {
    }
}
