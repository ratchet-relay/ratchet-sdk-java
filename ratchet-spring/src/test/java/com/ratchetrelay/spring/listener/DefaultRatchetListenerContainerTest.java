package com.ratchetrelay.spring.listener;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ratchetrelay.client.exception.ConnectionException;
import com.ratchetrelay.client.exception.ErrorCode;
import com.ratchetrelay.client.exception.ServerException;
import com.ratchetrelay.client.exception.SubscriptionEndedException;
import com.ratchetrelay.client.messaging.IncomingMessage;
import com.ratchetrelay.spring.config.RatchetListenerContainerFactory;
import com.ratchetrelay.spring.core.FakeClient;
import com.ratchetrelay.spring.core.FakeSubscription;
import com.ratchetrelay.spring.core.RecordingObservations;
import com.ratchetrelay.spring.core.Wait;
import com.ratchetrelay.spring.support.micrometer.DefaultRatchetListenerObservationConvention;
import com.ratchetrelay.spring.support.micrometer.RatchetReceiverContext;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEvent;
import org.springframework.messaging.converter.MessageConversionException;
import org.springframework.util.backoff.FixedBackOff;

class DefaultRatchetListenerContainerTest {

    private final FakeClient fake = new FakeClient();
    private final List<RatchetListenerStoppedEvent> events =
            Collections.synchronizedList(new ArrayList<>());
    private final List<String> received = Collections.synchronizedList(new ArrayList<>());
    private DefaultRatchetListenerContainer container;

    private DefaultRatchetListenerContainer container(ContainerProperties properties) {
        container =
                new DefaultRatchetListenerContainer(fake.client(), "orders", "billing", properties);
        container.setApplicationEventPublisher(
                event -> events.add((RatchetListenerStoppedEvent) event));
        return container;
    }

    private DefaultRatchetListenerContainer container() {
        return container(new ContainerProperties());
    }

    private FakeSubscription subscription() {
        Wait.until(() -> !fake.subscriptions.isEmpty(), "subscribe");
        return (FakeSubscription) fake.subscriptions.get(fake.subscriptions.size() - 1);
    }

    private static String text(IncomingMessage d) {
        return new String(d.value(), StandardCharsets.UTF_8);
    }

    private static RatchetErrorHandler retries(int retries, DeliveryRecoverer recoverer) {
        return new DefaultRatchetErrorHandler(recoverer, new FixedBackOff(0, retries));
    }

    @AfterEach
    void stop() {
        if (container != null) {
            container.stop();
        }
    }

    @Test
    void callsTheListenerInOrderOnOneThreadThenAcksTheBatch() {
        Set<String> threads = ConcurrentHashMap.newKeySet();
        container()
                .setupMessageListener(
                        (DeliveryListener)
                                d -> {
                                    threads.add(Thread.currentThread().getName());
                                    received.add(text(d));
                                });
        container.start();
        assertThat(container.isRunning()).isTrue();
        FakeSubscription sub = subscription();
        sub.push(1, "a", "b", "c");
        sub.push(4, "d");
        Wait.until(() -> sub.acks.size() == 2, "two acks");
        assertThat(received).containsExactly("a", "b", "c", "d");
        assertThat(sub.acks).containsExactly(3L, 4L);
        assertThat(threads)
                .singleElement()
                .asString()
                .startsWith("ratchet-listener-orders/billing-");
        assertThat(fake.calls).contains("subscribe orders/billing");
    }

    @Test
    void retriesInPlaceThenGoesOn() {
        AtomicInteger calls = new AtomicInteger();
        container().setErrorHandler(retries(2, DeliveryRecoverers.STOP));
        container.setupMessageListener(
                (DeliveryListener)
                        d -> {
                            if (calls.incrementAndGet() < 3) {
                                throw new IllegalStateException("not yet");
                            }

                            received.add(text(d));
                        });
        container.start();
        FakeSubscription sub = subscription();
        sub.push(1, "a");
        Wait.until(() -> sub.acks.size() == 1, "ack");
        assertThat(calls).hasValue(3);
        assertThat(received).containsExactly("a");
        assertThat(container.isRunning()).isTrue();
    }

