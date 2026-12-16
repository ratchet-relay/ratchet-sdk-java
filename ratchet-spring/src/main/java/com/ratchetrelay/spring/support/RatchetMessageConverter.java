package com.ratchetrelay.spring.support;

import com.ratchetrelay.client.messaging.IncomingMessage;
import com.ratchetrelay.spring.listener.Acknowledgment;
import java.lang.reflect.Type;
import org.springframework.messaging.Message;

/**
 * Converts values both ways. Receiving, it turns a {@link IncomingMessage} into a spring-messaging
 * {@link Message}: the headers of {@link RatchetHeaders} and the value converted to the type the
 * listener method asks for. Publishing, it turns the template's payload into the value's bytes.
 */
public interface RatchetMessageConverter {

    /**
     * Makes the message of a delivery.
     *
     * @param delivery       the delivery
     * @param topic          the topic
     * @param subscription   the subscription name
     * @param acknowledgment the acknowledgment of the batch, or {@code null} when the container acks
     * @param payloadType    the type the payload is converted to; {@code null}, {@code Object} or
     *                       {@code byte[]} keep the value as it came
     * @return the message
     * @throws org.springframework.messaging.converter.MessageConversionException when the value cannot
     *         be converted
     */
    Message<?> toMessage(
            IncomingMessage delivery,
            String topic,
            String subscription,
            Acknowledgment acknowledgment,
            Type payloadType);

    /**
     * Makes the value of a message to publish.
     *
     * @param topic   the topic it goes to
     * @param payload the payload; a {@code byte[]} is returned as it is, never copied
     * @return the value
     * @throws org.springframework.messaging.converter.MessageConversionException when the payload cannot
     *         be converted
     */
    byte[] toValue(String topic, Object payload);
}
