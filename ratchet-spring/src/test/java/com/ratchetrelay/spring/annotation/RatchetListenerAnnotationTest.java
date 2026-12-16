package com.ratchetrelay.spring.annotation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ratchetrelay.client.messaging.IncomingMessage;
import com.ratchetrelay.client.messaging.MessageId;
import com.ratchetrelay.client.messaging.SubscribeOptions;
import com.ratchetrelay.client.messaging.SubscribeStart;
import com.ratchetrelay.spring.config.RatchetListenerConfigUtils;
import com.ratchetrelay.spring.config.RatchetListenerContainerFactory;
import com.ratchetrelay.spring.config.RatchetListenerEndpointRegistry;
import com.ratchetrelay.spring.core.FakeClient;
import com.ratchetrelay.spring.core.FakeSubscription;
import com.ratchetrelay.spring.core.Wait;
import com.ratchetrelay.spring.listener.Acknowledgment;
import com.ratchetrelay.spring.listener.DefaultRatchetListenerContainer;
import com.ratchetrelay.spring.listener.RatchetListenerContainer;
import com.ratchetrelay.spring.support.RatchetHeaders;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.messaging.Message;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.Payload;

class RatchetListenerAnnotationTest {

    static final List<Object> SEEN = Collections.synchronizedList(new ArrayList<>());
    static final FakeClient FAKE = new FakeClient();

    private AnnotationConfigApplicationContext context;

    @AfterEach
    void close() {
        if (context != null) {
            context.close();
        }

        SEEN.clear();
        FAKE.subscriptions.clear();
    }

    private AnnotationConfigApplicationContext start(Class<?>... classes) {
        context = new AnnotationConfigApplicationContext();
        context.getEnvironment()
                .getPropertySources()
                .addFirst(
                        new MapPropertySource(
                                "test",
                                Map.of(
                                        "app.topic",
                                        "orders",
                                        "app.size",
                                        "512KB",
                                        "app.start",
                                        "earliest")));
        context.register(Infrastructure.class);
        context.register(classes);
        context.refresh();
        return context;
    }

    private static FakeSubscription subscription(String topic, String name) {
        Wait.until(() -> find(topic, name) != null, "subscribe " + topic + "/" + name);
        return find(topic, name);
    }

    private static FakeSubscription find(String topic, String name) {
        synchronized (FAKE.subscriptions) {
            return (FakeSubscription)
                    FAKE.subscriptions.stream()
                            .filter(s -> s.topic().equals(topic) && s.name().equals(name))
                            .findFirst()
                            .orElse(null);
        }
    }

    @Configuration
    @EnableRatchet
    static class Infrastructure {
        @Bean
        RatchetListenerContainerFactory ratchetListenerContainerFactory() {
            RatchetListenerContainerFactory factory = new RatchetListenerContainerFactory();
            factory.setClient(FAKE.client());
            return factory;
        }
    }

    public static class Order {
        public String id;
        public int amount;
    }

    static class SingleListeners {
        @RatchetListener(topic = "${app.topic}", subscription = "text")
        void text(String value, @Header(RatchetHeaders.SEQUENCE) long sequence) {
            SEEN.add("text " + value + " " + sequence);
        }

        @RatchetListener(id = "raw", topic = "orders", subscription = "raw")
        void raw(byte[] value, IncomingMessage delivery) {
            SEEN.add("raw " + value.length + " " + delivery.sequence());
        }

        @RatchetListener(topic = "orders", subscription = "json")
        void json(@Payload Order order, @Header(RatchetHeaders.MESSAGE_ID) MessageId id) {
            SEEN.add("json " + order.id + " " + order.amount + " " + (id != null));
        }

        @RatchetListener(topic = "orders", subscription = "message")
        @RatchetListener(topic = "payments", subscription = "message")
        void message(Message<String> message) {
            SEEN.add(
                    "message "
                            + message.getHeaders().get(RatchetHeaders.TOPIC)
                            + " "
                            + message.getPayload());
        }
    }