    @Test
    void stopsWithoutAckingWhenTheRetriesAreUsedUp() {
        AtomicInteger calls = new AtomicInteger();
        container().setErrorHandler(retries(2, DeliveryRecoverers.STOP));
        container.setupMessageListener(
                (DeliveryListener)
                        d -> {
                            calls.incrementAndGet();
                            throw new IllegalStateException("broken");
                        });
        container.start();
        FakeSubscription sub = subscription();
        sub.push(1, "a", "b");
        Wait.until(() -> !container.isRunning(), "stop");
        assertThat(calls).hasValue(3);
        assertThat(sub.acks).isEmpty();
        assertThat(sub.isClosed()).isTrue();
        assertThat(container.getStopCause()).get().isInstanceOf(IllegalStateException.class);
        Wait.until(() -> events.size() == 1, "event");
        assertThat(events.get(0).getReason()).isEqualTo(RatchetListenerStoppedEvent.Reason.ERROR);
        assertThat(events.get(0).getListenerId()).isEqualTo("orders/billing");
        assertThat(events.get(0).getCause()).containsSame(container.getStopCause().get());
    }

    @Test
    void skipsWithTheSkipRecovererAndAcks() {
        container().setErrorHandler(retries(1, DeliveryRecoverers.SKIP));
        container.setupMessageListener(
                (DeliveryListener)
                        d -> {
                            if (text(d).equals("bad")) {
                                throw new IllegalStateException("bad value");
                            }

                            received.add(text(d));
                        });
        container.start();
        FakeSubscription sub = subscription();
        sub.push(1, "a", "bad", "c");
        Wait.until(() -> sub.acks.size() == 1, "ack");
        assertThat(received).containsExactly("a", "c");
        assertThat(sub.acks).containsExactly(3L);
    }

    @Test
    void doesNotRetryAConversionFailure() {
        AtomicInteger calls = new AtomicInteger();
        container().setErrorHandler(retries(5, DeliveryRecoverers.STOP));
        container.setupMessageListener(
                (DeliveryListener)
                        d -> {
                            calls.incrementAndGet();
                            throw new MessageConversionException("not JSON");
                        });
        container.start();
        subscription().push(1, "a");
        Wait.until(() -> !container.isRunning(), "stop");
        assertThat(calls).hasValue(1);
    }

    @Test
    void aRecovererThatAnswersRetryStops() {
        container().setErrorHandler(retries(0, failure -> ErrorDecision.RETRY));
        container.setupMessageListener(
                (DeliveryListener)
                        d -> {
                            throw new IllegalStateException("broken");
                        });
        container.start();
        subscription().push(1, "a");
        Wait.until(() -> !container.isRunning(), "stop");
        assertThat(container.getStopCause()).isPresent();
    }

