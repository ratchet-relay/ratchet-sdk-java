package com.ratchetrelay.spring.listener;

import com.ratchetrelay.client.RatchetClient;
import com.ratchetrelay.client.exception.ConnectionException;
import com.ratchetrelay.client.exception.RatchetException;
import com.ratchetrelay.client.exception.SubscriptionEndedException;
import com.ratchetrelay.client.messaging.Batch;
import com.ratchetrelay.client.messaging.Delivery;
import com.ratchetrelay.client.messaging.Subscription;
import com.ratchetrelay.spring.support.micrometer.DefaultRatchetListenerObservationConvention;
import com.ratchetrelay.spring.support.micrometer.RatchetListenerObservation;
import com.ratchetrelay.spring.support.micrometer.RatchetListenerObservationConvention;
import com.ratchetrelay.spring.support.micrometer.RatchetReceiverContext;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.lang.reflect.UndeclaredThrowableException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.log.LogAccessor;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.core.task.SimpleAsyncTaskExecutor;

/**
 * The listener container: one subscription and one consumer thread.
 *
 * <p>The consumer thread subscribes, takes batches and is the only thread that acks. With a delivery
 * concurrency of 1 (the default) it calls the listener for each delivery in sequence order, then acks
 * the batch. With N above 1 (single listeners only) it hands each delivery of a batch to a worker, at
 * most N at once, and waits for every worker's outcome: when all are handled or skipped it acks the
 * batch; when one says stop, the deliveries not yet started are not started, the running ones finish,
 * nothing is acked and the container stops. A batch listener gets the whole batch on the consumer
 * thread.
 *
 * <p>A failed call goes to the {@link RatchetErrorHandler} on the thread that made it; nothing is acked
 * or taken meanwhile. An unfinished batch is not acked and comes again: delivery is at least once.
 *
 * <p>When the subscribe fails because no node answers, the container tries again every second while it
 * runs (logging the first failure at ERROR). A subscribe the server refuses for good (no
 * {@code consume} right, no such topic) and an ended subscription stop the container, which then has a
 * {@linkplain #getStopCause() stop cause} and publishes a {@link RatchetListenerStoppedEvent}. Lost
 * connections are the SDK's: it subscribes again by itself.
 *
 * <p>With {@linkplain ContainerProperties#setObservationEnabled(boolean) observations on} and a
 * registry set, each delivery to a single listener is a Micrometer observation named
 * {@code ratchet.listener} (see {@link RatchetListenerObservation}), on the thread that handles it: the
 * listener calls and the error handler's. A delivery skipped or stopped on is the observation's error.
 * Batch listeners are not observed.
 */
public class DefaultRatchetListenerContainer implements RatchetListenerContainer {

    private static final LogAccessor LOG = new LogAccessor(DefaultRatchetListenerContainer.class);
    private static final long RESUBSCRIBE_INTERVAL_MS = 1000;
    private static final long SLEEP_SLICE_MS = 100;
    private static final long INTERRUPT_WAIT_MS = 5000;

    private final RatchetClient client;
    private final String topic;
    private final String subscription;
    private final ContainerProperties containerProperties;
    private final ReentrantLock lock = new ReentrantLock();

    private String listenerId;
    private RatchetErrorHandler errorHandler = new DefaultRatchetErrorHandler();
    private ApplicationEventPublisher eventPublisher;
    private boolean autoStartup = true;
    private volatile Object listener;
    private AsyncTaskExecutor defaultExecutor;
    private volatile ObservationRegistry observationRegistry;

    /** The run in progress; null when not running. */
    private volatile Run active;

    private volatile Throwable stopCause;

    /**
     * A container of one subscription.
     *
     * @param client              the client, which the container does not close
     * @param topic               the topic
     * @param subscription        the subscription name
     * @param containerProperties the settings; the container keeps this instance
     */
    public DefaultRatchetListenerContainer(
            RatchetClient client,
            String topic,
            String subscription,
            ContainerProperties containerProperties) {
        this.client = Objects.requireNonNull(client, "client");
        this.topic = Objects.requireNonNull(topic, "topic");
        this.subscription = Objects.requireNonNull(subscription, "subscription");
        this.containerProperties =
                Objects.requireNonNull(containerProperties, "containerProperties");
        this.listenerId = topic + "/" + subscription;
    }

