package com.ratchetrelay.spring.support;

import com.ratchetrelay.client.messaging.IncomingMessage;
import com.ratchetrelay.spring.listener.Acknowledgment;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageHeaders;
import org.springframework.messaging.converter.CompositeMessageConverter;
import org.springframework.messaging.converter.JacksonJsonMessageConverter;
import org.springframework.messaging.converter.MessageConversionException;
import org.springframework.messaging.converter.MessageConverter;
import org.springframework.messaging.converter.ProtobufMessageConverter;
import org.springframework.messaging.converter.StringMessageConverter;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.util.ClassUtils;
import org.springframework.util.MimeType;

/**
 * The default {@link RatchetMessageConverter}: every header of {@link RatchetHeaders}, and the value converted
 * by a spring-messaging {@link MessageConverter}.
 *
 * <p>A payload of type {@code byte[]} (or {@code Object}) is the value as it came, never copied. Any
 * other type goes through the messaging converter, and the payload type picks the conversion. By
 * default a {@code String} is read as UTF-8; when {@code protobuf-java} is on the class path, a
 * generated Protobuf message class is parsed from the Protobuf binary format; when Jackson 3 is on
 * the class path, other types are read as JSON. A generic payload type is read as its raw class. A
 * value the converter cannot read throws a {@link MessageConversionException}, which the default
 * error handler does not retry.
 *
 * <p>A delivery with a schema version (the {@code rr_protobuf} extension stamps one on every message
 * of a topic with a schema) gets the content type {@code application/x-protobuf} in the
 * {@link MessageHeaders#CONTENT_TYPE} header. Text and JSON converters refuse that content type, so a
 * listener whose payload type is not a Protobuf message fails with a clear conversion error instead
 * of reading Protobuf bytes as text or JSON. {@code byte[]} and {@code IncomingMessage} parameters still
 * work.
 *
 * <p>Publishing is the other way round: a {@code byte[]} payload is the value as it is; any other goes
 * through the same messaging converter, so a {@code String} is written as UTF-8, a Protobuf message
 * in the Protobuf binary format and, with Jackson 3, other types as JSON.
 */
public class MessagingRatchetMessageConverter implements RatchetMessageConverter {

    /** As spring-messaging's {@code ProtobufMessageConverter}, which needs protobuf-java to load. */
    private static final MimeType PROTOBUF = new MimeType("application", "x-protobuf");

    private static final boolean PROTOBUF_PRESENT =
            ClassUtils.isPresent(
                    "com.google.protobuf.Message",
                    MessagingRatchetMessageConverter.class.getClassLoader());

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
            IncomingMessage delivery,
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
                        .setHeader(RatchetHeaders.REDELIVERED, delivery.isRedelivered())
                        .setHeader(RatchetHeaders.TRANSACTION_START, delivery.isTransactionStart())
                        .setHeader(RatchetHeaders.TRANSACTION_END, delivery.isTransactionEnd());

        if (acknowledgment != null) {
            builder.setHeader(RatchetHeaders.ACKNOWLEDGMENT, acknowledgment);
        }

        // Today only rr_protobuf stamps a schema version.
        if (delivery.schemaVersion() != 0) {
            builder.setHeader(MessageHeaders.CONTENT_TYPE, PROTOBUF);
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
                            + payloadType.getTypeName()
                            + (delivery.schemaVersion() != 0
                                    ? " (schema version "
                                            + delivery.schemaVersion()
                                            + ": a Protobuf value, read it as a generated"
                                            + " message class or as byte[])"
                                    : ""));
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

        if (PROTOBUF_PRESENT) {
            converters.add(Protobuf.converter());
        }

        if (JACKSON_PRESENT) {
            converters.add(Json.converter());
        }

        return new CompositeMessageConverter(converters);
    }

    /** Loaded only when protobuf-java is present. */
    private static final class Protobuf {
        static MessageConverter converter() {
            return new ProtobufMessageConverter();
        }
    }

    /** Loaded only when Jackson 3 is present. */
    private static final class Json {
        static MessageConverter converter() {
            return new JacksonJsonMessageConverter();
        }
    }
}
