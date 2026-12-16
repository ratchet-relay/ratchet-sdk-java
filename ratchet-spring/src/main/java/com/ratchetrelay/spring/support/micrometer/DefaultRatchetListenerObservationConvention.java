package com.ratchetrelay.spring.support.micrometer;

import com.ratchetrelay.client.messaging.IncomingMessage;
import com.ratchetrelay.spring.support.micrometer.RatchetListenerObservation.ListenerHighCardinalityTags;
import com.ratchetrelay.spring.support.micrometer.RatchetListenerObservation.ListenerLowCardinalityTags;
import io.micrometer.common.KeyValues;

/**
 * The default {@link RatchetListenerObservationConvention}: the contextual name
 * {@code process <topic>}; the tags {@code messaging.system}, {@code messaging.operation},
 * {@code messaging.destination.name}, {@code ratchet.subscription} and {@code ratchet.listener.id},
 * and the message id and sequence on traces.
 */
public class DefaultRatchetListenerObservationConvention
        implements RatchetListenerObservationConvention {

    /** The default convention. */
    public DefaultRatchetListenerObservationConvention() {}

    @Override
    public String getContextualName(RatchetReceiverContext context) {
        return "process " + context.getTopic();
    }

    @Override
    public KeyValues getLowCardinalityKeyValues(RatchetReceiverContext context) {
        return KeyValues.of(
                ListenerLowCardinalityTags.MESSAGING_SYSTEM.withValue("ratchet"),
                ListenerLowCardinalityTags.MESSAGING_OPERATION.withValue("process"),
                ListenerLowCardinalityTags.DESTINATION_NAME.withValue(context.getTopic()),
                ListenerLowCardinalityTags.SUBSCRIPTION.withValue(context.getSubscription()),
                ListenerLowCardinalityTags.LISTENER_ID.withValue(context.getListenerId()));
    }

    @Override
    public KeyValues getHighCardinalityKeyValues(RatchetReceiverContext context) {
        IncomingMessage delivery = context.getDelivery();
        return KeyValues.of(
                ListenerHighCardinalityTags.MESSAGE_ID.withValue(delivery.messageId().toString()),
                ListenerHighCardinalityTags.SEQUENCE.withValue(
                        Long.toUnsignedString(delivery.sequence())));
    }
}
