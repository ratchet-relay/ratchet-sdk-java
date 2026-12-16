package com.ratchetrelay.spring.listener;

import static org.assertj.core.api.Assertions.assertThat;

import com.ratchetrelay.client.RatchetClient;
import com.ratchetrelay.client.admin.AclAction;
import com.ratchetrelay.client.admin.AclChange;
import com.ratchetrelay.client.admin.TopicOptions;
import com.ratchetrelay.client.messaging.Batch;
import com.ratchetrelay.client.messaging.IncomingMessage;
import com.ratchetrelay.client.messaging.MessageId;
import com.ratchetrelay.client.messaging.OutgoingMessage;
import com.ratchetrelay.client.messaging.Session;
import com.ratchetrelay.client.messaging.Subscription;
import com.ratchetrelay.e2e.RequiresRrd;
import com.ratchetrelay.spring.annotation.EnableRatchet;
import com.ratchetrelay.spring.annotation.RatchetListener;
import com.ratchetrelay.spring.config.RatchetListenerContainerFactory;
import com.ratchetrelay.spring.config.RatchetListenerEndpointRegistry;
import com.ratchetrelay.spring.core.Wait;
import com.ratchetrelay.spring.support.RatchetHeaders;
import com.ratchetrelay.test.LocalRrd;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.util.backoff.FixedBackOff;

/** Listener containers against a real {@code rrd}; the client grants itself publish and consume on it-*. */
@RequiresRrd
class RatchetListenerIT {

    private static LocalRrd rrd;
    private static RatchetClient client;

