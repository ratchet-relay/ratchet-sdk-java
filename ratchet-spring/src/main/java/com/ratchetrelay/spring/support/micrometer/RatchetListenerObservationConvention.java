package com.ratchetrelay.spring.support.micrometer;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationConvention;

/**
 * Names and tags the observation of a delivery in a listener container. The default is
 * {@link DefaultRatchetListenerObservationConvention}; extend it to add or change tags.
 */
public interface RatchetListenerObservationConvention
        extends ObservationConvention<RatchetReceiverContext> {

    @Override
    default boolean supportsContext(Observation.Context context) {
        return context instanceof RatchetReceiverContext;
    }

    @Override
    default String getName() {
        return "ratchet.listener";
    }
}