    /**
     * Sets the id. Default {@code topic/subscription}.
     *
     * @param listenerId the id
     */
    public void setListenerId(String listenerId) {
        this.listenerId = Objects.requireNonNull(listenerId, "listenerId");
    }

    /**
     * Sets the error handler. Default: a {@link DefaultRatchetErrorHandler} with its defaults.
     *
     * @param errorHandler the handler
     */
    public void setErrorHandler(RatchetErrorHandler errorHandler) {
        this.errorHandler = Objects.requireNonNull(errorHandler, "errorHandler");
    }

    /**
     * Sets where {@link RatchetListenerStoppedEvent}s go. Default: none are published.
     *
     * @param eventPublisher the publisher, or {@code null}
     */
    public void setApplicationEventPublisher(ApplicationEventPublisher eventPublisher) {
        this.eventPublisher = eventPublisher;
    }

    /**
     * Sets the registry of the observations, which the container properties turn on.
     *
     * @param observationRegistry the registry, or {@code null} for none (no observations)
     */
    public void setObservationRegistry(ObservationRegistry observationRegistry) {
        this.observationRegistry = observationRegistry;
    }

    /**
     * Sets whether a registry starts the container with the context. Default {@code true}.
     *
     * @param autoStartup {@code false} to start it by hand
     */
    public void setAutoStartup(boolean autoStartup) {
        this.autoStartup = autoStartup;
    }

    /**
     * Whether a registry starts the container with the context.
     *
     * @return {@code true} by default
     */
    public boolean isAutoStartup() {
        return autoStartup;
    }

    /**
     * The settings.
     *
     * @return the container's own instance
     */
    public ContainerProperties getContainerProperties() {
        return containerProperties;
    }

    @Override
    public String getListenerId() {
        return listenerId;
    }

    @Override
    public String getTopic() {
        return topic;
    }

    @Override
    public String getSubscription() {
        return subscription;
    }

    @Override
    public void setupMessageListener(Object listener) {
        Objects.requireNonNull(listener, "listener");

        if (!(listener instanceof DeliveryListener) && !(listener instanceof BatchListener)) {
            throw new IllegalArgumentException(
                    "A listener is a DeliveryListener or a BatchListener: " + listener);
        }

        if (listener instanceof DeliveryListener && listener instanceof BatchListener) {
            throw new IllegalArgumentException(
                    "A listener is a DeliveryListener or a BatchListener, not both: " + listener);
        }

        lock.lock();

        try {
            if (active != null) {
                throw new IllegalStateException("Listener " + listenerId + " runs: stop it first");
            }

            check(listener);
            this.listener = listener;
        } finally {
            lock.unlock();
        }
    }

    private void check(Object listener) {
        if (listener instanceof DeliveryListener
                && containerProperties.getAckMode() == AckMode.MANUAL) {
            throw new IllegalStateException(
                    "Listener " + listenerId + ": the MANUAL ack mode is for batch listeners");
        }

        if (listener instanceof BatchListener && containerProperties.getDeliveryConcurrency() > 1) {
            throw new IllegalStateException(
                    "Listener "
                            + listenerId
                            + ": a delivery concurrency above 1 is for single listeners; a batch listener gets the whole batch");
        }
    }

    @Override
    public void start() {
        lock.lock();

        try {
            if (active != null) {
                return;
            }

            Object current = listener;

            if (current == null) {
                throw new IllegalStateException(
                        "Listener " + listenerId + " has no listener: call setupMessageListener");
            }

            check(current);
            Run run = new Run(executor(), current);
            stopCause = null;
            active = run;
            run.consumer = run.executor.submit(() -> consume(run));
        } catch (RuntimeException e) {
            active = null;
            throw e;
        } finally {
            lock.unlock();
        }

        LOG.debug(() -> "Started listener " + listenerId);
    }

    private AsyncTaskExecutor executor() {
        AsyncTaskExecutor executor = containerProperties.getListenerTaskExecutor();

        if (executor != null) {
            return executor;
        }

        if (defaultExecutor == null) {
            defaultExecutor = new SimpleAsyncTaskExecutor("ratchet-listener-" + listenerId + "-");
        }

        return defaultExecutor;
    }

