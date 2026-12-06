package com.ratchetrelay.spring.support.micrometer;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationConvention;

/**
 * Names and tags the observation of a {@code RatchetTemplate} send. The default is
 * {@link DefaultRatchetTemplateObservationConvention}; extend it to add or change tags.
 */
public interface RatchetTemplateObservationConvention
        extends ObservationConvention<RatchetSenderContext> {

    @Override
    default boolean supportsContext(Observation.Context context) {
        return context instanceof RatchetSenderContext;
    }

    @Override
    default String getName() {
        return "ratchet.template";
    }
}
