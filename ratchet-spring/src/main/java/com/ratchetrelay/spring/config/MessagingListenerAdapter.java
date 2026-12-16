package com.ratchetrelay.spring.config;

import com.ratchetrelay.client.messaging.IncomingMessage;
import com.ratchetrelay.spring.listener.AckMode;
import com.ratchetrelay.spring.listener.Acknowledgment;
import com.ratchetrelay.spring.listener.AsyncBatchListener;
import com.ratchetrelay.spring.listener.AsyncDeliveryListener;
import com.ratchetrelay.spring.listener.BatchListener;
import com.ratchetrelay.spring.listener.DeliveryListener;
import com.ratchetrelay.spring.support.RatchetHeaders;
import com.ratchetrelay.spring.support.RatchetMessageConverter;
import java.lang.reflect.Method;
import java.lang.reflect.Type;
import java.lang.reflect.UndeclaredThrowableException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.springframework.core.MethodParameter;
import org.springframework.core.ResolvableType;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.Headers;
import org.springframework.messaging.handler.invocation.InvocableHandlerMethod;
import org.springframework.messaging.support.MessageBuilder;

/**
 * Calls a listener method through spring-messaging's {@link InvocableHandlerMethod}. The parameters are
 * checked when the adapter is made, so a method the container cannot call fails at start.
 */
abstract class MessagingListenerAdapter {

    /** What the list parameter of a batch method holds. */
    enum ListKind {
        NONE,
        DELIVERIES,
        MESSAGES,
        PAYLOADS
    }

    final InvocableHandlerMethod handler;
    final RatchetMessageConverter converter;
    final String topic;
    final String subscription;
    final Type payloadType;

    MessagingListenerAdapter(
            InvocableHandlerMethod handler,
            RatchetMessageConverter converter,
            String topic,
            String subscription,
            Type payloadType) {
        this.handler = handler;
        this.converter = converter;
        this.topic = topic;
        this.subscription = subscription;
        this.payloadType = payloadType;
    }

    /**
     * Makes the listener of a method: a {@link DeliveryListener} or a {@link BatchListener}, or their
     * async forms when the method returns a {@code CompletableFuture}.
     *
     * @throws IllegalStateException when a parameter cannot be supplied
     */
    static Object create(
            InvocableHandlerMethod handler,
            boolean batch,
            AckMode ackMode,
            RatchetMessageConverter converter,
            String topic,
            String subscription) {
        Method method = handler.getMethod();
        Type payloadType = null;
        ListKind listKind = ListKind.NONE;
        int payloads = 0;

        for (MethodParameter parameter : handler.getMethodParameters()) {
            Class<?> type = parameter.getParameterType();

            if (parameter.hasParameterAnnotation(Header.class)
                    || parameter.hasParameterAnnotation(Headers.class)
                    || type == MessageHeaders.class) {
                continue;
            }

            if (type == Acknowledgment.class) {
                if (ackMode != AckMode.MANUAL) {
                    throw fail(
                            method,
                            "an Acknowledgment parameter needs the MANUAL ack mode (batch listeners only)");
                }

                continue;
            }

            ResolvableType resolvable = ResolvableType.forMethodParameter(parameter);

            if (!batch) {
                if (type == IncomingMessage.class) {
                    continue;
                }

                if (++payloads > 1) {
                    throw fail(
                            method, "more than one payload parameter; mark headers with @Header");
                }

                if (Message.class.isAssignableFrom(type)) {
                    payloadType = resolvable.as(Message.class).getGeneric(0).getType();
                } else {
                    payloadType = resolvable.getType();
                }

                continue;
            }

            if (type == IncomingMessage.class || Message.class.isAssignableFrom(type)) {
                throw fail(
                        method,
                        "a batch listener takes List<IncomingMessage>, List<Message<T>> or List<T>, not "
                                + resolvable);
            }

            if (type != List.class) {
                throw fail(
                        method,
                        "a batch listener takes List<IncomingMessage>, List<Message<T>> or List<T>; "
                                + resolvable
                                + " is none of them (mark headers with @Header)");
            }

            if (listKind != ListKind.NONE) {
                throw fail(method, "more than one List parameter");
            }

            ResolvableType element = resolvable.getGeneric(0);
            Class<?> elementClass = element.resolve(Object.class);

            if (elementClass == IncomingMessage.class) {
                listKind = ListKind.DELIVERIES;
            } else if (Message.class.isAssignableFrom(elementClass)) {
                listKind = ListKind.MESSAGES;
                payloadType = element.as(Message.class).getGeneric(0).getType();
            } else {
                listKind = ListKind.PAYLOADS;
                payloadType = element.getType();
            }
        }

        boolean async = CompletableFuture.class.isAssignableFrom(method.getReturnType());

        if (batch) {
            Batch listener =
                    new Batch(handler, converter, topic, subscription, payloadType, listKind);
            return async ? new AsyncBatch(listener) : listener;
        }

        if (ackMode == AckMode.MANUAL) {
            throw fail(method, "the MANUAL ack mode is for batch listeners");
        }

        Single listener = new Single(handler, converter, topic, subscription, payloadType);
        return async ? new AsyncSingle(listener) : listener;
    }