    @Test
    void anErrorHandlerThatThrowsStops() {
        container()
                .setErrorHandler(failure -> {
                    throw new IllegalArgumentException("handler broke");
                });
        container.setupMessageListener(
                (DeliveryListener)
                        d -> {
                            throw new IllegalStateException("broken");
                        });
        container.start();
        subscription().push(1, "a");
        Wait.until(() -> !container.isRunning(), "stop");
        assertThat(container.getStopCause()).get().isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void batchListenerGetsTheBatchAndTheContainerAcks() {
        List<Integer> sizes = Collections.synchronizedList(new ArrayList<>());
        container()
                .setupMessageListener(
                        (BatchListener)
                                (deliveries, ack) -> {
                                    assertThat(ack).isNull();
                                    sizes.add(deliveries.size());
                                });
        container.start();
        FakeSubscription sub = subscription();
        sub.push(1, "a", "b", "c");
        Wait.until(() -> sub.acks.size() == 1, "ack");
        assertThat(sizes).containsExactly(3);
        assertThat(sub.acks).containsExactly(3L);
    }

    @Test
    void batchListenerFailureRetriesTheWholeBatch() {
        List<Integer> sizes = Collections.synchronizedList(new ArrayList<>());
        container().setErrorHandler(retries(1, DeliveryRecoverers.STOP));
        container.setupMessageListener(
                (BatchListener)
                        (deliveries, ack) -> {
                            sizes.add(deliveries.size());

                            if (sizes.size() == 1) {
                                throw new IllegalStateException("first try");
                            }
                        });
        container.start();
        FakeSubscription sub = subscription();
        sub.push(1, "a", "b");
        Wait.until(() -> sub.acks.size() == 1, "ack");
        assertThat(sizes).containsExactly(2, 2);
    }

    @Test
    void manualAckModeLeavesTheAckToTheListener() {
        ContainerProperties properties = new ContainerProperties();
        properties.setAckMode(AckMode.MANUAL);
        CountDownLatch handled = new CountDownLatch(2);
        container(properties)
                .setupMessageListener(
                        (BatchListener)
                                (deliveries, ack) -> {
                                    if (text(deliveries.get(0)).equals("ack")) {
                                        ack.acknowledge();
                                    }

                                    handled.countDown();
                                });
        container.start();
        FakeSubscription sub = subscription();
        sub.push(1, "no");
        sub.push(2, "ack");
        Wait.until(() -> handled.getCount() == 0, "two batches");
        Wait.until(() -> sub.acks.size() == 1, "ack");
        assertThat(sub.acks).containsExactly(2L);
    }

    @Test
    void manualAckModeAcksUpToASequenceOfTheBatch() {
        ContainerProperties properties = new ContainerProperties();
        properties.setAckMode(AckMode.MANUAL);
        AtomicReference<Throwable> refused = new AtomicReference<>();
        container(properties)
                .setupMessageListener(
                        (BatchListener)
                                (deliveries, ack) -> {
                                    ack.acknowledgeTo(deliveries.get(1).sequence());

                                    try {
                                        ack.acknowledgeTo(8);
                                    } catch (IllegalArgumentException e) {
                                        refused.set(e);
                                    }
                                });
        container.start();
        FakeSubscription sub = subscription();
        sub.push(5, "a", "b", "c");
        Wait.until(() -> refused.get() != null, "the refused ack");
        assertThat(sub.acks).containsExactly(6L);
        assertThat(refused.get()).hasMessageContaining("8 is not in this batch (5 to 7)");
    }

    @Test
    void refusesSettingsThatDoNotSuitTheListener() {
        ContainerProperties manual = new ContainerProperties();
        manual.setAckMode(AckMode.MANUAL);
        assertThatThrownBy(() -> container(manual).setupMessageListener((DeliveryListener) d -> {}))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("MANUAL");

        ContainerProperties concurrent = new ContainerProperties();
        concurrent.setDeliveryConcurrency(2);
        assertThatThrownBy(() ->
                        container(concurrent).setupMessageListener((BatchListener) (d, a) -> {}))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("delivery concurrency");

        assertThatThrownBy(() -> container().setupMessageListener("not a listener"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> container().start())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no listener");
        container = null;
    }

    @Test
    void deliveryConcurrencyRunsWorkersAndAcksOnceFromTheConsumerThread() throws Exception {
        ContainerProperties properties = new ContainerProperties();
        properties.setDeliveryConcurrency(3);
        AtomicInteger running = new AtomicInteger();
        AtomicInteger most = new AtomicInteger();
        Set<String> threads = ConcurrentHashMap.newKeySet();
        container(properties)
                .setupMessageListener(
                        (DeliveryListener)
                                d -> {
                                    int now = running.incrementAndGet();
                                    most.accumulateAndGet(now, Math::max);
                                    threads.add(Thread.currentThread().getName());

                                    try {
                                        Thread.sleep(50);
                                    } catch (InterruptedException e) {
                                        Thread.currentThread().interrupt();
                                    }

                                    received.add(text(d));
                                    running.decrementAndGet();
                                });
        container.start();
        FakeSubscription sub = subscription();
        sub.push(1, "a", "b", "c", "d", "e", "f", "g", "h", "i");
        Wait.until(() -> sub.acks.size() == 1, "ack");
        assertThat(received).containsExactlyInAnyOrder("a", "b", "c", "d", "e", "f", "g", "h", "i");
        assertThat(most.get()).isBetween(2, 3);
        assertThat(threads.size()).isGreaterThan(1);
        assertThat(sub.acks).containsExactly(9L);
    }

    @Test
    void deliveryConcurrencyStopStartsNoMoreAndDoesNotAck() {
        ContainerProperties properties = new ContainerProperties();
        properties.setDeliveryConcurrency(2);
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch slowStarted = new CountDownLatch(1);
        container(properties).setErrorHandler(retries(0, DeliveryRecoverers.STOP));
        container.setupMessageListener(
                (DeliveryListener)
                        d -> {
                            calls.incrementAndGet();

                            if (text(d).equals("bad")) {
                                // Fails only once the second worker runs: a failure before it
                                // would stop the batch with one call, which is right too.
                                try {
                                    slowStarted.await(5, TimeUnit.SECONDS);
                                } catch (InterruptedException e) {
                                    Thread.currentThread().interrupt();
                                }

                                throw new IllegalStateException("bad value");
                            }

                            slowStarted.countDown();

                            try {
                                Thread.sleep(300);
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                            }
                        });
        container.start();
        FakeSubscription sub = subscription();
        sub.push(1, "bad", "slow", "x", "y", "z");
        Wait.until(() -> !container.isRunning(), "stop");
        assertThat(calls).hasValue(2);
        assertThat(sub.acks).isEmpty();
        assertThat(container.getStopCause().get()).hasMessage("bad value");
    }

    @Test
    void observesEachDeliveryToASingleListenerAndASkipIsTheError() {
        RecordingObservations observations = new RecordingObservations();
        ContainerProperties properties = new ContainerProperties();
        properties.setObservationEnabled(true);
        container(properties).setObservationRegistry(observations.registry);
        container.setListenerId("billing-listener");
        container.setErrorHandler(retries(1, DeliveryRecoverers.SKIP));
        IllegalStateException failure = new IllegalStateException("bad value");
        container.setupMessageListener(
                (DeliveryListener)
                        d -> {
                            if (text(d).equals("bad")) {
                                throw failure;
                            }
                        });
        container.start();
        FakeSubscription sub = subscription();
        sub.push(7, "a", "bad");
        Wait.until(() -> sub.acks.size() == 1, "ack");
        assertThat(observations.stopped).hasSize(2);
        RatchetReceiverContext first = (RatchetReceiverContext) observations.stopped.get(0);
        assertThat(first.getName()).isEqualTo("ratchet.listener");
        assertThat(first.getContextualName()).isEqualTo("process orders");
        assertThat(first.getDelivery().sequence()).isEqualTo(7);
        assertThat(first.getError()).isNull();
        assertThat(RecordingObservations.low(first))
                .containsExactly(
                        Map.entry("messaging.destination.name", "orders"),
                        Map.entry("messaging.operation", "process"),
                        Map.entry("messaging.system", "ratchet"),
                        Map.entry("ratchet.listener.id", "billing-listener"),
                        Map.entry("ratchet.subscription", "billing"));
        assertThat(RecordingObservations.high(first))
                .containsExactly(
                        Map.entry(
                                "messaging.message.id", first.getDelivery().messageId().toString()),
                        Map.entry("ratchet.sequence", "7"));
        assertThat(observations.stopped.get(1).getError()).isSameAs(failure);
        assertThat(observations.startThreads)
                .allMatch(name -> name.startsWith("ratchet-listener-billing-listener-"));
    }

    @Test
    void aDeliveryRetriedToSuccessIsOneObservationWithoutError() {
        RecordingObservations observations = new RecordingObservations();
        ContainerProperties properties = new ContainerProperties();
        properties.setObservationEnabled(true);
        container(properties).setObservationRegistry(observations.registry);
        container.setErrorHandler(retries(2, DeliveryRecoverers.STOP));
        AtomicInteger calls = new AtomicInteger();
        container.setupMessageListener(
                (DeliveryListener)
                        d -> {
                            if (calls.incrementAndGet() < 3) {
                                throw new IllegalStateException("not yet");
                            }
                        });
        container.start();
        FakeSubscription sub = subscription();
        sub.push(1, "a");
        Wait.until(() -> sub.acks.size() == 1, "ack");
        assertThat(calls).hasValue(3);
        assertThat(observations.stopped).singleElement();
        assertThat(observations.stopped.get(0).getError()).isNull();
    }

    @Test
    void aStopIsTheObservationsError() {
        RecordingObservations observations = new RecordingObservations();
        ContainerProperties properties = new ContainerProperties();
        properties.setObservationEnabled(true);
        container(properties).setObservationRegistry(observations.registry);
        container.setErrorHandler(retries(0, DeliveryRecoverers.STOP));
        IllegalStateException failure = new IllegalStateException("broken");
        container.setupMessageListener(
                (DeliveryListener)
                        d -> {
                            throw failure;
                        });
        container.start();
        subscription().push(1, "a", "b");
        Wait.until(() -> !container.isRunning(), "stop");
        assertThat(observations.stopped).singleElement();
        assertThat(observations.stopped.get(0).getError()).isSameAs(failure);
    }

    @Test
    void deliveriesOnWorkersAreObservedOnTheWorkerThreads() {
        RecordingObservations observations = new RecordingObservations();
        ContainerProperties properties = new ContainerProperties();
        properties.setObservationEnabled(true);
        properties.setDeliveryConcurrency(3);
        container(properties).setObservationRegistry(observations.registry);
        Set<String> listenerThreads = ConcurrentHashMap.newKeySet();
        container.setupMessageListener(
                (DeliveryListener) d -> listenerThreads.add(Thread.currentThread().getName()));
        container.start();
        FakeSubscription sub = subscription();
        sub.push(1, "a", "b", "c", "d", "e", "f");
        Wait.until(() -> sub.acks.size() == 1, "ack");
        assertThat(observations.stopped).hasSize(6);
        assertThat(Set.copyOf(observations.startThreads)).isEqualTo(listenerThreads);
    }

    @Test
    void batchListenersAndContainersWithObservationsOffAreNotObserved() {
        RecordingObservations observations = new RecordingObservations();
        ContainerProperties properties = new ContainerProperties();
        properties.setObservationEnabled(true);
        container(properties).setObservationRegistry(observations.registry);
        container.setupMessageListener((BatchListener) (deliveries, ack) -> {});
        container.start();
        FakeSubscription sub = subscription();
        sub.push(1, "a", "b");
        Wait.until(() -> sub.acks.size() == 1, "ack");
        container.stop();
        container(new ContainerProperties()).setObservationRegistry(observations.registry);
        container.setupMessageListener((DeliveryListener) d -> {});
        container.start();
        FakeSubscription second = subscription();
        second.push(3, "c");
        Wait.until(() -> second.acks.size() == 1, "ack");
        assertThat(observations.stopped).isEmpty();
    }

    @Test
    void theFactoryGivesEachContainerTheObservationSettingsAndRegistry() {
        RecordingObservations observations = new RecordingObservations();
        DefaultRatchetListenerObservationConvention convention =
                new DefaultRatchetListenerObservationConvention();
        RatchetListenerContainerFactory factory = new RatchetListenerContainerFactory();
        factory.setClient(fake.client());
        factory.setObservationRegistry(observations.registry);
        factory.getContainerProperties().setObservationEnabled(true);
        factory.getContainerProperties().setObservationConvention(convention);
        container = factory.createContainer("orders", "billing");
        assertThat(container.getContainerProperties())
                .isNotSameAs(factory.getContainerProperties());
        assertThat(container.getContainerProperties().isObservationEnabled()).isTrue();
        assertThat(container.getContainerProperties().getObservationConvention())
                .isSameAs(convention);
        container.setupMessageListener((DeliveryListener) d -> {});
        container.start();
        FakeSubscription sub = subscription();
        sub.push(1, "a");
        Wait.until(() -> sub.acks.size() == 1, "ack");
        assertThat(observations.stopped).singleElement();
    }

    @Test
    void anEndedSubscriptionStopsTheContainer() {
        container().setupMessageListener((DeliveryListener) d -> {});
        container.start();
        subscription().end();
        Wait.until(() -> !container.isRunning(), "stop");
        assertThat(container.getStopCause()).get().isInstanceOf(SubscriptionEndedException.class);
        Wait.until(() -> events.size() == 1, "event");
        assertThat(events.get(0).getReason())
                .isEqualTo(RatchetListenerStoppedEvent.Reason.SUBSCRIPTION_ENDED);
    }

    @Test
    void stopLetsTheBatchInHandFinishAndAcksIt() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        container()
                .setupMessageListener(
                        (DeliveryListener)
                                d -> {
                                    started.countDown();

                                    try {
                                        Thread.sleep(200);
                                    } catch (InterruptedException e) {
                                        Thread.currentThread().interrupt();
                                    }

                                    received.add(text(d));
                                });
        container.start();
        FakeSubscription sub = subscription();
        sub.push(1, "a", "b");
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
        container.stop();
        assertThat(received).containsExactly("a", "b");
        assertThat(sub.acks).containsExactly(2L);
        assertThat(sub.isClosed()).isTrue();
        assertThat(container.isRunning()).isFalse();
        assertThat(container.getStopCause()).isEmpty();
        assertThat(events)
                .singleElement()
                .extracting(RatchetListenerStoppedEvent::getReason)
                .isEqualTo(RatchetListenerStoppedEvent.Reason.NORMAL);
    }

    @Test
    void stopWakesAnIdleTake() {
        container().setupMessageListener((DeliveryListener) d -> {});
        container.start();
        FakeSubscription sub = subscription();
        long start = System.nanoTime();
        container.stop();
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
        assertThat(sub.isClosed()).isTrue();
    }

    @Test
    void stopWakesTheBackoffSleepAndDoesNotAck() throws Exception {
        CountDownLatch failed = new CountDownLatch(1);
        container()
                .setErrorHandler(
                        new DefaultRatchetErrorHandler(
                                DeliveryRecoverers.STOP, new FixedBackOff(60_000, 3)));
        container.setupMessageListener(
                (DeliveryListener)
                        d -> {
                            failed.countDown();
                            throw new IllegalStateException("broken");
                        });
        container.start();
        FakeSubscription sub = subscription();
        sub.push(1, "a");
        assertThat(failed.await(5, TimeUnit.SECONDS)).isTrue();
        Thread.sleep(100);
        long start = System.nanoTime();
        container.stop();
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
        assertThat(sub.acks).isEmpty();
        assertThat(container.getStopCause()).isEmpty();
        assertThat(events)
                .extracting(RatchetListenerStoppedEvent::getReason)
                .containsExactly(RatchetListenerStoppedEvent.Reason.NORMAL);
    }

    @Test
    void stopInterruptsAfterTheShutdownTimeout() throws Exception {
        ContainerProperties properties = new ContainerProperties();
        properties.setShutdownTimeout(Duration.ofMillis(200));
        CountDownLatch started = new CountDownLatch(1);
        AtomicInteger interrupted = new AtomicInteger();
        container(properties)
                .setupMessageListener(
                        (DeliveryListener)
                                d -> {
                                    started.countDown();

                                    try {
                                        Thread.sleep(60_000);
                                    } catch (InterruptedException e) {
                                        interrupted.incrementAndGet();
                                        Thread.currentThread().interrupt();
                                        throw new IllegalStateException("interrupted");
                                    }
                                });
        container.start();
        FakeSubscription sub = subscription();
        sub.push(1, "a");
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
        long start = System.nanoTime();
        container.stop();
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
        assertThat(interrupted).hasValue(1);
        assertThat(sub.acks).isEmpty();
        assertThat(container.getStopCause()).isEmpty();
    }

    @Test
    void triesTheSubscribeAgainWhileNoNodeAnswers() {
        AtomicInteger tries = new AtomicInteger();
        fake.subscribe =
                (topic, name) -> {
                    if (tries.incrementAndGet() < 3) {
                        throw new ConnectionException("no node answers");
                    }

                    return new FakeSubscription(topic, name);
                };
        container().setupMessageListener((DeliveryListener) d -> received.add(text(d)));
        container.start();
        FakeSubscription sub = subscription();
        sub.push(1, "a");
        Wait.until(() -> sub.acks.size() == 1, "ack");
        assertThat(tries).hasValue(3);
        assertThat(container.isRunning()).isTrue();
    }

    @Test
    void aRefusedSubscribeStopsTheContainer() {
        fake.subscribe =
                (topic, name) -> {
                    throw new ServerException(ErrorCode.DENIED, 2, "subscribe");
                };
        container().setupMessageListener((DeliveryListener) d -> {});
        container.start();
        Wait.until(() -> !container.isRunning(), "stop");
        assertThat(container.getStopCause()).get().isInstanceOf(ServerException.class);
        Wait.until(() -> events.size() == 1, "event");
        assertThat(events.get(0).getReason()).isEqualTo(RatchetListenerStoppedEvent.Reason.ERROR);
    }

    @Test
    void aRestartClearsTheStopCauseAndResumes() {
        AtomicInteger calls = new AtomicInteger();
        container().setErrorHandler(retries(0, DeliveryRecoverers.STOP));
        container.setupMessageListener(
                (DeliveryListener)
                        d -> {
                            if (calls.incrementAndGet() == 1) {
                                throw new IllegalStateException("first");
                            }

                            received.add(text(d));
                        });
        container.start();
        subscription().push(1, "a");
        Wait.until(() -> !container.isRunning(), "stop");
        assertThat(container.getStopCause()).isPresent();

        container.start();
        assertThat(container.getStopCause()).isEmpty();
        Wait.until(() -> fake.subscriptions.size() == 2, "second subscribe");
        FakeSubscription again = subscription();
        again.push(1, "a");
        Wait.until(() -> again.acks.size() == 1, "ack");
        assertThat(received).containsExactly("a");
    }

    @Test
    void aListenerMayStopItsOwnContainer() {
        container().setupMessageListener((DeliveryListener) d -> container.stop());
        container.start();
        FakeSubscription sub = subscription();
        sub.push(1, "a", "b");
        Wait.until(() -> sub.isClosed(), "closed");
        assertThat(container.isRunning()).isFalse();
        assertThat(container.getStopCause()).isEmpty();
    }

    @Test
    void aSecondStartOrStopDoesNothing() {
        container().setupMessageListener((DeliveryListener) d -> {});
        container.start();
        container.start();
        subscription();
        container.stop();
        container.stop();
        assertThat(fake.subscriptions).hasSize(1);
        assertThat(events).hasSize(1);
        assertThat(events.get(0)).isInstanceOf(ApplicationEvent.class);
    }
}
