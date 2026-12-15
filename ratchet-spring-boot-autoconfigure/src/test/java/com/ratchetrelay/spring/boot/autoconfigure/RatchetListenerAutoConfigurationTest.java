package com.ratchetrelay.spring.boot.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.google.protobuf.Timestamp;
import com.ratchetrelay.client.RatchetClient;
import com.ratchetrelay.client.messaging.SubscribeStart;
import com.ratchetrelay.spring.annotation.EnableRatchet;
import com.ratchetrelay.spring.annotation.RatchetListener;
import com.ratchetrelay.spring.annotation.RatchetListenerAnnotationBeanPostProcessor;
import com.ratchetrelay.spring.boot.autoconfigure.health.RatchetHealthContributorAutoConfiguration;
import com.ratchetrelay.spring.boot.autoconfigure.health.RatchetListenersHealthIndicator;
import com.ratchetrelay.spring.config.RatchetListenerContainerFactory;
import com.ratchetrelay.spring.config.RatchetListenerEndpointRegistry;
import com.ratchetrelay.spring.core.FakeClient;
import com.ratchetrelay.spring.core.FakeSubscription;
import com.ratchetrelay.spring.core.RecordingObservations;
import com.ratchetrelay.spring.core.Wait;
import com.ratchetrelay.spring.listener.AckMode;
import com.ratchetrelay.spring.listener.ContainerProperties;
import com.ratchetrelay.spring.listener.DefaultRatchetErrorHandler;
import com.ratchetrelay.spring.listener.DefaultRatchetListenerContainer;
import com.ratchetrelay.spring.listener.DeliveryListener;
import com.ratchetrelay.spring.listener.ErrorDecision;
import com.ratchetrelay.spring.listener.RatchetErrorHandler;
import com.ratchetrelay.spring.listener.RatchetListenerContainer;
import com.ratchetrelay.spring.support.RatchetMessageConverter;
import io.micrometer.observation.ObservationRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.ssl.SslAutoConfiguration;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.util.backoff.FixedBackOff;

class RatchetListenerAutoConfigurationTest {

    static final List<String> SEEN = Collections.synchronizedList(new ArrayList<>());

    private final FakeClient fake = new FakeClient();
    private final ApplicationContextRunner runner =
            new ApplicationContextRunner()
                    .withConfiguration(
                            AutoConfigurations.of(
                                    SslAutoConfiguration.class,
                                    JacksonAutoConfiguration.class,
                                    RatchetAutoConfiguration.class,
                                    RatchetHealthContributorAutoConfiguration.class))
                    .withBean(RatchetClient.class, fake::client);

    private FakeSubscription subscription(int index) {
        Wait.until(() -> fake.subscriptions.size() > index, "subscribe");
        return (FakeSubscription) fake.subscriptions.get(index);
    }

    @Test
    void registersTheListenerInfrastructure() {
        runner.run(context -> {
            assertThat(context)
                    .hasSingleBean(RatchetListenerContainerFactory.class)
                    .hasBean("ratchetListenerContainerFactory")
                    .hasSingleBean(RatchetListenerContainerFactoryConfigurer.class)
                    .hasSingleBean(RatchetListenerEndpointRegistry.class)
                    .hasSingleBean(RatchetListenerAnnotationBeanPostProcessor.class)
                    .hasSingleBean(RatchetMessageConverter.class)
                    .hasSingleBean(RatchetListenersHealthIndicator.class);
            assertThat(context.getBean(RatchetErrorHandler.class))
                    .isInstanceOf(DefaultRatchetErrorHandler.class);
            ContainerProperties properties =
                    context.getBean(RatchetListenerContainerFactory.class).getContainerProperties();
            assertThat(properties.getAckMode()).isEqualTo(AckMode.BATCH);
            assertThat(properties.getDeliveryConcurrency()).isEqualTo(1);
            assertThat(properties.getShutdownTimeout()).isEqualTo(Duration.ofSeconds(30));
            assertThat(properties.getListenerTaskExecutor()).isNull();
            assertThat(properties.getSubscribeOptions().start()).isEqualTo(SubscribeStart.RESUME);
        });
    }

    @Test
    void appliesTheListenerAndConsumerProperties() {
        runner.withPropertyValues(
                        "ratchet.listener.type=batch",
                        "ratchet.listener.ack-mode=manual",
                        "ratchet.listener.auto-startup=false",
                        "ratchet.listener.shutdown-timeout=5s",
                        "ratchet.listener.delivery-concurrency=4",
                        "ratchet.consumer.batch-max-messages=100",
                        "ratchet.consumer.batch-max-bytes=1MB",
                        "ratchet.consumer.start=latest")
                .run(context -> {
                    RatchetListenerContainerFactory factory =
                            context.getBean(RatchetListenerContainerFactory.class);
                    ContainerProperties properties = factory.getContainerProperties();
                    assertThat(properties.getAckMode()).isEqualTo(AckMode.MANUAL);
                    assertThat(properties.getDeliveryConcurrency()).isEqualTo(4);
                    assertThat(properties.getShutdownTimeout()).isEqualTo(Duration.ofSeconds(5));
                    assertThat(properties.getSubscribeOptions().batchMaxMessages()).isEqualTo(100);
                    assertThat(properties.getSubscribeOptions().batchMaxBytes())
                            .isEqualTo(1024 * 1024);
                    assertThat(properties.getSubscribeOptions().start())
                            .isEqualTo(SubscribeStart.LATEST);
                    DefaultRatchetListenerContainer container =
                            factory.createContainer("orders", "billing");
                    assertThat(container.isAutoStartup()).isFalse();
                });
    }

