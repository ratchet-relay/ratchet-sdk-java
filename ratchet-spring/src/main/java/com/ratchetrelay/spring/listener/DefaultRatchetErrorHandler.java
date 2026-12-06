package com.ratchetrelay.spring.listener;

import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import org.springframework.core.log.LogAccessor;
import org.springframework.messaging.converter.MessageConversionException;
import org.springframework.messaging.handler.invocation.MethodArgumentResolutionException;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.BackOffExecution;
import org.springframework.util.backoff.ExponentialBackOff;

/**
 * Retries a failed listener call in place with a backoff, then hands the deliveries to a
 * {@link DeliveryRecoverer}.
 *
 * <p>The default: an {@link ExponentialBackOff} of 1 second, times 2, at most 10 seconds, 3 attempts in
 * all (the first call and 2 retries), then {@link DeliveryRecoverers#STOP}. Exceptions that a retry
 * cannot cure go to the recoverer at once: by default spring-messaging's
 * {@link MessageConversionException} and {@link MethodArgumentResolutionException}, anywhere in the
 * cause chain.
 *
 * <p>The backoff sleep wakes when the container stops; the handler then answers {@code STOP}, which
 * the stopping container takes as part of its shutdown, not as an error. The batch is not acked and
 * comes again. The handler keeps no state, so one instance may serve many containers and workers.
 */
public class DefaultRatchetErrorHandler implements RatchetErrorHandler {

    private static final LogAccessor LOG = new LogAccessor(DefaultRatchetErrorHandler.class);
    private static final long SLEEP_SLICE_MS = 100;

    private final DeliveryRecoverer recoverer;
    private final BackOff backOff;
    private final Set<Class<? extends Exception>> notRetryable = new LinkedHashSet<>();

    /** The default: exponential backoff, 3 attempts in all, then stop. */
    public DefaultRatchetErrorHandler() {
        this(DeliveryRecoverers.STOP, defaultBackOff());
    }

    /**
     * A handler with a recoverer and a backoff of its own.
     *
     * @param recoverer what to do when the retries are used up
     * @param backOff   the waits between attempts; its execution's {@code STOP} ends the retries
     */
    public DefaultRatchetErrorHandler(DeliveryRecoverer recoverer, BackOff backOff) {
        this.recoverer = Objects.requireNonNull(recoverer, "recoverer");
        this.backOff = Objects.requireNonNull(backOff, "backOff");
        notRetryable.add(MessageConversionException.class);
        notRetryable.add(MethodArgumentResolutionException.class);
    }

    /**
     * Adds exceptions that go to the recoverer without a retry.
     *
     * @param exceptionTypes the types; their subclasses match too
     */
    @SafeVarargs
    public final void addNotRetryableExceptions(Class<? extends Exception>... exceptionTypes) {
        for (Class<? extends Exception> type : exceptionTypes) {
            notRetryable.add(Objects.requireNonNull(type, "exceptionType"));
        }
    }

    @Override
    public ErrorDecision handle(ListenerFailure failure) {
        if (!isRetryable(failure.exception())) {
            return recover(failure);
        }

        long wait = waitBefore(failure.attempts() + 1);

        if (wait == BackOffExecution.STOP) {
            return recover(failure);
        }

        LOG.warn(
                failure.exception(),
                () ->
                        "Listener "
                                + failure.container().getListenerId()
                                + " failed (attempt "
                                + failure.attempts()
                                + "); retrying in "
                                + wait
                                + " ms");
        return sleep(failure.container(), wait) ? ErrorDecision.RETRY : ErrorDecision.STOP;
    }

    private ErrorDecision recover(ListenerFailure failure) {
        ErrorDecision decision = recoverer.recover(failure);
        return decision == ErrorDecision.SKIP ? ErrorDecision.SKIP : ErrorDecision.STOP;
    }

    /** The backoff before the given attempt (2 for the first retry), or STOP. */
    private long waitBefore(int attempt) {
        BackOffExecution execution = backOff.start();
        long wait = BackOffExecution.STOP;

        for (int i = 1; i < attempt; i++) {
            wait = execution.nextBackOff();

            if (wait == BackOffExecution.STOP) {
                return wait;
            }
        }

        return wait;
    }

    private boolean isRetryable(Throwable exception) {
        for (Throwable t = exception; t != null; t = t.getCause() == t ? null : t.getCause()) {
            for (Class<? extends Exception> type : notRetryable) {
                if (type.isInstance(t)) {
                    return false;
                }
            }
        }

        return true;
    }

    /** Sleeps while the container runs; false when it stopped or the thread was interrupted. */
    private static boolean sleep(RatchetListenerContainer container, long millis) {
        long end = System.nanoTime() + millis * 1_000_000L;

        while (container.isRunning()) {
            long left = (end - System.nanoTime()) / 1_000_000L;

            if (left <= 0) {
                return true;
            }

            try {
                Thread.sleep(Math.min(left, SLEEP_SLICE_MS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }

        return false;
    }

    private static BackOff defaultBackOff() {
        ExponentialBackOff backOff = new ExponentialBackOff(1000, 2.0);
        backOff.setMaxInterval(10_000);
        backOff.setMaxAttempts(2);
        return backOff;
    }
}
