package com.ratchetrelay.spring.listener;

import com.ratchetrelay.client.messaging.IncomingMessage;

/**
 * A listener called once per delivery, for a container made in code. Give it to
 * {@link RatchetListenerContainer#setupMessageListener(Object)}.
 */
@FunctionalInterface
public interface DeliveryListener {

    /**
     * Handles one delivery. An exception goes to the container's error handler.
     *
     * @param delivery the delivery
     */
    void onDelivery(IncomingMessage delivery);
}
