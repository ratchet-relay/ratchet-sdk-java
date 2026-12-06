package com.ratchetrelay.spring.listener;

import com.ratchetrelay.client.messaging.SubscribeOptions;
import com.ratchetrelay.spring.support.micrometer.RatchetListenerObservationConvention;
import java.time.Duration;
import java.util.Objects;
import org.springframework.core.task.AsyncTaskExecutor;

/**
 * The settings of a listener container. A container factory holds one as the template of the containers it makes.
 */
public class ContainerProperties {

    private AckMode ackMode = AckMode.BATCH;
    private int deliveryConcurrency = 1;
    private Duration shutdownTimeout = Duration.ofSeconds(30);
    private SubscribeOptions subscribeOptions = SubscribeOptions.defaults();
    private AsyncTaskExecutor listenerTaskExecutor;
    private boolean observationEnabled;
    private RatchetListenerObservationConvention observationConvention;

    /** The defaults: {@code BATCH} acks, one delivery at a time, 30 seconds to shut down. */
    public ContainerProperties() {}

    /**
     * Sets when the container acks. Default {@link AckMode#BATCH}.
     *
     * @param ackMode the ack mode
     */
    public void setAckMode(AckMode ackMode) {
        this.ackMode = Objects.requireNonNull(ackMode, "ackMode");
    }

    /**
     * When the container acks.
     *
     * @return the ack mode
     */
    public AckMode getAckMode() {
        return ackMode;
    }

    /**
     * Sets how many deliveries of a batch a single listener handles at once. Default 1: the consumer
     * thread calls the listener for each delivery in order. Above 1 the deliveries of a batch go to
     * that many workers: order within the batch is lost, the transaction flags lose their meaning,
     * and the next batch waits for the slowest delivery. Single listeners only.
     *
     * @param deliveryConcurrency 1 or more
     */
    public void setDeliveryConcurrency(int deliveryConcurrency) {
        if (deliveryConcurrency < 1) {
            throw new IllegalArgumentException(
                    "deliveryConcurrency must be 1 or more: " + deliveryConcurrency);
        }

        this.deliveryConcurrency = deliveryConcurrency;
    }

    /**
     * How many deliveries of a batch a single listener handles at once.
     *
     * @return 1 or more
     */
    public int getDeliveryConcurrency() {
        return deliveryConcurrency;
    }

    /**
     * Sets how long a stop waits for the deliveries in hand before it interrupts the threads. Default 30
     * seconds. For async listeners it is when the open futures are cancelled, which does not stop the
     * work behind them (see {@link AsyncDeliveryListener}).
     *
     * @param shutdownTimeout zero or more
     */
    public void setShutdownTimeout(Duration shutdownTimeout) {
        Objects.requireNonNull(shutdownTimeout, "shutdownTimeout");

        if (shutdownTimeout.isNegative()) {
            throw new IllegalArgumentException(
                    "shutdownTimeout must not be negative: " + shutdownTimeout);
        }

        this.shutdownTimeout = shutdownTimeout;
    }

    /**
     * How long a stop waits for the deliveries in hand.
     *
     * @return the timeout
     */
    public Duration getShutdownTimeout() {
        return shutdownTimeout;
    }

    /**
     * Sets the batch sizes of the subscription. Default: the server's.
     *
     * @param subscribeOptions the options
     */
    public void setSubscribeOptions(SubscribeOptions subscribeOptions) {
        this.subscribeOptions = Objects.requireNonNull(subscribeOptions, "subscribeOptions");
    }

    /**
     * The batch sizes of the subscription.
     *
     * @return the options
     */
    public SubscribeOptions getSubscribeOptions() {
        return subscribeOptions;
    }

    /**
     * Sets the executor of the consumer thread and the workers. Default: a
     * {@code SimpleAsyncTaskExecutor} per container whose threads are named
     * {@code ratchet-listener-<id>-N}. A bounded executor needs 1 + delivery concurrency threads per
     * container.
     *
     * @param listenerTaskExecutor the executor, or {@code null} for the default
     */
    public void setListenerTaskExecutor(AsyncTaskExecutor listenerTaskExecutor) {
        this.listenerTaskExecutor = listenerTaskExecutor;
    }

    /**
     * The executor of the consumer thread and the workers.
     *
     * @return the executor, or {@code null} for the default
     */
    public AsyncTaskExecutor getListenerTaskExecutor() {
        return listenerTaskExecutor;
    }

    /**
     * Sets whether deliveries to single listeners are observed, one Micrometer observation each.
     * Default {@code false}. Deliveries are observed only when the container has a registry too;
     * batch listeners are not observed.
     *
     * @param observationEnabled {@code true} to observe deliveries
     */
    public void setObservationEnabled(boolean observationEnabled) {
        this.observationEnabled = observationEnabled;
    }

    /**
     * Whether deliveries to single listeners are observed.
     *
     * @return {@code false} by default
     */
    public boolean isObservationEnabled() {
        return observationEnabled;
    }

    /**
     * Sets the convention of the observations. Default: a
     * {@code DefaultRatchetListenerObservationConvention}.
     *
     * @param observationConvention the convention, or {@code null} for the default
     */
    public void setObservationConvention(
            RatchetListenerObservationConvention observationConvention) {
        this.observationConvention = observationConvention;
    }

    /**
     * The convention of the observations.
     *
     * @return the convention, or {@code null} for the default
     */
    public RatchetListenerObservationConvention getObservationConvention() {
        return observationConvention;
    }

    @Override
    public String toString() {
        return "ContainerProperties{ackMode="
                + ackMode
                + ", deliveryConcurrency="
                + deliveryConcurrency
                + ", shutdownTimeout="
                + shutdownTimeout
                + ", "
                + subscribeOptions
                + ", observationEnabled="
                + observationEnabled
                + "}";
    }
}
