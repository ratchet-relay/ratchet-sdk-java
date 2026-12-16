package com.ratchetrelay.spring.support.micrometer;

import com.ratchetrelay.client.messaging.IncomingMessage;
import io.micrometer.observation.Observation;
import java.util.Objects;

/**
 * The context of one delivery in a listener container. A plain {@link Observation.Context}: the
 * server has no message headers, so the trace of the send does not reach it.
 */
public final class RatchetReceiverContext extends Observation.Context {

    private final String topic;
    private final String subscription;
    private final String listenerId;
    private final IncomingMessage delivery;

    /**
     * The context of one delivery.
     *
     * @param topic        the topic
     * @param subscription the subscription name
     * @param listenerId   the id of the listener container
     * @param delivery     the delivery
     */
    public RatchetReceiverContext(
            String topic, String subscription, String listenerId, IncomingMessage delivery) {
        this.topic = Objects.requireNonNull(topic, "topic");
        this.subscription = Objects.requireNonNull(subscription, "subscription");
        this.listenerId = Objects.requireNonNull(listenerId, "listenerId");
        this.delivery = Objects.requireNonNull(delivery, "delivery");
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
     * The subscription name.
     *
     * @return the subscription
     */
    public String getSubscription() {
        return subscription;
    }

    /**
     * The id of the listener container.
     *
     * @return the id
     */
    public String getListenerId() {
        return listenerId;
    }

    /**
     * The delivery.
     *
     * @return the delivery
     */
    public IncomingMessage getDelivery() {
        return delivery;
    }
}