    @Override
    public void stop() {
        Run run;
        lock.lock();

        try {
            run = active;

            if (run == null) {
                return;
            }

            active = null;
            run.stopRequested = true;
        } finally {
            lock.unlock();
        }

        if (!run.inBatch) {
            run.closeSubscription();
        }

        if (Thread.currentThread() == run.thread) {
            // Called by the listener on the consumer thread: the batch ends when the call returns.
            LOG.info(() -> "Stopping listener " + listenerId + " from its own thread");
            publish(RatchetListenerStoppedEvent.Reason.NORMAL, null);
            return;
        }

        Duration timeout = containerProperties.getShutdownTimeout();
        boolean done = await(run.done, timeout.toMillis());

        if (!done) {
            LOG.warn(() ->
                    "Listener "
                            + listenerId
                            + " did not finish its batch within "
                            + timeout
                            + "; interrupting it (the batch is not acked and comes again)");
            run.closeSubscription();
            run.interrupt();
            await(run.done, INTERRUPT_WAIT_MS);
        }

        LOG.info(() -> "Stopped listener " + listenerId);
        publish(RatchetListenerStoppedEvent.Reason.NORMAL, null);
    }

    @Override
    public boolean isRunning() {
        return active != null;
    }

    @Override
    public Optional<Throwable> getStopCause() {
        return Optional.ofNullable(stopCause);
    }

    @Override
    public String toString() {
        return "DefaultRatchetListenerContainer{"
                + listenerId
                + ", "
                + topic
                + "/"
                + subscription
                + "}";
    }

    // ---------------------------------------------------------------- the consumer thread
    private void consume(Run run) {
        run.thread = Thread.currentThread();

        try {
            Subscription sub = subscribe(run);

            if (sub == null) {
                return;
            }

            while (!run.stopRequested) {
                Batch batch;

                try {
                    batch = sub.take();
                } catch (SubscriptionEndedException e) {
                    if (!run.stopRequested) {
                        stopSelf(run, RatchetListenerStoppedEvent.Reason.SUBSCRIPTION_ENDED, e);
                    }

                    return;
                } catch (ConnectionException e) {
                    if (!run.stopRequested) {
                        stopSelf(run, RatchetListenerStoppedEvent.Reason.ERROR, e);
                    }

                    return;
                }

                run.inBatch = true;

                try {
                    if (run.stopRequested) {
                        return;
                    }

                    Outcome outcome = process(run, batch);

                    if (outcome.isStop()) {
                        if (!run.stopRequested) {
                            stopSelf(run, RatchetListenerStoppedEvent.Reason.ERROR, outcome.cause);
                        }

                        return;
                    }
                } finally {
                    run.inBatch = false;
                }
            }
        } catch (Throwable t) {
            stopSelf(run, RatchetListenerStoppedEvent.Reason.ERROR, t);
        } finally {
            run.closeSubscription();
            run.done.countDown();
        }
    }

    /** Subscribes, trying again while no node answers; null when stopped first. */
    private Subscription subscribe(Run run) {
        boolean failedBefore = false;

        while (!run.stopRequested) {
            try {
                Subscription sub =
                        client.subscribe(
                                topic, subscription, containerProperties.getSubscribeOptions());
                run.subscription = sub;

                if (run.stopRequested) {
                    run.closeSubscription();
                    return null;
                }

                if (failedBefore) {
                    LOG.info(() ->
                            "Listener "
                                    + listenerId
                                    + " subscribed to "
                                    + topic
                                    + "/"
                                    + subscription);
                }

                return sub;
            } catch (RatchetException e) {
                if (!(e instanceof ConnectionException) && !e.isRetryable()) {
                    stopSelf(run, RatchetListenerStoppedEvent.Reason.ERROR, e);
                    return null;
                }

                if (!failedBefore) {
                    LOG.error(
                            e,
                            () ->
                                    "Listener "
                                            + listenerId
                                            + " could not subscribe to "
                                            + topic
                                            + "/"
                                            + subscription
                                            + "; trying again every second");
                    failedBefore = true;
                } else {
                    LOG.debug(e, () -> "Listener " + listenerId + " could not subscribe yet");
                }

                if (!sleep(run, RESUBSCRIBE_INTERVAL_MS)) {
                    return null;
                }
            }
        }

        return null;
    }