    @Test
    void theContainersObserveDeliveriesWithTheApplicationsRegistryWhenTheyAreOn() {
        RecordingObservations observations = new RecordingObservations();
        runner.withBean(ObservationRegistry.class, () -> observations.registry)
                .run(context ->
                        assertThat(
                                        context.getBean(RatchetListenerContainerFactory.class)
                                                .getContainerProperties()
                                                .isObservationEnabled())
                                .isFalse());
        runner.withBean(ObservationRegistry.class, () -> observations.registry)
                .withPropertyValues("ratchet.listener.observation-enabled=true")
                .run(context -> {
                    RatchetListenerContainerFactory factory =
                            context.getBean(RatchetListenerContainerFactory.class);
                    assertThat(factory.getContainerProperties().isObservationEnabled()).isTrue();
                    DefaultRatchetListenerContainer container =
                            factory.createContainer("orders", "billing");
                    container.setupMessageListener((DeliveryListener) d -> {});
                    container.start();

                    try {
                        FakeSubscription sub = subscription(0);
                        sub.push(1, "a");
                        Wait.until(() -> sub.acks.size() == 1, "ack");
                        assertThat(observations.stopped)
                                .singleElement()
                                .extracting(c -> c.getName())
                                .isEqualTo("ratchet.listener");
                    } finally {
                        container.stop();
                    }
                });
    }

    @Test
    void aPropertyOutOfRangeStopsTheStart() {
        runner.withPropertyValues("ratchet.listener.delivery-concurrency=0")
                .run(context ->
                        assertThat(context)
                                .hasFailed()
                                .getFailure()
                                .rootCause()
                                .hasMessageContaining("deliveryConcurrency must be 1 or more"));
        runner.withPropertyValues("ratchet.consumer.batch-max-messages=5000")
                .run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues("ratchet.consumer.start=sideways")
                .run(context -> assertThat(context).hasFailed());
    }

    @Configuration(proxyBeanMethods = false)
    static class OwnErrorHandler {
        static final List<Integer> CALLS = Collections.synchronizedList(new ArrayList<>());

        @Bean
        RatchetErrorHandler myErrorHandler() {
            return failure -> {
                CALLS.add(failure.attempts());
                return ErrorDecision.SKIP;
            };
        }
    }

    @Test
    void theFactoryUsesTheApplicationsErrorHandler() {
        OwnErrorHandler.CALLS.clear();
        runner.withUserConfiguration(OwnErrorHandler.class)
                .run(context -> {
                    assertThat(context).hasSingleBean(RatchetErrorHandler.class);
                    DefaultRatchetListenerContainer container =
                            context.getBean(RatchetListenerContainerFactory.class)
                                    .createContainer("orders", "billing");
                    container.setupMessageListener(
                            (DeliveryListener)
                                    d -> {
                                        throw new IllegalStateException("broken");
                                    });
                    container.start();

                    try {
                        FakeSubscription sub = subscription(0);
                        sub.push(1, "a");
                        Wait.until(() -> sub.acks.size() == 1, "skipped and acked");
                        assertThat(OwnErrorHandler.CALLS).containsExactly(1);
                    } finally {
                        container.stop();
                    }
                });
    }

    @Configuration(proxyBeanMethods = false)
    static class OwnFactory {
        @Bean
        RatchetListenerContainerFactory ratchetListenerContainerFactory(
                RatchetListenerContainerFactoryConfigurer configurer, RatchetClient client) {
            RatchetListenerContainerFactory factory = new RatchetListenerContainerFactory();
            configurer.configure(factory, client);
            factory.getContainerProperties().setDeliveryConcurrency(7);
            return factory;
        }
    }

