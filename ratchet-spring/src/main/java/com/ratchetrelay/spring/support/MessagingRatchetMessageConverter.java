package com.ratchetrelay.spring.support;

import com.ratchetrelay.client.messaging.Delivery;
import com.ratchetrelay.spring.listener.Acknowledgment;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.messaging.Message;
import org.springframework.messaging.converter.CompositeMessageConverter;
import org.springframework.messaging.converter.JacksonJsonMessageConverter;
import org.springframework.messaging.converter.MessageConversionException;
import org.springframework.messaging.converter.MessageConverter;
import org.springframework.messaging.converter.StringMessageConverter;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.util.ClassUtils;

/**
 * The default {@link RatchetMessageConverter}: every header of {@link RatchetHeaders}, and the value converted
 * by a spring-messaging {@link MessageConverter}.
 *
 * <p>A payload of type {@code byte[]} (or {@code Object}) is the value as it came, never copied. Any
 * other type goes through the messaging converter: by default a {@code String} is read as UTF-8 and,
 * when Jackson 3 is on the class path, other types are read as JSON. A generic payload type is read
 * as its raw class. A value the converter cannot read throws a {@link MessageConversionException},
 * which the default error handler does not retry.
 *
 * <p>Publishing is the other way round: a {@code byte[]} payload is the value as it is; any other goes
 * through the same messaging converter, so a {@code String} is written as UTF-8 and, with Jackson 3,
 * other types as JSON.
 */
public class MessagingRatchetMessageConverter implements RatchetMessageConverter {

    private static final boolean JACKSON_PRESENT =
            ClassUtils.isPresent(
                    "tools.jackson.databind.json.JsonMapper",
                    MessagingRatchetMessageConverter.class.getClassLoader());

    private MessageConverter messagingConverter = defaultConverter();

    /** A converter with the default messaging converter. */
    public MessagingRatchetMessageConverter() {}

    /**
     * Sets the converter of values to payload types other than {@code byte[]}.
     *
     * @param messagingConverter the converter; its {@code fromMessage} gets a message whose payload
     *                           is the value's {@code byte[]}
     */
    public void setMessagingConverter(MessageConverter messagingConverter) {
        this.messagingConverter = Objects.requireNonNull(messagingConverter, "messagingConverter");
    }

    @Override
    public Message<?> toMessage(
            Delivery delivery,
            String topic,
            String subscription,
            Acknowledgment acknowledgment,
            Type payloadType) {
        MessageBuilder<byte[]> builder =
                MessageBuilder.withPayload(delivery.value())
                        .setHeader(RatchetHeaders.TOPIC, topic)
                        .setHeader(RatchetHeaders.SUBSCRIPTION, subscription)
                        .setHeader(RatchetHeaders.MESSAGE_ID, delivery.messageId())
                        .setHeader(RatchetHeaders.SEQUENCE, delivery.sequence())
                        .setHeader(RatchetHeaders.COMMIT_TIME, delivery.commitTime())
                        .setHeader(RatchetHeaders.SCHEMA_VERSION, delivery.schemaVersion())
                        .setHeader(RatchetHeaders.REDELIVERED, delivery.redelivered())
                        .setHeader(RatchetHeaders.TRANSACTION_START, delivery.isTransactionStart())
                        .setHeader(RatchetHeaders.TRANSACTION_END, delivery.isTransactionEnd());

        if (acknowledgment != null) {
            builder.setHeader(RatchetHeaders.ACKNOWLEDGMENT, acknowledgment);
        }

        Message<byte[]> raw = builder.build();
        Class<?> target = rawClass(payloadType);

        if (target == null || target == Object.class || target == byte[].class) {
            return raw;
        }

        Object payload = messagingConverter.fromMessage(raw, target);

        if (payload == null) {
            throw new MessageConversionException(
                    raw,
                    "No converter could read the value of "
                            + topic
                            + " sequence "
                            + delivery.sequence()
                            + " as "
                            + payloadType.getTypeName());
        }

        return MessageBuilder.withPayload(payload).copyHeaders(raw.getHeaders()).build();
    }

    @Override
    public byte[] toValue(String topic, Object payload) {
        Objects.requireNonNull(payload, "payload");

        if (payload instanceof byte[]) {
            return (byte[]) payload;
        }

        Message<?> message = messagingConverter.toMessage(payload, null);

        if (message == null || !(message.getPayload() instanceof byte[])) {
            throw new MessageConversionException(
                    "No converter could write a "
                            + payload.getClass().getName()
                            + " as the value of a message to "
                            + topic);
        }

        return (byte[]) message.getPayload();
    }

    private static Class<?> rawClass(Type type) {
        if (type instanceof Class) {
            return (Class<?>) type;
        }

        if (type instanceof ParameterizedType) {
            return rawClass(((ParameterizedType) type).getRawType());
        }

        return null;
    }

    private static MessageConverter defaultConverter() {
        List<MessageConverter> converters = new ArrayList<>();
        converters.add(new StringMessageConverter());

        if (JACKSON_PRESENT) {
            converters.add(Json.converter());
        }

        return new CompositeMessageConverter(converters);
    }

    /** Loaded only when Jackson 3 is present. */
    private static final class Json {
        static MessageConverter converter() {
            return new JacksonJsonMessageConverter();
        }
    }
}
