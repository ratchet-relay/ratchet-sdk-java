package com.ratchetrelay.spring.support.micrometer;

import io.micrometer.common.docs.KeyName;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationConvention;
import io.micrometer.observation.docs.ObservationDocumentation;

/** The observation of a {@code RatchetTemplate} send, and its tag names. */
public enum RatchetTemplateObservation implements ObservationDocumentation {

    /** A send: the conversion of the value and the publish call. */
    TEMPLATE_OBSERVATION {
        @Override
        public Class<? extends ObservationConvention<? extends Observation.Context>>
                getDefaultConvention() {
            return DefaultRatchetTemplateObservationConvention.class;
        }

        @Override
        public String getPrefix() {
            return "ratchet.template";
        }

        @Override
        public KeyName[] getLowCardinalityKeyNames() {
            return TemplateLowCardinalityTags.values();
        }

        @Override
        public KeyName[] getHighCardinalityKeyNames() {
            return TemplateHighCardinalityTags.values();
        }
    };

    /** The tags of metrics and traces. */
    public enum TemplateLowCardinalityTags implements KeyName {

        /** Always {@code ratchet}. */
        MESSAGING_SYSTEM {
            @Override
            public String asString() {
                return "messaging.system";
            }
        },

        /** Always {@code publish}. */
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
        }
    }

    /** The tags of traces only. */
    public enum TemplateHighCardinalityTags implements KeyName {

        /** The message id. */
        MESSAGE_ID {
            @Override
            public String asString() {
                return "messaging.message.id";
            }
        }
    }
}
