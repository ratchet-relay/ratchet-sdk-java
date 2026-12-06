package com.ratchetrelay.spring.core;

import io.micrometer.common.KeyValue;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** An observation registry that keeps every stopped context and the thread each one started on. */
public final class RecordingObservations {

    public final ObservationRegistry registry = ObservationRegistry.create();
    public final List<Observation.Context> stopped =
            Collections.synchronizedList(new ArrayList<>());
    public final List<String> startThreads = Collections.synchronizedList(new ArrayList<>());

    public RecordingObservations() {
        registry.observationConfig()
                .observationHandler(
                        new ObservationHandler<Observation.Context>() {
                            @Override
                            public void onStart(Observation.Context context) {
                                startThreads.add(Thread.currentThread().getName());
                            }

                            @Override
                            public void onStop(Observation.Context context) {
                                stopped.add(context);
                            }

                            @Override
                            public boolean supportsContext(Observation.Context context) {
                                return true;
                            }
                        });
    }

    /** The low cardinality tags of a context, by name. */
    public static Map<String, String> low(Observation.Context context) {
        Map<String, String> tags = new TreeMap<>();

        for (KeyValue keyValue : context.getLowCardinalityKeyValues()) {
            tags.put(keyValue.getKey(), keyValue.getValue());
        }

        return tags;
    }

    /** The high cardinality tags of a context, by name. */
    public static Map<String, String> high(Observation.Context context) {
        Map<String, String> tags = new TreeMap<>();

        for (KeyValue keyValue : context.getHighCardinalityKeyValues()) {
            tags.put(keyValue.getKey(), keyValue.getValue());
        }

        return tags;
    }
}