    private Outcome process(Run run, Batch batch) throws InterruptedException {
        List<Delivery> deliveries = batch.deliveries();
        Object current = run.listener;
        Outcome outcome;

        if (current instanceof BatchListener) {
            BatchListener batchListener = (BatchListener) current;
            Acknowledgment ack =
                    containerProperties.getAckMode() == AckMode.MANUAL ? batch::ack : null;
            outcome = invoke(run, deliveries, true, () -> batchListener.onBatch(deliveries, ack));
        } else if (containerProperties.getDeliveryConcurrency() == 1) {
            DeliveryListener deliveryListener = (DeliveryListener) current;
            outcome = Outcome.DONE;

            for (Delivery delivery : deliveries) {
                outcome = invokeDelivery(run, delivery, deliveryListener);

                if (outcome.isStop()) {
                    break;
                }
            }
        } else {
            outcome = processConcurrently(run, deliveries, (DeliveryListener) current);
        }

        if (outcome.isStop()) {
            return outcome;
        }

        if (containerProperties.getAckMode() == AckMode.BATCH || outcome.isSkipped()) {
            batch.ack();
        }

        return outcome;
    }

    /** Model B: the deliveries of a batch on at most N workers; the outcomes come back as futures. */
    private Outcome processConcurrently(
            Run run, List<Delivery> deliveries, DeliveryListener deliveryListener)
            throws InterruptedException {
        Semaphore permits = new Semaphore(containerProperties.getDeliveryConcurrency());
        AtomicBoolean stopSeen = new AtomicBoolean();
        List<CompletableFuture<Outcome>> outcomes = new ArrayList<>(deliveries.size());

        try {
            for (Delivery delivery : deliveries) {
                if (stopSeen.get()) {
                    break;
                }

                permits.acquire();

                if (stopSeen.get()) {
                    permits.release();
                    break;
                }

                CompletableFuture<Outcome> outcome = new CompletableFuture<>();
                outcomes.add(outcome);
                Runnable worker =
                        () -> {
                            Outcome result =
                                    Outcome.stop(
                                            new IllegalStateException("worker did not finish"));

                            try {
                                result = invokeDelivery(run, delivery, deliveryListener);
                            } finally {
                                // Before the release, so the consumer thread never starts one more
                                // after a stop.
                                if (result.isStop()) {
                                    stopSeen.set(true);
                                }

                                permits.release();
                                outcome.complete(result);
                            }
                        };

                try {
                    run.tasks.add(run.executor.submit(worker));
                } catch (RuntimeException e) {
                    permits.release();
                    outcome.complete(Outcome.stop(e));
                    stopSeen.set(true);
                }
            }

            CompletableFuture.allOf(outcomes.toArray(new CompletableFuture<?>[0])).get();
        } catch (ExecutionException e) {
            return Outcome.stop(e.getCause());
        } finally {
            run.tasks.clear();
        }

        Outcome result = Outcome.DONE;

        for (CompletableFuture<Outcome> future : outcomes) {
            Outcome outcome = future.join();

            if (outcome.isStop()) {
                return outcome;
            }

            if (outcome.isSkipped()) {
                result = Outcome.SKIPPED;
            }
        }

        return result;
    }

    /** Calls a single listener for one delivery: one observation when observations are on. */
    private Outcome invokeDelivery(Run run, Delivery delivery, DeliveryListener deliveryListener) {
        Supplier<Outcome> call =
                () ->
                        invoke(
                                run,
                                List.of(delivery),
                                false,
                                () -> deliveryListener.onDelivery(delivery));
        ObservationRegistry registry = observationRegistry;

        if (!containerProperties.isObservationEnabled() || registry == null) {
            return call.get();
        }

        return Observed.delivery(
                registry,
                containerProperties.getObservationConvention(),
                topic,
                subscription,
                listenerId,
                delivery,
                call);
    }

    /** Calls the listener, then the error handler on each failure, until done, skipped or stopped. */
    private Outcome invoke(Run run, List<Delivery> deliveries, boolean batch, Runnable call) {
        int attempts = 1;

        while (true) {
            Exception failure;

            try {
                call.run();
                return Outcome.DONE;
            } catch (UndeclaredThrowableException e) {
                failure = e.getCause() instanceof Exception ? (Exception) e.getCause() : e;
            } catch (RuntimeException e) {
                failure = e;
            } catch (Error e) {
                LOG.error(e, () -> "Listener " + listenerId + " threw an Error; stopping");
                return Outcome.stop(e);
            }

            ErrorDecision decision;

            try {
                decision =
                        errorHandler.handle(
                                new ListenerFailure(failure, deliveries, attempts, batch, this));
            } catch (RuntimeException e) {
                e.addSuppressed(failure);
                LOG.error(
                        e,
                        () -> "The error handler of listener " + listenerId + " threw; stopping");
                return Outcome.stop(e);
            }

            if (decision == ErrorDecision.RETRY && !run.stopRequested) {
                attempts++;
                continue;
            }

            if (decision == ErrorDecision.SKIP) {
                return Outcome.skipped(failure);
            }

            return Outcome.stop(failure);
        }
    }

