package com.ratchetrelay.spring.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Makes a method the listener of a subscription.
 * Each annotation gets a container: one subscription, one consumer thread.
 *
 * <pre>{@code
 * @RatchetListener(topic = "orders", subscription = "billing")
 * void onOrder(Order order) { ... }
 *
 * @RatchetListener(topic = "orders", subscription = "audit")
 * void onOrder(byte[] value, Delivery delivery) { ... }
 *
 * @RatchetListener(topic = "orders", subscription = "bulk", batch = "true", ackMode = "MANUAL")
 * void onBatch(List<Order> orders, Acknowledgment ack) { ...; ack.acknowledge(); }
 * }</pre>
 *
 * <p>Single listener parameters: the payload (unannotated or {@code @Payload}, converted to the
 * parameter's type), {@code byte[]}, {@code Delivery}, {@code Message<T>},
 * {@code @Header(RatchetHeaders.X)}. Batch listener parameters: {@code List<T>},
 * {@code List<Delivery>}, {@code List<Message<T>>}, {@code @Header}. {@code Acknowledgment} with the
 * {@code MANUAL} ack mode. A parameter the container cannot supply fails the start.
 *
 * <p>A method may return a {@code CompletableFuture}: the delivery (or batch) counts as handled when
 * the future completes, and a failed future goes to the error handler as a thrown exception does. At
 * most {@code deliveryConcurrency} futures are in flight (default 1: in sequence order). A stop past
 * the shutdown timeout cancels the open futures, which does not stop the work behind them: see
 * {@code AsyncDeliveryListener}.
 *
 * <p>Every attribute is a {@code String}, so that {@code ${...}} placeholders and {@code #{...}}
 * expressions work; an empty attribute takes the container factory's setting.
 */
@Target({ElementType.METHOD, ElementType.ANNOTATION_TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Repeatable(RatchetListeners.class)
public @interface RatchetListener {

    /**
     * The container id, for the registry and the thread names.
     *
     * @return the id; empty for {@code topic/subscription}
     */
    String id() default "";

    /**
     * The topic.
     *
     * @return the topic name
     */
    String topic();

    /**
     * The subscription name: the server keeps the cursor by it.
     *
     * @return the name
     */
    String subscription();

    /**
     * The bean name of the {@code RatchetListenerContainerFactory}.
     *
     * @return the name; empty for {@code ratchetListenerContainerFactory}
     */
    String containerFactory() default "";

    /**
     * Whether the container starts with the context: {@code true} or {@code false}.
     *
     * @return the setting; empty for the factory's
     */
    String autoStartup() default "";

    /**
     * Whether the method takes whole batches: {@code true} or {@code false}.
     *
     * @return the setting; empty for the factory's ({@code ratchet.listener.type} in Spring Boot)
     */
    String batch() default "";

    /**
     * When the container acks: {@code BATCH} or {@code MANUAL} (batch listeners only).
     *
     * @return the ack mode; empty for the factory's
     */
    String ackMode() default "";

    /**
     * How many deliveries of a batch are handled at once (single listeners only). Above 1, order
     * within a batch is lost.
     *
     * @return the count; empty for the factory's
     */
    String deliveryConcurrency() default "";

    /**
     * The most messages in one batch, 1 to 4096.
     *
     * @return the count; empty for the factory's
     */
    String batchMaxMessages() default "";

    /**
     * The most bytes in one batch: a number of bytes or a size such as {@code 1MB}.
     *
     * @return the size; empty for the factory's
     */
    String batchMaxBytes() default "";

    /**
     * Where the subscription starts when its name has no usable place (a new name, or one whose
     * next message retention deleted): {@code RESUME}, {@code EARLIEST} or {@code LATEST}, in any
     * case. A usable place resumes whatever the start. See
     * {@link com.ratchetrelay.client.messaging.SubscribeStart}.
     *
     * @return the start; empty for the factory's ({@code ratchet.consumer.start} in Spring Boot)
     */
    String start() default "";
}