    @Test
    void singleListenersGetConvertedPayloadsHeadersAndDeliveries() {
        start(SingleListeners.class);
        RatchetListenerEndpointRegistry registry =
                context.getBean(RatchetListenerEndpointRegistry.class);
        assertThat(registry.getListenerContainerIds())
                .containsExactlyInAnyOrder(
                        "orders/text", "raw", "orders/json", "orders/message", "payments/message");
        assertThat(registry.isRunning()).isTrue();

        subscription("orders", "text").push(5, "hello");
        subscription("orders", "raw").push(6, "");
        subscription("orders", "json").push(7, "{\"id\":\"o-1\",\"amount\":12,\"extra\":true}");
        subscription("orders", "message").push(8, "m1");
        subscription("payments", "message").push(9, "m2");
        Wait.until(() -> SEEN.size() == 5, "five calls");
        assertThat(SEEN)
                .containsExactlyInAnyOrder(
                        "text hello 5",
                        "raw 0 6",
                        "json o-1 12 true",
                        "message orders m1",
                        "message payments m2");
        Wait.until(() -> subscription("orders", "json").acks.size() == 1, "ack");
    }

    static class BatchListeners {
        @RatchetListener(
                topic = "orders",
                subscription = "payloads",
                batch = "true",
                batchMaxMessages = "100",
                batchMaxBytes = "${app.size}")
        void payloads(
                List<String> values, @Header(RatchetHeaders.SUBSCRIPTION) String subscription) {
            SEEN.add("payloads " + values + " " + subscription);
        }

        @RatchetListener(topic = "orders", subscription = "deliveries", batch = "true")
        void deliveries(List<IncomingMessage> deliveries) {
            SEEN.add("deliveries " + deliveries.size());
        }

        @RatchetListener(
                topic = "orders",
                subscription = "manual",
                batch = "true",
                ackMode = "MANUAL")
        void manual(List<Message<String>> messages, Acknowledgment ack) {
            SEEN.add(
                    "manual "
                            + messages.get(0).getPayload()
                            + " "
                            + messages.get(0).getHeaders().get(RatchetHeaders.SEQUENCE));
            ack.acknowledge();
        }
    }

    @Test
    void batchListenersGetListsAndManualAcks() {
        start(BatchListeners.class);
        RatchetListenerContainer payloads =
                context.getBean(RatchetListenerEndpointRegistry.class)
                        .getListenerContainer("orders/payloads")
                        .orElseThrow();
        assertThat(
                        ((DefaultRatchetListenerContainer) payloads)
                                .getContainerProperties()
                                .getSubscribeOptions()
                                .batchMaxBytes())
                .isEqualTo(512 * 1024);

        FakeSubscription p = subscription("orders", "payloads");
        p.push(1, "a", "b");
        subscription("orders", "deliveries").push(1, "a", "b", "c");
        FakeSubscription m = subscription("orders", "manual");
        m.push(4, "x", "y");
        Wait.until(() -> SEEN.size() == 3, "three calls");
        assertThat(SEEN)
                .containsExactlyInAnyOrder(
                        "payloads [a, b] payloads", "deliveries 3", "manual x 4");
        Wait.until(() -> p.acks.size() == 1 && m.acks.size() == 1, "acks");
        assertThat(m.acks).containsExactly(5L);
    }

    static class NotStarted {
        @RatchetListener(topic = "orders", subscription = "later", autoStartup = "false")
        void later(String value) {
            SEEN.add(value);
        }
    }

    static class AsyncListeners {
        static final List<CompletableFuture<Void>> FUTURES =
                Collections.synchronizedList(new ArrayList<>());

        @RatchetListener(id = "async", topic = "orders", subscription = "async")
        CompletableFuture<Void> single(String value) {
            SEEN.add("async " + value);
            CompletableFuture<Void> future = new CompletableFuture<>();
            FUTURES.add(future);
            return future;
        }

