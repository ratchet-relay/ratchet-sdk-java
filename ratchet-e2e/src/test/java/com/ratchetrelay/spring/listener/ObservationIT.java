package com.ratchetrelay.spring.listener;

import static org.assertj.core.api.Assertions.assertThat;

import com.ratchetrelay.client.RatchetClient;
import com.ratchetrelay.client.admin.AclAction;
import com.ratchetrelay.client.admin.AclChange;
import com.ratchetrelay.client.admin.TopicOptions;
import com.ratchetrelay.client.messaging.MessageId;
import com.ratchetrelay.e2e.RequiresRrd;
import com.ratchetrelay.spring.annotation.EnableRatchet;
import com.ratchetrelay.spring.annotation.RatchetListener;
import com.ratchetrelay.spring.config.RatchetListenerContainerFactory;
import com.ratchetrelay.spring.core.DefaultRatchetSessionFactory;
import com.ratchetrelay.spring.core.RatchetTemplate;
import com.ratchetrelay.spring.core.RecordingObservations;
import com.ratchetrelay.spring.core.Wait;
import com.ratchetrelay.spring.support.micrometer.RatchetReceiverContext;
import com.ratchetrelay.spring.support.micrometer.RatchetSenderContext;
import com.ratchetrelay.test.LocalRrd;
import io.micrometer.observation.Observation;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Observations of a template send and its delivery, in plain Spring, against a real {@code rrd}. */
@RequiresRrd
class ObservationIT {

    private static final String TOPIC = "it-observed";

    private static LocalRrd rrd;
    private static RatchetClient client;

    static final RecordingObservations OBSERVATIONS = new RecordingObservations();
    static final List<String> SEEN = Collections.synchronizedList(new ArrayList<>());

    @BeforeAll
    static void start() throws Exception {
        rrd = LocalRrd.start();
        client =
                RatchetClient.builder().node(rrd.address().toString()).tls(rrd.clientTls()).build();
        client.admin()
                .acls()
                .change(
                        AclChange.from(client.admin().acls().list())
                                .grant(
                                        LocalRrd.CLIENT_ID,
                                        TOPIC,
                                        AclAction.PUBLISH,
                                        AclAction.CONSUME));
        client.admin().topics().create(TOPIC, TopicOptions.defaults());
    }

    @AfterAll
    static void stop() throws Exception {
        if (client != null) {
            client.close();
        }

        if (rrd != null) {
            rrd.close();
        }
    }

    @Configuration
    @EnableRatchet
    static class Infrastructure {
        @Bean
        RatchetListenerContainerFactory ratchetListenerContainerFactory() {
            RatchetListenerContainerFactory factory = new RatchetListenerContainerFactory();
            factory.setClient(client);
            factory.setObservationRegistry(OBSERVATIONS.registry);
            factory.getContainerProperties().setObservationEnabled(true);
            factory.getContainerProperties().setShutdownTimeout(Duration.ofSeconds(5));
            return factory;
        }

        @Bean
        RatchetTemplate ratchetTemplate() {
            RatchetTemplate template =
                    new RatchetTemplate(new DefaultRatchetSessionFactory(client));
            template.setObservationEnabled(true);
            template.setObservationRegistry(OBSERVATIONS.registry);
            return template;
        }

        @Bean
        Listener listener() {
            return new Listener();
        }
    }

    static class Listener {
        @RatchetListener(id = "observed", topic = TOPIC, subscription = "billing")
        void onValue(String value) {
            SEEN.add(value);
        }
    }

    @Test
    void aSendAndItsDeliveryAreEachObserved() {
        try (AnnotationConfigApplicationContext context =
                new AnnotationConfigApplicationContext(Infrastructure.class)) {
            MessageId id = MessageId.random();
            context.getBean(RatchetTemplate.class).send(TOPIC, id, "hello");
            Wait.until(() -> OBSERVATIONS.stopped.size() == 2, "two observations");
            assertThat(SEEN).containsExactly("hello");
            Observation.Context send = OBSERVATIONS.stopped.get(0);
            assertThat(send).isInstanceOf(RatchetSenderContext.class);
            assertThat(send.getName()).isEqualTo("ratchet.template");
            assertThat(RecordingObservations.high(send))
                    .containsEntry("messaging.message.id", id.toString());
            RatchetReceiverContext delivery = (RatchetReceiverContext) OBSERVATIONS.stopped.get(1);
            assertThat(delivery.getName()).isEqualTo("ratchet.listener");
            assertThat(delivery.getError()).isNull();
            assertThat(delivery.getDelivery().messageId()).isEqualTo(id);
            assertThat(RecordingObservations.low(delivery))
                    .containsEntry("messaging.destination.name", TOPIC)
                    .containsEntry("ratchet.subscription", "billing")
                    .containsEntry("ratchet.listener.id", "observed");
            assertThat(RecordingObservations.high(delivery))
                    .containsEntry("messaging.message.id", id.toString())
                    .containsEntry(
                            "ratchet.sequence", Long.toString(delivery.getDelivery().sequence()));
        }
    }
}
