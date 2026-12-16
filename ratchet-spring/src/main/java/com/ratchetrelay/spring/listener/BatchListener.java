package com.ratchetrelay.spring.listener;

import com.ratchetrelay.client.messaging.IncomingMessage;
import java.util.List;

/**
 * A listener called once per batch, for a container made in code. Give it to
 * {@link RatchetListenerContainer#setupMessageListener(Object)}.
 */
@FunctionalInterface
public interface BatchListener {

    /**
     * Handles one batch. An exception goes to the container's error handler, which retries the whole
     * batch.
     *
     * @param deliveries     the deliveries, in sequence order
     * @param acknowledgment acks the batch; {@code null} unless the ack mode is {@link AckMode#MANUAL}
     */
    void onBatch(List<IncomingMessage> deliveries, Acknowledgment acknowledgment);
}
