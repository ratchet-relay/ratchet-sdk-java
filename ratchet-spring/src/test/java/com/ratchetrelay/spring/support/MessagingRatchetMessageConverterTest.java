package com.ratchetrelay.spring.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ratchetrelay.client.messaging.Delivery;
import com.ratchetrelay.spring.core.FakeSubscription;
import com.ratchetrelay.spring.listener.Acknowledgment;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.converter.MessageConversionException;
import org.springframework.messaging.converter.StringMessageConverter;

class MessagingRatchetMessageConverterTest {

    private final MessagingRatchetMessageConverter converter =
            new MessagingRatchetMessageConverter();
    private final Delivery delivery = FakeSubscription.delivery(42, "{\"a\":1}");

    public static class Value {
        public int a;
    }

    @Test
    void setsEveryHeader() {
        Acknowledgment ack = () -> {};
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
        Delivery bad = FakeSubscription.delivery(1, "not json");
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
