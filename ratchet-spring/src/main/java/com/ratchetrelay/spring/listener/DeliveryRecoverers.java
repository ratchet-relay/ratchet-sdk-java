package com.ratchetrelay.spring.listener;

import com.ratchetrelay.client.messaging.IncomingMessage;
import org.springframework.core.log.LogAccessor;

/**
 * The provided {@link DeliveryRecoverer}s besides {@link DeadLetterPublishingRecoverer}.
 */
public final class DeliveryRecoverers {

    private static final LogAccessor LOG = new LogAccessor(DeliveryRecoverers.class);

    /**
     * Stops the container without acking: the batch comes again at the next start, and the listener
     * health is {@code DOWN} meanwhile. The default.
     */
    public static final DeliveryRecoverer STOP = failure -> ErrorDecision.STOP;

    /**
     * Logs each delivery at ERROR (topic, subscription, sequence, message id, exception) and skips it.
     */
    public static final DeliveryRecoverer SKIP =
            failure -> {
                RatchetListenerContainer container = failure.container();

                for (IncomingMessage delivery : failure.deliveries()) {
                    LOG.error(
                            failure.exception(),
                            () ->
                                    "Skipped a delivery after "
                                            + failure.attempts()
                                            + (failure.attempts() == 1 ? " attempt" : " attempts")
                                            + ": topic "
                                            + container.getTopic()
                                            + ", subscription "
                                            + container.getSubscription()
                                            + ", sequence "
                                            + delivery.sequence()
                                            + ", message id "
                                            + delivery.messageId());
                }

                return ErrorDecision.SKIP;
            };

    private DeliveryRecoverers() {}
}
