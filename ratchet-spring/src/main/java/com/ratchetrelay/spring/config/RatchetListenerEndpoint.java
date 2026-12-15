package com.ratchetrelay.spring.config;

import com.ratchetrelay.client.messaging.SubscribeStart;
import com.ratchetrelay.spring.listener.AckMode;
import com.ratchetrelay.spring.listener.RatchetListenerContainer;
import com.ratchetrelay.spring.support.RatchetMessageConverter;

/**
 * What a {@link RatchetListenerContainerFactory} needs to make a container. A
 * {@code null} setting takes the factory's.
 *
 * @see MethodRatchetListenerEndpoint
 */
public interface RatchetListenerEndpoint {

    /**
     * The container id.
     *
     * @return the id, or {@code null} for {@code topic/subscription}
     */
    String getId();

    /**
     * The topic.
     *
     * @return the topic name
     */
    String getTopic();

    /**
     * The subscription name.
     *
     * @return the name
     */
    String getSubscription();

    /**
     * Whether the container starts with the context.
     *
     * @return the setting, or {@code null} for the factory's
     */
    Boolean getAutoStartup();

    /**
     * Whether the listener takes whole batches.
     *
     * @return the setting, or {@code null} for the factory's
     */
    Boolean getBatchListener();

    /**
     * When the container acks.
     *
     * @return the ack mode, or {@code null} for the factory's
     */
    AckMode getAckMode();

    /**
     * How many deliveries of a batch are handled at once.
     *
     * @return the count, or {@code null} for the factory's
     */
    Integer getDeliveryConcurrency();

    /**
     * The most messages in one batch.
     *
     * @return the count, or {@code null} for the factory's
     */
    Integer getBatchMaxMessages();

    /**
     * The most bytes in one batch.
     *
     * @return the size, or {@code null} for the factory's
     */
    Integer getBatchMaxBytes();

    /**
     * Where the subscription starts when its name has no usable place.
     *
     * @return the start, or {@code null} for the factory's (what this default returns)
     */
    default SubscribeStart getStart() {
        return null;
    }

    /**
     * Gives the container its listener, through
     * {@link RatchetListenerContainer#setupMessageListener(Object)}.
     *
     * @param container the container
     * @param converter the converter of deliveries to messages, or {@code null} for the default
     */
    void setupListenerContainer(
            RatchetListenerContainer container, RatchetMessageConverter converter);
}
