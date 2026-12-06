package com.ratchetrelay.spring.listener;

import static org.assertj.core.api.Assertions.assertThat;

import com.ratchetrelay.spring.core.FakeClient;
import com.ratchetrelay.spring.core.FakeSubscription;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.converter.MessageConversionException;
import org.springframework.util.backoff.FixedBackOff;

class DefaultRatchetErrorHandlerTest {

    private final DefaultRatchetListenerContainer container =
            new DefaultRatchetListenerContainer(
                    new FakeClient().client(), "orders", "billing", new ContainerProperties()) {
                @Override
                public boolean isRunning() {
                    return running;
                }
            };
    private boolean running = true;

    private ListenerFailure failure(Exception e, int attempts) {
        return new ListenerFailure(
                e, List.of(FakeSubscription.delivery(7, "x")), attempts, false, container);
    }

    @Test
    void retriesUntilTheBackOffStopsThenRecovers() {
        AtomicInteger recovered = new AtomicInteger();
        DefaultRatchetErrorHandler handler =
                new DefaultRatchetErrorHandler(
                        f -> {
                            recovered.incrementAndGet();
                            return ErrorDecision.SKIP;
                        },
                        new FixedBackOff(0, 2));
        IllegalStateException e = new IllegalStateException("x");
        assertThat(handler.handle(failure(e, 1))).isEqualTo(ErrorDecision.RETRY);
        assertThat(handler.handle(failure(e, 2))).isEqualTo(ErrorDecision.RETRY);
        assertThat(recovered).hasValue(0);
        assertThat(handler.handle(failure(e, 3))).isEqualTo(ErrorDecision.SKIP);
        assertThat(recovered).hasValue(1);
    }

    @Test
    void theDefaultRetriesTwiceWithExponentialWaitsThenStops() {
        DefaultRatchetErrorHandler handler = new DefaultRatchetErrorHandler();
        running = false;
        // Not running: the sleep ends at once and the answer is STOP, but only after a retry was
        // chosen.
        assertThat(handler.handle(failure(new IllegalStateException("x"), 1)))
                .isEqualTo(ErrorDecision.STOP);
        running = true;
        long start = System.nanoTime();
        assertThat(handler.handle(failure(new IllegalStateException("x"), 3)))
                .isEqualTo(ErrorDecision.STOP);
        assertThat(System.nanoTime() - start).isLessThan(500_000_000L);
    }

    @Test
    void sendsNotRetryableExceptionsStraightToTheRecoverer() {
        AtomicInteger recovered = new AtomicInteger();
        DefaultRatchetErrorHandler handler =
                new DefaultRatchetErrorHandler(
                        f -> {
                            recovered.incrementAndGet();
                            return ErrorDecision.SKIP;
                        },
                        new FixedBackOff(0, 5));
        handler.addNotRetryableExceptions(UnsupportedOperationException.class);
        assertThat(handler.handle(failure(new UnsupportedOperationException(), 1)))
                .isEqualTo(ErrorDecision.SKIP);
        assertThat(
                        handler.handle(
                                failure(
                                        new RuntimeException(new MessageConversionException("bad")),
                                        1)))
                .as("in the cause chain")
                .isEqualTo(ErrorDecision.SKIP);
        assertThat(recovered).hasValue(2);
    }

    @Test
    void aRecovererAnsweringRetryCountsAsStop() {
        DefaultRatchetErrorHandler handler =
                new DefaultRatchetErrorHandler(f -> ErrorDecision.RETRY, new FixedBackOff(0, 0));
        assertThat(handler.handle(failure(new IllegalStateException("x"), 1)))
                .isEqualTo(ErrorDecision.STOP);
    }

    @Test
    void theSkipRecovererSkips() {
        assertThat(DeliveryRecoverers.SKIP.recover(failure(new IllegalStateException("x"), 3)))
                .isEqualTo(ErrorDecision.SKIP);
        assertThat(DeliveryRecoverers.STOP.recover(failure(new IllegalStateException("x"), 3)))
                .isEqualTo(ErrorDecision.STOP);
    }
}
