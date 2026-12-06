package com.ratchetrelay.spring.support.micrometer;

import com.ratchetrelay.spring.support.micrometer.RatchetTemplateObservation.TemplateHighCardinalityTags;
import com.ratchetrelay.spring.support.micrometer.RatchetTemplateObservation.TemplateLowCardinalityTags;
import io.micrometer.common.KeyValues;

/**
 * The default {@link RatchetTemplateObservationConvention}: the contextual name
 * {@code publish <topic>}; the tags {@code messaging.system}, {@code messaging.operation} and
 * {@code messaging.destination.name}, and the message id on traces.
 */
public class DefaultRatchetTemplateObservationConvention
        implements RatchetTemplateObservationConvention {

    /** The default convention. */
    public DefaultRatchetTemplateObservationConvention() {}

    @Override
    public String getContextualName(RatchetSenderContext context) {
        return "publish " + context.getTopic();
    }

    @Override
    public KeyValues getLowCardinalityKeyValues(RatchetSenderContext context) {
        return KeyValues.of(
                TemplateLowCardinalityTags.MESSAGING_SYSTEM.withValue("ratchet"),
                TemplateLowCardinalityTags.MESSAGING_OPERATION.withValue("publish"),
                TemplateLowCardinalityTags.DESTINATION_NAME.withValue(context.getTopic()));
    }

    @Override
    public KeyValues getHighCardinalityKeyValues(RatchetSenderContext context) {
        return KeyValues.of(
                TemplateHighCardinalityTags.MESSAGE_ID.withValue(
                        context.getMessageId().toString()));
    }
}
