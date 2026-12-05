package com.ratchetrelay.spring.support;

import com.ratchetrelay.client.messaging.Delivery;
import com.ratchetrelay.spring.listener.Acknowledgment;
import java.lang.reflect.Type;
import org.springframework.messaging.Message;

/**
 * Turns a {@link Delivery} into a spring-messaging {@link Message}: the headers of
 * {@link RatchetHeaders} and the value converted to the type the listener method asks for. The publish
 * direction comes with the template.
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
    Message<?> toMessage(Delivery delivery, String topic, String subscription, Acknowledgment acknowledgment,
        Type payloadType);
}
