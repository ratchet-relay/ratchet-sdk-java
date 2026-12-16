package com.ratchetrelay.spring.listener;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ratchetrelay.client.messaging.IncomingMessage;
import com.ratchetrelay.spring.core.FakeClient;
import com.ratchetrelay.spring.core.FakeSubscription;
import com.ratchetrelay.spring.core.RecordingObservations;
import com.ratchetrelay.spring.core.Wait;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.util.backoff.FixedBackOff;

/** Async listeners: futures in flight, outcomes on the consumer thread, stop and cancel. */
class AsyncListenerContainerTest {

    private final FakeClient fake = new FakeClient();
    private final List<String> received = Collections.synchronizedList(new ArrayList<>());

    /** The futures the listener handed out, in call order. */
    private final List<CompletableFuture<Void>> futures =
            Collections.synchronizedList(new ArrayList<>());

    private DefaultRatchetListenerContainer container;

    private DefaultRatchetListenerContainer container(ContainerProperties properties) {
        container =
                new DefaultRatchetListenerContainer(fake.client(), "orders", "billing", properties);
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

    /** A listener that records the value and hands out a future for the test to complete. */
    private AsyncDeliveryListener pending() {
        return d -> {
            received.add(text(d));
            CompletableFuture<Void> future = new CompletableFuture<>();
            futures.add(future);
            return future;
        };
    }

    @AfterEach
    void stop() {
        if (container != null) {
            container.stop();
        }
    }

    @Test
    void oneFutureInFlightByDefaultInSequenceOrderThenOneAck() {
        container().setupMessageListener(pending());
        container.start();
        FakeSubscription sub = subscription();
        sub.push(1, "a", "b", "c");

        for (int i = 0; i < 3; i++) {
            int called = i + 1;
            Wait.until(() -> futures.size() == called, "call " + called);
            assertThat(received).hasSize(called);
            assertThat(sub.acks).isEmpty();
            futures.get(i).complete(null);
        }

        Wait.until(() -> sub.acks.size() == 1, "ack");
        assertThat(received).containsExactly("a", "b", "c");
        assertThat(sub.acks).containsExactly(3L);
    }

    @Test
    void deliveryConcurrencyBoundsTheFuturesInFlightAndTheConsumerThreadMakesTheCalls() {
        ContainerProperties properties = new ContainerProperties();
        properties.setDeliveryConcurrency(2);
        Set<String> threads = ConcurrentHashMap.newKeySet();
        AsyncDeliveryListener listener = pending();
        container(properties)
                .setupMessageListener(
                        (AsyncDeliveryListener)
                                d -> {
                                    threads.add(Thread.currentThread().getName());
                                    return listener.onDelivery(d);
                                });
        container.start();
        FakeSubscription sub = subscription();
        sub.push(1, "a", "b", "c", "d");
        Wait.until(() -> futures.size() == 2, "two in flight");
        assertThat(received).containsExactly("a", "b");
        futures.get(1).complete(null);
        Wait.until(() -> futures.size() == 3, "a third once one completes");
        futures.get(0).complete(null);
        Wait.until(() -> futures.size() == 4, "the fourth");
        assertThat(sub.acks).isEmpty();
        futures.get(3).complete(null);
        futures.get(2).complete(null);
        Wait.until(() -> sub.acks.size() == 1, "ack");
        assertThat(sub.acks).containsExactly(4L);
        assertThat(threads).singleElement().asString().startsWith("ratchet-listener-");
    }

    @Test
    void aFailedFutureGoesToTheErrorHandlerOnTheConsumerThreadAndARetryCallsAgain() {
        Set<String> handlerThreads = ConcurrentHashMap.newKeySet();
        RatchetErrorHandler retries = retries(2, DeliveryRecoverers.STOP);
        container();
        List<Integer> attempts = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger calls = new AtomicInteger();
        container.setupMessageListener(
                (AsyncDeliveryListener)
                        d -> {
                            // Failed on another thread, as an application's future would be.
                            return CompletableFuture.runAsync(() -> {
                                if (calls.incrementAndGet() < 3) {
                                    throw new IllegalStateException("not yet");
                                }

                                received.add(text(d));
                            });
                        });
        container.setErrorHandler(failure -> {
            handlerThreads.add(Thread.currentThread().getName());
            attempts.add(failure.attempts());
            assertThat(failure.exception()).isInstanceOf(IllegalStateException.class);
            return retries.handle(failure);
        });
        container.start();
        FakeSubscription sub = subscription();
        sub.push(1, "a");
        Wait.until(() -> sub.acks.size() == 1, "ack");
        assertThat(calls).hasValue(3);
        assertThat(attempts).containsExactly(1, 2);
        assertThat(received).containsExactly("a");
        assertThat(handlerThreads).singleElement().asString().startsWith("ratchet-listener-");
    }

    @Test
    void aThrowingCallAndANullFutureAreHandledLikeFutures() {
        container().setErrorHandler(retries(0, DeliveryRecoverers.SKIP));
        container.setupMessageListener(
                (AsyncDeliveryListener)
                        d -> {
                            if (text(d).equals("bad")) {
                                throw new IllegalStateException("thrown before a future");
                            }

                            received.add(text(d));
                            return null;
                        });
        container.start();
        FakeSubscription sub = subscription();
        sub.push(1, "a", "bad", "c");
        Wait.until(() -> sub.acks.size() == 1, "ack");
        assertThat(received).containsExactly("a", "c");
        assertThat(container.isRunning()).isTrue();
    }

    @Test
    void aStopOutcomeStartsNoMoreLetsTheOpenOnesFinishAndDoesNotAck() {
        ContainerProperties properties = new ContainerProperties();
        properties.setDeliveryConcurrency(2);
        IllegalStateException failure = new IllegalStateException("broken");
        container(properties).setErrorHandler(retries(0, DeliveryRecoverers.STOP));
        container.setupMessageListener(pending());
        container.start();
        FakeSubscription sub = subscription();
        sub.push(1, "a", "b", "c", "d");
        Wait.until(() -> futures.size() == 2, "two in flight");
        futures.get(0).completeExceptionally(failure);
        // The open one must finish before the container stops.
        assertThat(container.isRunning()).isTrue();
        futures.get(1).complete(null);
        Wait.until(() -> !container.isRunning(), "stop");
        assertThat(received).containsExactly("a", "b");
        assertThat(sub.acks).isEmpty();
        assertThat(container.getStopCause()).containsSame(failure);
    }

    @Test
    void anAsyncBatchListenerGetsTheBatchAndTheAckWaitsForItsFuture() {
        AtomicInteger calls = new AtomicInteger();
        container().setErrorHandler(retries(1, DeliveryRecoverers.STOP));
        container.setupMessageListener(
                (AsyncBatchListener)
                        (deliveries, ack) -> {
                            assertThat(ack).isNull();
                            CompletableFuture<Void> future = new CompletableFuture<>();

                            if (calls.incrementAndGet() == 1) {
                                future.completeExceptionally(new IllegalStateException("retry"));
                            } else {
                                deliveries.forEach(d -> received.add(text(d)));
                                futures.add(future);
                            }

                            return future;
                        });
        container.start();
        FakeSubscription sub = subscription();
        sub.push(1, "a", "b");
        Wait.until(() -> futures.size() == 1, "the retry");
        assertThat(sub.acks).isEmpty();
        futures.get(0).complete(null);
        Wait.until(() -> sub.acks.size() == 1, "ack");
        assertThat(calls).hasValue(2);
        assertThat(received).containsExactly("a", "b");
    }

    @Test
    void manualAckModeHandsTheAsyncBatchListenerTheAck() {
        ContainerProperties properties = new ContainerProperties();
        properties.setAckMode(AckMode.MANUAL);
        container(properties)
                .setupMessageListener(
                        (AsyncBatchListener)
                                (deliveries, ack) -> CompletableFuture.runAsync(ack::acknowledge));
        container.start();
        FakeSubscription sub = subscription();
        sub.push(1, "a", "b");
        Wait.until(() -> sub.acks.size() == 1, "ack");
        assertThat(sub.acks).containsExactly(2L);
    }

    @Test
    void aStopPastTheShutdownTimeoutCancelsTheOpenFuturesAndDoesNotAck() {
        ContainerProperties properties = new ContainerProperties();
        properties.setShutdownTimeout(Duration.ofMillis(100));
        container(properties).setupMessageListener(pending());
        container.start();
        FakeSubscription sub = subscription();
        sub.push(1, "a", "b");
        Wait.until(() -> futures.size() == 1, "call");
        container.stop();
        assertThat(container.isRunning()).isFalse();
        assertThat(futures).singleElement().matches(CompletableFuture::isCancelled);
        assertThatThrownBy(() -> futures.get(0).join()).isInstanceOf(CancellationException.class);
        assertThat(sub.acks).isEmpty();
        container = null;
    }

    @Test
    void aFutureCancelledByTheStopIsNeitherRecoveredNorAcked() {
        ContainerProperties properties = new ContainerProperties();
        properties.setShutdownTimeout(Duration.ofMillis(100));
        List<ListenerFailure> handled = Collections.synchronizedList(new ArrayList<>());
        container(properties)
                .setErrorHandler(failure -> {
                    handled.add(failure);
                    return ErrorDecision.SKIP;
                });
        container.setupMessageListener(pending());
        container.start();
        FakeSubscription sub = subscription();
        sub.push(1, "a");
        Wait.until(() -> futures.size() == 1, "call");
        container.stop();
        assertThat(futures.get(0)).isCancelled();
        assertThat(handled).isEmpty();
        assertThat(sub.acks).isEmpty();
        container = null;
    }

    @Test
    void theObservationOfAnAsyncDeliveryStopsWhenItsOutcomeIsKnown() {
        RecordingObservations observations = new RecordingObservations();
        ContainerProperties properties = new ContainerProperties();
        properties.setObservationEnabled(true);
        container(properties).setObservationRegistry(observations.registry);
        container.setErrorHandler(retries(0, DeliveryRecoverers.SKIP));
        container.setupMessageListener(pending());
        container.start();
        FakeSubscription sub = subscription();
        sub.push(1, "a", "b");
        Wait.until(() -> futures.size() == 1, "call");
        assertThat(observations.startThreads).hasSize(1);
        assertThat(observations.stopped).isEmpty();
        futures.get(0).complete(null);
        Wait.until(() -> futures.size() == 2, "second call");
        IllegalStateException failure = new IllegalStateException("skipped");
        futures.get(1).completeExceptionally(failure);
        Wait.until(() -> sub.acks.size() == 1, "ack");
        assertThat(observations.stopped).hasSize(2);
        assertThat(observations.stopped.get(0).getError()).isNull();
        assertThat(observations.stopped.get(1).getError()).isSameAs(failure);
    }

    @Test
    void refusesAListenerOfSeveralKindsAndSettingsThatDoNotSuitIt() {
        assertThatThrownBy(() -> container().setupMessageListener(new Both()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not several");
        ContainerProperties manual = new ContainerProperties();
        manual.setAckMode(AckMode.MANUAL);
        assertThatThrownBy(() -> container(manual).setupMessageListener(pending()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("MANUAL");
        ContainerProperties concurrent = new ContainerProperties();
        concurrent.setDeliveryConcurrency(2);
        assertThatThrownBy(() ->
                        container(concurrent)
                                .setupMessageListener(
                                        (AsyncBatchListener) (deliveries, ack) -> null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("delivery concurrency");
        container = null;
    }

    private static final class Both implements DeliveryListener, AsyncBatchListener {
        @Override
        public void onDelivery(IncomingMessage delivery) {}

        @Override
        public CompletableFuture<?> onBatch(
                List<IncomingMessage> deliveries, Acknowledgment acknowledgment) {
            return null;
        }
    }
}
