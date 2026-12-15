package com.ratchetrelay.spring.boot.autoconfigure;

import com.ratchetrelay.client.RatchetClient;
import com.ratchetrelay.client.messaging.SubscribeOptions;
import com.ratchetrelay.spring.config.RatchetListenerContainerFactory;
import com.ratchetrelay.spring.listener.ContainerProperties;
import com.ratchetrelay.spring.listener.RatchetErrorHandler;
import com.ratchetrelay.spring.support.RatchetMessageConverter;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.boot.context.properties.source.InvalidConfigurationPropertyValueException;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.util.unit.DataSize;

/**
 * Applies the {@code ratchet.consumer.*} and {@code ratchet.listener.*} properties, the
 * {@code RatchetMessageConverter}, {@code RatchetErrorHandler} and {@code ObservationRegistry} beans
 * and, with virtual threads on, a virtual-thread executor to a
 * {@link RatchetListenerContainerFactory}. Inject it to give a factory of your own the same settings.
 */
public class RatchetListenerContainerFactoryConfigurer {

    private final RatchetProperties properties;
    private RatchetMessageConverter messageConverter;
    private RatchetErrorHandler errorHandler;
    private AsyncTaskExecutor listenerTaskExecutor;
    private ObservationRegistry observationRegistry;

    RatchetListenerContainerFactoryConfigurer(RatchetProperties properties) {
        this.properties = properties;
    }

    void setMessageConverter(RatchetMessageConverter messageConverter) {
        this.messageConverter = messageConverter;
    }

    void setErrorHandler(RatchetErrorHandler errorHandler) {
        this.errorHandler = errorHandler;
    }

    void setListenerTaskExecutor(AsyncTaskExecutor listenerTaskExecutor) {
        this.listenerTaskExecutor = listenerTaskExecutor;
    }

    void setObservationRegistry(ObservationRegistry observationRegistry) {
        this.observationRegistry = observationRegistry;
    }

    /**
     * Configures a factory with the client and the settings.
     *
     * @param factory the factory
     * @param client  the client its containers subscribe through
     * @throws InvalidConfigurationPropertyValueException when a property is out of range
     */
    public void configure(RatchetListenerContainerFactory factory, RatchetClient client) {
        factory.setClient(client);

        if (messageConverter != null) {
            factory.setMessageConverter(messageConverter);
        }

        if (errorHandler != null) {
            factory.setErrorHandler(errorHandler);
        }

        if (observationRegistry != null) {
            factory.setObservationRegistry(observationRegistry);
        }

        RatchetProperties.Listener listener = properties.getListener();
        factory.setBatchListener(listener.getType() == RatchetProperties.Listener.Type.BATCH);
        factory.setAutoStartup(listener.isAutoStartup());
        ContainerProperties container = factory.getContainerProperties();

        if (listener.getAckMode() != null) {
            container.setAckMode(listener.getAckMode());
        }

        try {
            container.setDeliveryConcurrency(listener.getDeliveryConcurrency());
        } catch (IllegalArgumentException e) {
            throw new InvalidConfigurationPropertyValueException(
                    "ratchet.listener.delivery-concurrency",
                    listener.getDeliveryConcurrency(),
                    e.getMessage());
        }

        if (listener.getShutdownTimeout() != null) {
            try {
                container.setShutdownTimeout(listener.getShutdownTimeout());
            } catch (IllegalArgumentException e) {
                throw new InvalidConfigurationPropertyValueException(
                        "ratchet.listener.shutdown-timeout",
                        listener.getShutdownTimeout(),
                        e.getMessage());
            }
        }

        container.setSubscribeOptions(subscribeOptions(properties.getConsumer()));
        container.setObservationEnabled(listener.isObservationEnabled());

        if (listenerTaskExecutor != null) {
            container.setListenerTaskExecutor(listenerTaskExecutor);
        }
    }

    private static SubscribeOptions subscribeOptions(RatchetProperties.Consumer consumer) {
        SubscribeOptions.Builder builder = SubscribeOptions.builder();

        if (consumer.getBatchMaxMessages() != null) {
            try {
                builder.batchMaxMessages(consumer.getBatchMaxMessages());
            } catch (IllegalArgumentException e) {
                throw new InvalidConfigurationPropertyValueException(
                        "ratchet.consumer.batch-max-messages",
                        consumer.getBatchMaxMessages(),
                        e.getMessage());
            }
        }

        DataSize bytes = consumer.getBatchMaxBytes();

        if (bytes != null) {
            try {
                builder.batchMaxBytes(Math.toIntExact(bytes.toBytes()));
            } catch (IllegalArgumentException | ArithmeticException e) {
                throw new InvalidConfigurationPropertyValueException(
                        "ratchet.consumer.batch-max-bytes", bytes, "must be 1 byte to 2GB");
            }
        }

        if (consumer.getStart() != null) {
            builder.start(consumer.getStart());
        }

        return builder.build();
    }
}