        @RatchetListener(
                id = "async-batch",
                topic = "orders",
                subscription = "async-batch",
                batch = "true")
        CompletableFuture<String> batch(List<String> values) {
            return CompletableFuture.supplyAsync(() -> {
                SEEN.add("async batch " + values);
                return "ignored";
            });
        }
    }

    @Test
    void methodsReturningACompletableFutureAreAckedWhenTheFutureCompletes() {
        AsyncListeners.FUTURES.clear();
        start(AsyncListeners.class);
        RatchetListenerEndpointRegistry registry =
                context.getBean(RatchetListenerEndpointRegistry.class);
        FakeSubscription single = subscription("orders", "async");
        single.push(1, "a");
        Wait.until(() -> AsyncListeners.FUTURES.size() == 1, "call");
        assertThat(single.acks).isEmpty();
        AsyncListeners.FUTURES.get(0).complete(null);
        Wait.until(() -> single.acks.size() == 1, "ack");
        FakeSubscription batch = subscription("orders", "async-batch");
        batch.push(4, "x", "y");
        Wait.until(() -> batch.acks.size() == 1, "batch ack");
        assertThat(SEEN).containsExactly("async a", "async batch [x, y]");
        assertThat(registry.getListenerContainer("async")).get().matches(c -> c.isRunning());
    }

    @Test
    void aListenerWithoutAutoStartupWaitsForItsStart() {
        start(NotStarted.class);
        RatchetListenerContainer container =
                context.getBean(RatchetListenerEndpointRegistry.class)
                        .getListenerContainer("orders/later")
                        .orElseThrow();
        assertThat(container.isRunning()).isFalse();
        assertThat(
                        context.getBean(RatchetListenerEndpointRegistry.class)
                                .getListenerContainer("nope"))
                .isEmpty();
        container.start();
        subscription("orders", "later").push(1, "now");
        Wait.until(() -> SEEN.contains("now"), "call");
    }

    @Configuration
    static class LatestFactory {
        @Bean
        RatchetListenerContainerFactory latestFactory() {
            RatchetListenerContainerFactory factory = new RatchetListenerContainerFactory();
            factory.setClient(FAKE.client());
            factory.getContainerProperties()
                    .setSubscribeOptions(
                            SubscribeOptions.builder()
                                    .batchMaxBytes(4096)
                                    .start(SubscribeStart.LATEST)
                                    .build());
            return factory;
        }
    }

    static class Starts {
        @RatchetListener(topic = "orders", subscription = "plain")
        void plain(String value) {}

        @RatchetListener(topic = "orders", subscription = "latest", start = " latest ")
        void latest(String value) {}

        @RatchetListener(topic = "orders", subscription = "placeholder", start = "${app.start}")
        void placeholder(String value) {}

        @RatchetListener(
                topic = "orders",
                subscription = "kept",
                containerFactory = "latestFactory",
                batchMaxMessages = "10")
        void kept(String value) {}

        @RatchetListener(
                topic = "orders",
                subscription = "over",
                containerFactory = "latestFactory",
                start = "RESUME")
        void over(String value) {}
    }

    static class BadStart {
        @RatchetListener(topic = "orders", subscription = "x", start = "sideways")
        void bad(String value) {}
    }

    private SubscribeOptions optionsOf(String id) {
        return ((DefaultRatchetListenerContainer)
                        context.getBean(RatchetListenerEndpointRegistry.class)
                                .getListenerContainer(id)
                                .orElseThrow())
                .getContainerProperties()
                .getSubscribeOptions();
    }

    @Test
    void theStartIsReadFromTheAnnotationInAnyCaseAndWithPlaceholders() {
        start(LatestFactory.class, Starts.class);
        assertThat(optionsOf("orders/plain").start()).isEqualTo(SubscribeStart.RESUME);
        assertThat(optionsOf("orders/latest").start()).isEqualTo(SubscribeStart.LATEST);
        assertThat(optionsOf("orders/placeholder").start()).isEqualTo(SubscribeStart.EARLIEST);
        context.close();
        assertStartFails(BadStart.class, "start 'sideways' is not RESUME, EARLIEST or LATEST");
    }

