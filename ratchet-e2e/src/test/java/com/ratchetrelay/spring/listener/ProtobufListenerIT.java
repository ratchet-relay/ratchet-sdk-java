package com.ratchetrelay.spring.listener;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.protobuf.Timestamp;
import com.ratchetrelay.client.RatchetClient;
import com.ratchetrelay.client.admin.AclAction;
import com.ratchetrelay.client.admin.AclChange;
import com.ratchetrelay.client.admin.ExtensionChange;
import com.ratchetrelay.client.admin.TopicInfo;
import com.ratchetrelay.client.admin.TopicOptions;
import com.ratchetrelay.e2e.RequiresRrd;
import com.ratchetrelay.spring.annotation.EnableRatchet;
import com.ratchetrelay.spring.annotation.RatchetListener;
import com.ratchetrelay.spring.config.RatchetListenerContainerFactory;
import com.ratchetrelay.spring.config.RatchetListenerEndpointRegistry;
import com.ratchetrelay.spring.core.DefaultRatchetSessionFactory;
import com.ratchetrelay.spring.core.RatchetTemplate;
import com.ratchetrelay.spring.core.Wait;
import com.ratchetrelay.test.LocalRrd;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.MessageHeaders;
import org.springframework.messaging.converter.MessageConversionException;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.util.MimeType;
import org.springframework.util.backoff.FixedBackOff;

/**
 * Protobuf values through the template and listeners, on a topic with an {@code rr_protobuf} schema
 * whose root message has the layout of {@code google.protobuf.Timestamp}.
 */
@RequiresRrd(protobuf = true)
@Timeout(120)
class ProtobufListenerIT {

    private static final String TOPIC = "it-pb";

    private static final String STAMP_PROTO =
            "syntax = \"proto3\";\n"
                    + "package it.v1;\n"
                    + "message Stamp {\n"
                    + "  int64 seconds = 1;\n"
                    + "  int32 nanos = 2;\n"
                    + "}\n";

    private static LocalRrd rrd;
    private static RatchetClient client;
    private static long schemaVersion;

    static final List<Timestamp> STAMPS = Collections.synchronizedList(new ArrayList<>());
    static final List<MimeType> CONTENT_TYPES = Collections.synchronizedList(new ArrayList<>());

    @BeforeAll
    static void start() throws Exception {
        rrd = LocalRrd.start(LocalRrd.withProtobuf());
        client =
                RatchetClient.builder().node(rrd.address().toString()).tls(rrd.clientTls()).build();
        client.admin()
                .acls()
                .change(
                        AclChange.from(client.admin().acls().list())
                                .grant(
                                        LocalRrd.CLIENT_ID,
                                        "it-*",
                                        AclAction.PUBLISH,
                                        AclAction.CONSUME));
        TopicInfo topic = client.admin().topics().create(TOPIC, TopicOptions.defaults());
        client.admin().topics().changeExtensions(ExtensionChange.from(topic).enable("rr_protobuf"));
        schemaVersion =
                client.admin()
                        .extensions()
                        .protobuf()
                        .register(TOPIC, "it.v1.Stamp", Map.of("stamp.proto", STAMP_PROTO));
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
            factory.setErrorHandler(
                    new DefaultRatchetErrorHandler(
                            DeliveryRecoverers.STOP, new FixedBackOff(0, 0)));
            factory.getContainerProperties().setShutdownTimeout(Duration.ofSeconds(5));
            return factory;
        }
    }

    static class Stamps {
        @RatchetListener(topic = TOPIC, subscription = "stamps")
        void onStamp(Timestamp stamp, @Header(MessageHeaders.CONTENT_TYPE) MimeType contentType) {
            STAMPS.add(stamp);
            CONTENT_TYPES.add(contentType);
        }

        @RatchetListener(topic = TOPIC, subscription = "text")
        void onText(String value) {
            throw new AssertionError("a Protobuf value read as text: " + value);
        }
    }

    @Test
    void theTemplateSendsAProtobufMessageAndOnlyAProtobufListenerReadsIt() throws Exception {
        Timestamp stamp = Timestamp.newBuilder().setSeconds(1_700_000_000L).setNanos(7).build();
        DefaultRatchetSessionFactory sessions = new DefaultRatchetSessionFactory(client);

        try {
            new RatchetTemplate(sessions).send(TOPIC, stamp);
        } finally {
            sessions.destroy();
        }

        try (AnnotationConfigApplicationContext context =
                new AnnotationConfigApplicationContext(Infrastructure.class, Stamps.class)) {
            Wait.until(() -> !STAMPS.isEmpty(), "the stamp");
            assertThat(STAMPS).containsExactly(stamp);
            assertThat(CONTENT_TYPES).containsExactly(MimeType.valueOf("application/x-protobuf"));

            RatchetListenerContainer text =
                    context.getBean(RatchetListenerEndpointRegistry.class)
                            .getListenerContainer(TOPIC + "/text")
                            .orElseThrow();
            Wait.until(() -> !text.isRunning(), "the text listener to stop");
            Throwable cause = text.getStopCause().orElseThrow();

            while (!(cause instanceof MessageConversionException) && cause.getCause() != null) {
                cause = cause.getCause();
            }

            assertThat(cause)
                    .isInstanceOf(MessageConversionException.class)
                    .hasMessageContaining("schema version " + schemaVersion);
        }

        assertThat(client.admin().topics().sample(TOPIC).orElseThrow().schemaVersion())
                .isEqualTo(schemaVersion);
    }
}
