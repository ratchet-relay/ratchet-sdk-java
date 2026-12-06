package com.ratchetrelay.spring.support.micrometer;

import com.ratchetrelay.client.messaging.MessageId;
import io.micrometer.observation.Observation;
import java.util.Objects;

/**
 * The context of a {@code RatchetTemplate} send. A plain {@link Observation.Context}: the server has
 * no message headers, so no trace context goes with the message.
 */
public final class RatchetSenderContext extends Observation.Context {

    private final String topic;
    private final MessageId messageId;

    /**
     * The context of one send.
     *
     * @param topic     the topic
     * @param messageId the message id
     */
    public RatchetSenderContext(String topic, MessageId messageId) {
        this.topic = Objects.requireNonNull(topic, "topic");
        this.messageId = Objects.requireNonNull(messageId, "messageId");
    }

    /**
     * The topic.
     *
     * @return the topic
     */
    public String getTopic() {
        return topic;
    }

    /**
     * The message id.
     *
     * @return the message id
     */
    public MessageId getMessageId() {
        return messageId;
    }
}