    private void stopSelf(Run run, RatchetListenerStoppedEvent.Reason reason, Throwable cause) {
        lock.lock();

        try {
            if (active != run) {
                return;
            }

            active = null;
            run.stopRequested = true;
            stopCause = cause;
        } finally {
            lock.unlock();
        }

        LOG.error(
                cause,
                () ->
                        "Listener "
                                + listenerId
                                + " ("
                                + topic
                                + "/"
                                + subscription
                                + ") stopped: "
                                + (reason == RatchetListenerStoppedEvent.Reason.SUBSCRIPTION_ENDED
                                        ? "the subscription ended"
                                        : "an error the error handler did not get past")
                                + "; the batch in hand is not acked and comes again at the next start");
        publish(reason, cause);
    }

    private void publish(RatchetListenerStoppedEvent.Reason reason, Throwable cause) {
        ApplicationEventPublisher publisher = eventPublisher;

        if (publisher != null) {
            try {
                publisher.publishEvent(
                        new RatchetListenerStoppedEvent(this, listenerId, reason, cause));
            } catch (RuntimeException e) {
                LOG.warn(e, () -> "Could not publish the stop event of listener " + listenerId);
            }
        }
    }

    private static boolean sleep(Run run, long millis) {
        long end = System.nanoTime() + millis * 1_000_000L;

        while (!run.stopRequested) {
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

    private static boolean await(CountDownLatch latch, long millis) {
        try {
            return latch.await(millis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return latch.getCount() == 0;
        }
    }

    /** The state of one start-to-stop run, so that a restart never mixes with the run before. */
    private static final class Run {
        final AsyncTaskExecutor executor;
        final Object listener;
        final CountDownLatch done = new CountDownLatch(1);
        final Set<Future<?>> tasks = ConcurrentHashMap.newKeySet();
        volatile boolean stopRequested;
        volatile boolean inBatch;
        volatile Subscription subscription;
        volatile Future<?> consumer;
        volatile Thread thread;

        Run(AsyncTaskExecutor executor, Object listener) {
            this.executor = executor;
            this.listener = listener;
        }

        void closeSubscription() {
            Subscription sub = subscription;

            if (sub != null) {
                try {
                    sub.close();
                } catch (RuntimeException e) {
                    LOG.debug(e, "Could not close a subscription");
                }
            }
        }

        void interrupt() {
            for (Future<?> task : tasks) {
                task.cancel(true);
            }

            Future<?> c = consumer;

            if (c != null) {
                c.cancel(true);
            }
        }
    }

    /** How a listener call ended. */
    private static final class Outcome {
        static final Outcome DONE = new Outcome(false, null);
        static final Outcome SKIPPED = new Outcome(true, null);

        final boolean skipped;

        /** The failure skipped or stopped on; null when done. */
        final Throwable cause;

        private Outcome(boolean skipped, Throwable cause) {
            this.skipped = skipped;
            this.cause = cause;
        }

        static Outcome skipped(Throwable cause) {
            return new Outcome(true, cause);
        }

        static Outcome stop(Throwable cause) {
            return new Outcome(false, cause);
        }

        boolean isSkipped() {
            return skipped;
        }

        boolean isStop() {
            return this != DONE && !skipped;
        }
    }

    /** The Micrometer calls, in a class of their own so that the container loads without Micrometer. */
    private static final class Observed {

        private static final DefaultRatchetListenerObservationConvention DEFAULT_CONVENTION =
                new DefaultRatchetListenerObservationConvention();

        static Outcome delivery(
                ObservationRegistry registry,
                RatchetListenerObservationConvention convention,
                String topic,
                String subscription,
                String listenerId,
                Delivery delivery,
                Supplier<Outcome> call) {
            Observation observation =
                    RatchetListenerObservation.LISTENER_OBSERVATION.observation(
                            convention,
                            DEFAULT_CONVENTION,
                            () ->
                                    new RatchetReceiverContext(
                                            topic, subscription, listenerId, delivery),
                            registry);
            return observation.observe(() -> {
                Outcome outcome = call.get();

                if (outcome.cause != null) {
                    observation.error(outcome.cause);
                }

                return outcome;
            });
        }
    }
}
