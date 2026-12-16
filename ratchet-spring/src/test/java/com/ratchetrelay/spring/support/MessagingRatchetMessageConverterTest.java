package com.ratchetrelay.spring.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.google.protobuf.Timestamp;
import com.ratchetrelay.client.internal.impl.TestValues;
import com.ratchetrelay.client.messaging.IncomingMessage;
import com.ratchetrelay.client.messaging.MessageId;
import com.ratchetrelay.spring.core.FakeSubscription;
import com.ratchetrelay.spring.listener.Acknowledgment;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageHeaders;
import org.springframework.messaging.converter.MessageConversionException;
import org.springframework.messaging.converter.StringMessageConverter;
import org.springframework.util.MimeType;

class MessagingRatchetMessageConverterTest {

    private final MessagingRatchetMessageConverter converter =
            new MessagingRatchetMessageConverter();
    private final IncomingMessage delivery = FakeSubscription.delivery(42, "{\"a\":1}");

    public static class Value {
        public int a;
    }

    @Test
    void setsEveryHeader() {
        Acknowledgment ack =
                new Acknowledgment() {
                    @Override
                    public void acknowledge() {}

                    @Override
                    public void acknowledgeTo(long sequence) {}
                };
        Message<?> message = converter.toMessage(delivery, "orders", "billing", ack, byte[].class);
        assertThat(message.getPayload()).isSameAs(delivery.value());
        assertThat(message.getHeaders())
                .containsEntry(RatchetHeaders.TOPIC, "orders")
                .containsEntry(RatchetHeaders.SUBSCRIPTION, "billing")
                .containsEntry(RatchetHeaders.MESSAGE_ID, delivery.messageId())
                .containsEntry(RatchetHeaders.SEQUENCE, 42L)
                .containsEntry(RatchetHeaders.COMMIT_TIME, delivery.commitTime())
                .containsEntry(RatchetHeaders.SCHEMA_VERSION, 0L)
                .containsEntry(RatchetHeaders.REDELIVERED, false)
                .containsEntry(RatchetHeaders.TRANSACTION_START, true)
                .containsEntry(RatchetHeaders.TRANSACTION_END, true)
                .containsEntry(RatchetHeaders.ACKNOWLEDGMENT, ack);
        assertThat(converter.toMessage(delivery, "orders", "billing", null, null).getHeaders())
                .doesNotContainKey(RatchetHeaders.ACKNOWLEDGMENT);
    }

    @Test
    void convertsToStringsAndJson() {
        assertThat(converter.toMessage(delivery, "t", "s", null, String.class).getPayload())
                .isEqualTo("{\"a\":1}");
        assertThat(
                        ((Value)
                                        converter
                                                .toMessage(delivery, "t", "s", null, Value.class)
                                                .getPayload())
                                .a)
                .isEqualTo(1);
        assertThat(converter.toMessage(delivery, "t", "s", null, Map.class).getPayload())
                .isEqualTo(Map.of("a", 1));
        assertThat(converter.toMessage(delivery, "t", "s", null, Object.class).getPayload())
                .isSameAs(delivery.value());
    }

    @Test
    void aValueThatCannotBeReadThrowsAConversionException() {
        IncomingMessage bad = FakeSubscription.delivery(1, "not json");
        assertThatThrownBy(() -> converter.toMessage(bad, "t", "s", null, Value.class))
                .isInstanceOf(MessageConversionException.class);
        converter.setMessagingConverter(new StringMessageConverter());
        assertThatThrownBy(() -> converter.toMessage(delivery, "t", "s", null, Value.class))
                .isInstanceOf(MessageConversionException.class)
                .hasMessageContaining("No converter");
    }

    @Test
    void publishingKeepsBytesWritesTextAsUtf8AndOtherTypesAsJson() {
        MessagingRatchetMessageConverter converter = new MessagingRatchetMessageConverter();
        byte[] raw = {1, 2};
        assertThat(converter.toValue("orders", raw)).isSameAs(raw);
        assertThat(converter.toValue("orders", "h\u00e9"))
                .isEqualTo("h\u00e9".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThat(
                        new String(
                                converter.toValue("orders", Map.of("n", 1)),
                                java.nio.charset.StandardCharsets.UTF_8))
                .isEqualTo("{\"n\":1}");
    }

    private static IncomingMessage protobuf(byte[] value, long schemaVersion) {
        return TestValues.delivery(
                7,
                Instant.ofEpochSecond(1_700_000_000L),
                MessageId.fromParts("fake", "7"),
                value,
                schemaVersion,
                false,
                true,
                true);
    }

    @Test
    void readsAndWritesProtobufMessages() {
        Timestamp stamp = Timestamp.newBuilder().setSeconds(1_700_000_000L).setNanos(5).build();
        byte[] value = converter.toValue("orders", stamp);
        assertThat(value).isEqualTo(stamp.toByteArray());

        for (long schemaVersion : new long[] {0, 3}) {
            Message<?> message =
                    converter.toMessage(
                            protobuf(value, schemaVersion), "t", "s", null, Timestamp.class);
            assertThat(message.getPayload()).isEqualTo(stamp);
        }
    }

    @Test
    void aDeliveryWithASchemaVersionIsMarkedAsProtobuf() {
        Message<?> message =
                converter.toMessage(protobuf(new byte[] {8, 1}, 3), "t", "s", null, null);
        assertThat(message.getHeaders().get(MessageHeaders.CONTENT_TYPE))
                .isEqualTo(MimeType.valueOf("application/x-protobuf"));
        assertThat(converter.toMessage(delivery, "t", "s", null, null).getHeaders())
                .doesNotContainKey(MessageHeaders.CONTENT_TYPE);
    }

    @Test
    void aProtobufValueIsNotReadAsTextOrJson() {
        // {"a":1} is valid JSON and text, but the schema version says it is Protobuf.
        IncomingMessage marked = protobuf("{\"a\":1}".getBytes(StandardCharsets.UTF_8), 3);

        for (Class<?> type : List.of(String.class, Value.class, Map.class)) {
            assertThatThrownBy(() -> converter.toMessage(marked, "t", "s", null, type))
                    .isInstanceOf(MessageConversionException.class)
                    .hasMessageContaining("schema version 3")
                    .hasMessageContaining("byte[]");
        }

        assertThat(converter.toMessage(marked, "t", "s", null, byte[].class).getPayload())
                .isSameAs(marked.value());
    }

    @Test
    void aPayloadNoConverterCanWriteFails() {
        MessagingRatchetMessageConverter converter = new MessagingRatchetMessageConverter();
        converter.setMessagingConverter(new StringMessageConverter());
        assertThatThrownBy(() -> converter.toValue("orders", 42))
                .isInstanceOf(MessageConversionException.class)
                .hasMessageContaining("java.lang.Integer")
                .hasMessageContaining("orders");
        assertThatThrownBy(() -> converter.toValue("orders", null))
                .isInstanceOf(NullPointerException.class);
    }
}