    @Test
    void anAnnotationKeepsTheFactoryOptionsItDoesNotSet() {
        start(LatestFactory.class, Starts.class);
        SubscribeOptions kept = optionsOf("orders/kept");
        assertThat(kept.batchMaxMessages()).isEqualTo(10);
        assertThat(kept.batchMaxBytes()).isEqualTo(4096);
        assertThat(kept.start()).isEqualTo(SubscribeStart.LATEST);
        SubscribeOptions over = optionsOf("orders/over");
        assertThat(over.batchMaxBytes()).isEqualTo(4096);
        assertThat(over.start()).isEqualTo(SubscribeStart.RESUME);
    }

    @Test
    void closingTheContextStopsTheContainers() {
        start(SingleListeners.class);
        FakeSubscription text = subscription("orders", "text");
        RatchetListenerEndpointRegistry registry =
                context.getBean(
                        RatchetListenerConfigUtils.RATCHET_LISTENER_ENDPOINT_REGISTRY_BEAN_NAME,
                        RatchetListenerEndpointRegistry.class);
        context.close();
        assertThat(text.isClosed()).isTrue();
        assertThat(registry.isRunning()).isFalse();
        assertThat(registry.getListenerContainers())
                .allSatisfy(c -> assertThat(c.isRunning()).isFalse());
        context = null;
    }

    static class TwoPayloads {
        @RatchetListener(topic = "orders", subscription = "x")
        void two(String a, String b) {}
    }

    static class AckWithoutManual {
        @RatchetListener(topic = "orders", subscription = "x", batch = "true")
        void ack(List<String> values, Acknowledgment ack) {}
    }

    static class ManualSingle {
        @RatchetListener(topic = "orders", subscription = "x", ackMode = "MANUAL")
        void manual(String value) {}
    }

    static class DeliveryInBatch {
        @RatchetListener(topic = "orders", subscription = "x", batch = "true")
        void batch(IncomingMessage delivery) {}
    }

    static class BadAttribute {
        @RatchetListener(topic = "orders", subscription = "x", deliveryConcurrency = "many")
        void bad(String value) {}
    }

    static class SameId {
        @RatchetListener(topic = "orders", subscription = "x")
        void one(String value) {}

        @RatchetListener(topic = "orders", subscription = "x")
        void two(String value) {}
    }

    static class OtherFactory {
        @RatchetListener(topic = "orders", subscription = "x", containerFactory = "missing")
        void one(String value) {}
    }

    @Test
    void methodsTheContainerCannotCallFailTheStart() {
        assertStartFails(TwoPayloads.class, "more than one payload");
        assertStartFails(AckWithoutManual.class, "needs the MANUAL ack mode");
        assertStartFails(ManualSingle.class, "MANUAL ack mode is for batch listeners");
        assertStartFails(DeliveryInBatch.class, "a batch listener takes");
        assertStartFails(BadAttribute.class, "deliveryConcurrency 'many' is not a whole number");
        assertStartFails(SameId.class, "Two @RatchetListener containers have the id orders/x");
        assertStartFails(
                OtherFactory.class, "No RatchetListenerContainerFactory bean named missing");
    }

    private void assertStartFails(Class<?> listeners, String message) {
        assertThatThrownBy(() -> start(listeners))
                .satisfiesAnyOf(
                        e ->
                                assertThat(e)
                                        .isInstanceOf(IllegalStateException.class)
                                        .hasMessageContaining(message),
                        e ->
                                assertThat(e)
                                        .isInstanceOf(BeanCreationException.class)
                                        .rootCause()
                                        .hasMessageContaining(message));
        context = null;
    }

    @Test
    void theValueIsPassedAsItIsWhenEmpty() {
        start(SingleListeners.class);
        subscription("orders", "text").push(1, "");
        Wait.until(() -> SEEN.size() == 1, "call");
        assertThat(SEEN).containsExactly("text  1");
    }
}