    @Test
    void anApplicationFactoryReplacesOursAndCanUseTheConfigurer() {
        runner.withUserConfiguration(OwnFactory.class)
                .withPropertyValues("ratchet.listener.ack-mode=batch")
                .run(context -> {
                    assertThat(context).hasSingleBean(RatchetListenerContainerFactory.class);
                    assertThat(
                                    context.getBean(RatchetListenerContainerFactory.class)
                                            .getContainerProperties()
                                            .getDeliveryConcurrency())
                            .isEqualTo(7);
                });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableRatchet
    static class OwnEnable {}

    @Test
    void theApplicationsEnableRatchetIsKept() {
        runner.withUserConfiguration(OwnEnable.class)
                .run(context ->
                        assertThat(context)
                                .hasSingleBean(RatchetListenerAnnotationBeanPostProcessor.class)
                                .hasSingleBean(RatchetListenerEndpointRegistry.class));
    }

    public static class Order {
        public String id;
    }

    static class Listeners {
        @RatchetListener(topic = "orders", subscription = "boot")
        void onOrder(Order order) {
            SEEN.add(order.id);
        }
    }

    @Test
    void listenerMethodsGetJsonThroughTheApplicationsJsonMapper() {
        SEEN.clear();
        runner.withBean(Listeners.class)
                .run(context -> {
                    subscription(0).push(1, "{\"id\":\"o-7\"}");
                    Wait.until(() -> SEEN.contains("o-7"), "call");
                    assertThat(
                                    context.getBean(RatchetListenerEndpointRegistry.class)
                                            .getListenerContainerIds())
                            .containsExactly("orders/boot");
                });
    }

    @Test
    void theConverterWithTheApplicationsJsonMapperStillReadsAndWritesProtobuf() {
        // Seconds 65 and nanos 66: the Protobuf bytes 08 41 10 42 are ASCII, "\bA\u0010B".
        Timestamp stamp = Timestamp.newBuilder().setSeconds(65).setNanos(66).build();
        runner.run(context -> {
            RatchetMessageConverter converter = context.getBean(RatchetMessageConverter.class);
            assertThat(converter.toValue("orders", stamp)).isEqualTo(stamp.toByteArray());
            assertThat(
                            converter
                                    .toMessage(
                                            FakeSubscription.delivery(1, "\bA\u0010B"),
                                            "orders",
                                            "boot",
                                            null,
                                            Timestamp.class)
                                    .getPayload())
                    .isEqualTo(stamp);
            assertThat(converter.toValue("orders", Map.of("n", 1)))
                    .isEqualTo("{\"n\":1}".getBytes(StandardCharsets.UTF_8));
        });
    }

    static class Failing {
        @RatchetListener(topic = "orders", subscription = "failing")
        void onValue(String value) {
            throw new IllegalArgumentException("cannot " + value);
        }
    }

    @Test
    void theListenersHealthIsDownWhileAContainerIsStoppedOnAnError() {
        runner.withBean(Failing.class)
                .withBean(
                        RatchetErrorHandler.class,
                        () ->
                                new DefaultRatchetErrorHandler(
                                        f -> ErrorDecision.STOP, new FixedBackOff(0, 0)))
                .run(context -> {
                    RatchetListenersHealthIndicator health =
                            context.getBean(RatchetListenersHealthIndicator.class);
                    assertThat(health.health().getStatus()).isEqualTo(Status.UP);
                    subscription(0).push(1, "x");
                    RatchetListenerContainer container =
                            context.getBean(RatchetListenerEndpointRegistry.class)
                                    .getListenerContainer("orders/failing")
                                    .orElseThrow();
                    Wait.until(() -> !container.isRunning(), "stop");
                    Health down = health.health();
                    assertThat(down.getStatus()).isEqualTo(Status.DOWN);
                    assertThat(down.getDetails())
                            .containsEntry("listeners", 1)
                            .containsEntry("running", 0);
                    @SuppressWarnings("unchecked")
                    Map<String, Map<String, Object>> stopped =
                            (Map<String, Map<String, Object>>) down.getDetails().get("stopped");
                    assertThat(stopped.get("orders/failing"))
                            .containsEntry("reason", "ERROR")
                            .containsEntry("cause", "java.lang.IllegalArgumentException: cannot x");

                    container.start();
                    assertThat(health.health().getStatus()).isEqualTo(Status.UP);
                });
    }

    @Test
    void theListenersHealthCanBeTurnedOff() {
        runner.withPropertyValues("management.health.ratchet.enabled=false")
                .run(context ->
                        assertThat(context).doesNotHaveBean(RatchetListenersHealthIndicator.class));
    }

    @Test
    void virtualThreadsRunTheListenersWhenBootsSwitchIsOn() {
        assumeTrue(Runtime.version().feature() >= 21, "virtual threads need Java 21");
        runner.withPropertyValues("spring.threads.virtual.enabled=true")
                .run(context -> {
                    ContainerProperties properties =
                            context.getBean(RatchetListenerContainerFactory.class)
                                    .getContainerProperties();
                    assertThat(properties.getListenerTaskExecutor())
                            .isInstanceOf(SimpleAsyncTaskExecutor.class);
                    DefaultRatchetListenerContainer container =
                            context.getBean(RatchetListenerContainerFactory.class)
                                    .createContainer("orders", "virtual");
                    List<Boolean> virtual = Collections.synchronizedList(new ArrayList<>());
                    container.setupMessageListener(
                            (DeliveryListener) d -> virtual.add(isVirtual(Thread.currentThread())));
                    container.start();

                    try {
                        subscription(0).push(1, "a");
                        Wait.until(() -> !virtual.isEmpty(), "call");
                        assertThat(virtual).containsExactly(true);
                    } finally {
                        container.stop();
                    }
                });
    }

    private static boolean isVirtual(Thread thread) {
        try {
            return (Boolean) Thread.class.getMethod("isVirtual").invoke(thread);
        } catch (ReflectiveOperationException e) {
            return false;
        }
    }
}