    static final List<String> SEEN = Collections.synchronizedList(new ArrayList<>());
    static final Set<String> THREADS = ConcurrentHashMap.newKeySet();
    static volatile boolean failing;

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
                                        "it-*",
                                        AclAction.PUBLISH,
                                        AclAction.CONSUME));

        for (String topic :
                List.of(
                        "it-orders",
                        "it-stops",
                        "it-dead",
                        "it-dead.dlt",
                        "it-wide",
                        "it-async",
                        "it-latest")) {
            client.admin().topics().create(topic, TopicOptions.defaults());
        }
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

    private static void publish(String topic, String... values) {
        try (Session session = client.openSession()) {
            session.begin();

            for (String value : values) {
                session.publish(
                        topic,
                        OutgoingMessage.of(
                                MessageId.fromParts(topic, value),
                                value.getBytes(StandardCharsets.UTF_8)));
            }

            session.commit();
        }
    }

    private static AnnotationConfigApplicationContext context(Class<?> listeners) {
        SEEN.clear();
        THREADS.clear();
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.register(Infrastructure.class, listeners);
        context.refresh();
        return context;
    }

    private static void withContext(
            Class<?> listeners, Consumer<AnnotationConfigApplicationContext> body) {
        AnnotationConfigApplicationContext context = context(listeners);

        try {
            body.accept(context);
        } finally {
            context.close();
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
                            DeliveryRecoverers.STOP, new FixedBackOff(0, 1)));
            factory.getContainerProperties().setShutdownTimeout(Duration.ofSeconds(5));
            return factory;
        }
    }

    static class Orders {
        @RatchetListener(topic = "it-orders", subscription = "billing")
        void onOrder(String value, @Header(RatchetHeaders.SEQUENCE) long sequence) {
            SEEN.add(value);
        }
    }

    @Test
    void receivesAndAcksSoARestartResumesAfterTheLastAck() {
        publish("it-orders", "o1", "o2", "o3");
        withContext(
                Orders.class,
                context -> {
                    Wait.until(() -> SEEN.size() == 3, "three orders");
                    assertThat(SEEN).containsExactly("o1", "o2", "o3");
                });
        publish("it-orders", "o4", "o5");
        withContext(
                Orders.class,
                context -> {
                    Wait.until(() -> SEEN.size() == 2, "two more orders");
                    assertThat(SEEN).containsExactly("o4", "o5");
                });
    }

    static class Latest {
        @RatchetListener(topic = "it-latest", subscription = "new", start = "LATEST")
        void onValue(String value) {
            SEEN.add(value);
        }
    }

    /** The container subscribes on its own thread: publishes until a delivery comes. */
    private static void publishUntilSeen(String topic) {
        long end = System.nanoTime() + Duration.ofSeconds(30).toNanos();

        for (int i = 0; SEEN.isEmpty(); i++) {
            assertThat(System.nanoTime()).as("a delivery within 30 s").isLessThan(end);
            publish(topic, "new" + i);
            long next = System.nanoTime() + Duration.ofMillis(500).toNanos();

            while (SEEN.isEmpty() && System.nanoTime() < next) {
                LockSupport.parkNanos(10_000_000L);
            }
        }
    }

    @Test
    void aNewSubscriptionThatStartsLatestSkipsWhatWasPublishedBefore() {
        publish("it-latest", "old1", "old2");
        withContext(
                Latest.class,
                context -> {
                    publishUntilSeen("it-latest");
                    assertThat(SEEN).noneMatch(value -> value.startsWith("old"));
                });
    }

    static class AsyncOrders {
        @RatchetListener(topic = "it-async", subscription = "billing", deliveryConcurrency = "2")
        CompletableFuture<Void> onOrder(String value) {
            return CompletableFuture.runAsync(() -> SEEN.add(value));
        }
    }

    @Test
    void anAsyncListenerIsAckedWhenItsFuturesCompleteSoARestartResumesAfterThem() {
        publish("it-async", "a1", "a2", "a3");
        withContext(
                AsyncOrders.class,
                context -> {
                    Wait.until(() -> SEEN.size() == 3, "three orders");
                    assertThat(SEEN).containsExactlyInAnyOrder("a1", "a2", "a3");
                });
        publish("it-async", "a4");
        withContext(
                AsyncOrders.class,
                context -> {
                    Wait.until(() -> SEEN.size() == 1, "one more order");
                    assertThat(SEEN).containsExactly("a4");
                });
    }

    static class Stops {
        @RatchetListener(topic = "it-stops", subscription = "s")
        void onValue(String value, @Header(RatchetHeaders.REDELIVERED) boolean redelivered) {
            SEEN.add(value + (redelivered ? " again" : ""));

            if (failing) {
                throw new IllegalStateException("cannot handle " + value);
            }
        }
    }

    @Test
    void aStoppedContainerGetsTheUnackedBatchAgain() {
        publish("it-stops", "s1");
        failing = true;
        withContext(
                Stops.class,
                context -> {
                    RatchetListenerContainer container =
                            context.getBean(RatchetListenerEndpointRegistry.class)
                                    .getListenerContainer("it-stops/s")
                                    .orElseThrow();
                    Wait.until(() -> !container.isRunning(), "stop on the error");
                    assertThat(container.getStopCause())
                            .get()
                            .isInstanceOf(IllegalStateException.class);
                    assertThat(SEEN).containsExactly("s1", "s1");

                    failing = false;
                    SEEN.clear();
                    container.start();
                    Wait.until(() -> SEEN.size() == 1, "the same message again");
                    assertThat(SEEN.get(0)).startsWith("s1");
                    assertThat(container.getStopCause()).isEmpty();
                });
    }

    @Configuration
    static class DeadLetters {
        @Bean
        RatchetListenerContainerFactory deadLetterFactory() {
            RatchetListenerContainerFactory factory = new RatchetListenerContainerFactory();
            factory.setClient(client);
            factory.setErrorHandler(
                    new DefaultRatchetErrorHandler(
                            new DeadLetterPublishingRecoverer(client), new FixedBackOff(0, 1)));
            return factory;
        }

        @RatchetListener(
                topic = "it-dead",
                subscription = "d",
                containerFactory = "deadLetterFactory")
        void onValue(String value) {
            SEEN.add(value);

            if (value.startsWith("bad")) {
                throw new IllegalStateException("cannot handle " + value);
            }
        }
    }

    @Test
    void aFailedDeliveryLandsInTheDeadLetterTopicWithItsId() {
        publish("it-dead", "good1", "bad1", "good2");

        try (AnnotationConfigApplicationContext context = context(DeadLetters.class);
                Subscription dlt = client.subscribe("it-dead.dlt", "check")) {
            Wait.until(() -> SEEN.contains("good2"), "the batch handled");
            Optional<Batch> batch = dlt.poll(Duration.ofSeconds(30));
            assertThat(batch).isPresent();
            IncomingMessage dead = batch.get().messages().get(0);
            assertThat(new String(dead.value(), StandardCharsets.UTF_8)).isEqualTo("bad1");
            assertThat(dead.messageId()).isEqualTo(MessageId.fromParts("it-dead", "bad1"));
            assertThat(
                            context.getBean(RatchetListenerEndpointRegistry.class)
                                    .getListenerContainer("it-dead/d")
                                    .orElseThrow()
                                    .isRunning())
                    .isTrue();
        }

        // Acked: a new start gets nothing more.
        withContext(
                DeadLetters.class,
                context -> {
                    publish("it-dead", "good3");
                    Wait.until(() -> SEEN.contains("good3"), "the next one");
                    assertThat(SEEN).containsExactly("good3");
                });
    }

    static class Wide {
        @RatchetListener(topic = "it-wide", subscription = "w", deliveryConcurrency = "4")
        void onValue(String value) throws InterruptedException {
            THREADS.add(Thread.currentThread().getName());
            Thread.sleep(50);
            SEEN.add(value);
        }
    }

    @Test
    void deliveryConcurrencyHandlesABatchOnSeveralThreadsAndAcksOnce() {
        String[] values = new String[20];

        for (int i = 0; i < values.length; i++) {
            values[i] = "w" + i;
        }

        publish("it-wide", values);
        withContext(
                Wide.class,
                context -> {
                    Wait.until(() -> SEEN.size() == 20, "twenty values");
                    assertThat(SEEN).containsExactlyInAnyOrder(values);
                    assertThat(THREADS.size()).isGreaterThan(1);
                });
        publish("it-wide", "w20");
        withContext(
                Wide.class,
                context -> {
                    Wait.until(() -> SEEN.contains("w20"), "the next one");
                    assertThat(SEEN).containsExactly("w20");
                });
    }
}