    private static IllegalStateException fail(Method method, String why) {
        return new IllegalStateException(
                "@RatchetListener method "
                        + method.getDeclaringClass().getName()
                        + "."
                        + method.getName()
                        + ": "
                        + why);
    }

    Object call(Message<?> message, Object... provided) {
        try {
            return handler.invoke(message, provided);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new UndeclaredThrowableException(e);
        }
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + "{" + handler.getShortLogMessage() + "}";
    }

    /** One call per delivery. */
    static final class Single extends MessagingListenerAdapter implements DeliveryListener {

        Single(
                InvocableHandlerMethod handler,
                RatchetMessageConverter converter,
                String topic,
                String subscription,
                Type payloadType) {
            super(handler, converter, topic, subscription, payloadType);
        }

        @Override
        public void onDelivery(IncomingMessage delivery) {
            invoke(delivery);
        }

        Object invoke(IncomingMessage delivery) {
            return call(
                    converter.toMessage(delivery, topic, subscription, null, payloadType),
                    delivery);
        }
    }

    /** A single listener method that returns a {@code CompletableFuture}. */
    static final class AsyncSingle implements AsyncDeliveryListener {

        private final Single single;

        AsyncSingle(Single single) {
            this.single = single;
        }

        @Override
        public CompletableFuture<?> onDelivery(IncomingMessage delivery) {
            return (CompletableFuture<?>) single.invoke(delivery);
        }

        @Override
        public String toString() {
            return single.toString();
        }
    }

    /** A batch listener method that returns a {@code CompletableFuture}. */
    static final class AsyncBatch implements AsyncBatchListener {

        private final Batch batch;

        AsyncBatch(Batch batch) {
            this.batch = batch;
        }

        @Override
        public CompletableFuture<?> onBatch(
                List<IncomingMessage> deliveries, Acknowledgment acknowledgment) {
            return (CompletableFuture<?>) batch.invoke(deliveries, acknowledgment);
        }

        @Override
        public String toString() {
            return batch.toString();
        }
    }

    /** One call per batch. */
    static final class Batch extends MessagingListenerAdapter implements BatchListener {

        private final ListKind listKind;

        Batch(
                InvocableHandlerMethod handler,
                RatchetMessageConverter converter,
                String topic,
                String subscription,
                Type payloadType,
                ListKind listKind) {
            super(handler, converter, topic, subscription, payloadType);
            this.listKind = listKind;
        }

        @Override
        public void onBatch(List<IncomingMessage> deliveries, Acknowledgment acknowledgment) {
            invoke(deliveries, acknowledgment);
        }

        Object invoke(List<IncomingMessage> deliveries, Acknowledgment acknowledgment) {
            Object payload = deliveries;

            if (listKind == ListKind.MESSAGES || listKind == ListKind.PAYLOADS) {
                List<Object> converted = new ArrayList<>(deliveries.size());

                for (IncomingMessage delivery : deliveries) {
                    Message<?> message =
                            converter.toMessage(
                                    delivery, topic, subscription, acknowledgment, payloadType);
                    converted.add(listKind == ListKind.MESSAGES ? message : message.getPayload());
                }

                payload = converted;
            }

            MessageBuilder<Object> builder =
                    MessageBuilder.withPayload(payload)
                            .setHeader(RatchetHeaders.TOPIC, topic)
                            .setHeader(RatchetHeaders.SUBSCRIPTION, subscription);

            if (acknowledgment != null) {
                builder.setHeader(RatchetHeaders.ACKNOWLEDGMENT, acknowledgment);
            }

            List<Object> provided = new ArrayList<>(2);

            if (acknowledgment != null) {
                provided.add(acknowledgment);
            }

            if (listKind == ListKind.DELIVERIES) {
                provided.add(deliveries);
            }

            return call(builder.build(), provided.toArray());
        }
    }
}
