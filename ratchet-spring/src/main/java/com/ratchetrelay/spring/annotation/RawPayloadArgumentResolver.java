package com.ratchetrelay.spring.annotation;

import java.nio.charset.StandardCharsets;
import org.springframework.core.MethodParameter;
import org.springframework.messaging.Message;
import org.springframework.messaging.converter.MessageConversionException;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.handler.invocation.HandlerMethodArgumentResolver;

/**
 * Passes a {@code byte[]} or {@code String} payload as it is, empty or not. spring-messaging's
 * payload resolver refuses an empty payload, and an empty value is a valid Ratchet message. A
 * {@code @Payload} that asks for an expression or validation goes to spring-messaging's resolver.
 */
final class RawPayloadArgumentResolver implements HandlerMethodArgumentResolver {

    @Override
    public boolean supportsParameter(MethodParameter parameter) {
        Class<?> type = parameter.getParameterType();

        if (type != byte[].class && type != String.class) {
            return false;
        }

        if (parameter.getParameterAnnotations().length == 0) {
            return true;
        }

        Payload payload = parameter.getParameterAnnotation(Payload.class);
        return payload != null
                && payload.expression().isEmpty()
                && parameter.getParameterAnnotations().length == 1;
    }

    @Override
    public Object resolveArgument(MethodParameter parameter, Message<?> message) {
        Object payload = message.getPayload();

        if (parameter.getParameterType().isInstance(payload)) {
            return payload;
        }

        if (parameter.getParameterType() == byte[].class && payload instanceof String) {
            return ((String) payload).getBytes(StandardCharsets.UTF_8);
        }

        if (parameter.getParameterType() == String.class && payload instanceof byte[]) {
            return new String((byte[]) payload, StandardCharsets.UTF_8);
        }

        throw new MessageConversionException(
                message,
                "Cannot pass a "
                        + payload.getClass().getName()
                        + " payload as "
                        + parameter.getParameterType().getName());
    }
}
