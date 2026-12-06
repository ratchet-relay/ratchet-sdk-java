package com.ratchetrelay.spring.support.micrometer;

import io.micrometer.common.docs.KeyName;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationConvention;
import io.micrometer.observation.docs.ObservationDocumentation;

/** The observation of a listener container's handling of one delivery, and its tag names. */
public enum RatchetListenerObservation implements ObservationDocumentation {

    /** The handling of one delivery: the listener calls and the error handler's. */
    LISTENER_OBSERVATION {
        @Override
        public Class<? extends ObservationConvention<? extends Observation.Context>>
                getDefaultConvention() {
            return DefaultRatchetListenerObservationConvention.class;
        }

        @Override
        public String getPrefix() {
            return "ratchet.listener";
        }

        @Override
        public KeyName[] getLowCardinalityKeyNames() {
            return ListenerLowCardinalityTags.values();
        }

        @Override
        public KeyName[] getHighCardinalityKeyNames() {
            return ListenerHighCardinalityTags.values();
        }
    };

    /** The tags of metrics and traces. */
    public enum ListenerLowCardinalityTags implements KeyName {

        /** Always {@code ratchet}. */
        MESSAGING_SYSTEM {
            @Override
            public String asString() {
                return "messaging.system";
            }
        },

        /** Always {@code process}. */
        MESSAGING_OPERATION {
            @Override
            public String asString() {
                return "messaging.operation";
            }
        },

        /** The topic. */
        DESTINATION_NAME {
            @Override
            public String asString() {
                return "messaging.destination.name";
            }
        },

        /** The subscription name. */
        SUBSCRIPTION {
            @Override
            public String asString() {
                return "ratchet.subscription";
            }
        },

        /** The id of the listener container. */
        LISTENER_ID {
            @Override
            public String asString() {
                return "ratchet.listener.id";
            }
        }
    }

    /** The tags of traces only. */
    public enum ListenerHighCardinalityTags implements KeyName {

        /** The message id of the delivery. */
        MESSAGE_ID {
            @Override
            public String asString() {
                return "messaging.message.id";
            }
        },

        /** The sequence of the delivery in its topic. */
        SEQUENCE {
            @Override
            public String asString() {
                return "ratchet.sequence";
            }
        }
    }
}
