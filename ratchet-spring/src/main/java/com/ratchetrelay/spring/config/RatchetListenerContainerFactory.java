package com.ratchetrelay.spring.config;

import com.ratchetrelay.client.RatchetClient;
import com.ratchetrelay.client.messaging.SubscribeOptions;
import com.ratchetrelay.spring.listener.ContainerProperties;
import com.ratchetrelay.spring.listener.DefaultRatchetListenerContainer;
import com.ratchetrelay.spring.listener.RatchetErrorHandler;
import com.ratchetrelay.spring.support.RatchetMessageConverter;
import io.micrometer.observation.ObservationRegistry;
import java.util.Objects;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ApplicationEventPublisherAware;
import org.springframework.util.StringUtils;

/**
 * Makes listener containers with shared settings. Its {@link #getContainerProperties() container
 * properties} are a template: each container gets a copy, with the endpoint's own settings on top.
 *
 * <pre>{@code
 * RatchetListenerContainerFactory factory = new RatchetListenerContainerFactory();
 * factory.setClient(client);
 * DefaultRatchetListenerContainer container = factory.createContainer("orders", "billing");
 * container.setupMessageListener((DeliveryListener) delivery -> handle(delivery));
 * container.start();
 * }</pre>
 */
public class RatchetListenerContainerFactory implements ApplicationEventPublisherAware {

    private final ContainerProperties containerProperties = new ContainerProperties();
    private RatchetClient client;
    private RatchetMessageConverter messageConverter;
    private RatchetErrorHandler errorHandler;
    private boolean batchListener;
    private boolean autoStartup = true;
    private ApplicationEventPublisher applicationEventPublisher;
    private ObservationRegistry observationRegistry;

    /** A factory with the default settings; set the client before making containers. */
    public RatchetListenerContainerFactory() {}

    /**
     * Sets the client the containers subscribe through.
     *
     * @param client the client
     */
    public void setClient(RatchetClient client) {
        this.client = Objects.requireNonNull(client, "client");
    }

    /**
     * The template of the containers' settings.
     *
     * @return the factory's instance, to change in place
     */
    public ContainerProperties getContainerProperties() {
        return containerProperties;
    }

    /**
     * Sets the converter of deliveries to messages for method listeners. Default: a
     * {@code MessagingRatchetMessageConverter}.
     *
     * @param messageConverter the converter
     */
    public void setMessageConverter(RatchetMessageConverter messageConverter) {
        this.messageConverter = messageConverter;
    }

    /**
     * Sets the error handler of the containers. Default: each container's
     * {@code DefaultRatchetErrorHandler}.
     *
     * @param errorHandler the handler
     */
    public void setErrorHandler(RatchetErrorHandler errorHandler) {
        this.errorHandler = errorHandler;
    }

    /**
     * Sets whether method listeners that do not say take whole batches. Default {@code false}.
     *
     * @param batchListener {@code true} for batch listeners
     */
    public void setBatchListener(boolean batchListener) {
        this.batchListener = batchListener;
    }

    /**
     * Sets whether containers whose endpoint does not say start with the context. Default {@code true}.
     *
     * @param autoStartup {@code false} to start them by hand
     */
    public void setAutoStartup(boolean autoStartup) {
        this.autoStartup = autoStartup;
    }

    /**
     * Sets the registry of the containers' observations, which the container properties turn on.
     *
     * @param observationRegistry the registry, or {@code null} for none (no observations)
     */
    public void setObservationRegistry(ObservationRegistry observationRegistry) {
        this.observationRegistry = observationRegistry;
    }

    /**
     * Sets where the containers publish their {@code RatchetListenerStoppedEvent}s. Set by Spring when
     * the factory is a bean.
     *
     * @param applicationEventPublisher the publisher
     */
    @Override
    public void setApplicationEventPublisher(ApplicationEventPublisher applicationEventPublisher) {
        this.applicationEventPublisher = applicationEventPublisher;
    }

    /**
     * Makes the container of an endpoint, with the endpoint's listener set up.
     *
     * @param endpoint the endpoint
     * @return the container, not started
     * @throws IllegalStateException when no client is set, the endpoint has no topic or subscription, or
     *                               its listener does not suit the settings
     */
    public DefaultRatchetListenerContainer createListenerContainer(
            RatchetListenerEndpoint endpoint) {
        Objects.requireNonNull(endpoint, "endpoint");

        if (!StringUtils.hasText(endpoint.getTopic())
                || !StringUtils.hasText(endpoint.getSubscription())) {
            throw new IllegalStateException(
                    "Endpoint " + endpoint + " needs a topic and a subscription");
        }

        if (endpoint instanceof MethodRatchetListenerEndpoint
                && endpoint.getBatchListener() == null) {
            ((MethodRatchetListenerEndpoint) endpoint).setBatchListener(batchListener);
        }

        ContainerProperties properties = copy(containerProperties);

        if (endpoint.getAckMode() != null) {
            properties.setAckMode(endpoint.getAckMode());
        }

        if (endpoint.getDeliveryConcurrency() != null) {
            properties.setDeliveryConcurrency(endpoint.getDeliveryConcurrency());
        }

        if (endpoint.getBatchMaxMessages() != null
                || endpoint.getBatchMaxBytes() != null
                || endpoint.getStart() != null) {
            properties.setSubscribeOptions(merge(properties.getSubscribeOptions(), endpoint));
        }

        DefaultRatchetListenerContainer container =
                create(endpoint.getTopic(), endpoint.getSubscription(), properties);

        if (StringUtils.hasText(endpoint.getId())) {
            container.setListenerId(endpoint.getId());
        }

        if (endpoint.getAutoStartup() != null) {
            container.setAutoStartup(endpoint.getAutoStartup());
        }

        endpoint.setupListenerContainer(container, messageConverter);
        return container;
    }

    /**
     * Makes a container in code; give it a listener with {@code setupMessageListener}.
     *
     * @param topic        the topic
     * @param subscription the subscription name
     * @return the container, not started, with id {@code topic/subscription}
     * @throws IllegalStateException when no client is set
     */
    public DefaultRatchetListenerContainer createContainer(String topic, String subscription) {
        return create(topic, subscription, copy(containerProperties));
    }

    private DefaultRatchetListenerContainer create(
            String topic, String subscription, ContainerProperties properties) {
        if (client == null) {
            throw new IllegalStateException(
                    "RatchetListenerContainerFactory has no client: call setClient");
        }

        DefaultRatchetListenerContainer container =
                new DefaultRatchetListenerContainer(client, topic, subscription, properties);

        if (errorHandler != null) {
            container.setErrorHandler(errorHandler);
        }

        container.setApplicationEventPublisher(applicationEventPublisher);
        container.setAutoStartup(autoStartup);
        container.setObservationRegistry(observationRegistry);
        return container;
    }

    private static ContainerProperties copy(ContainerProperties template) {
        ContainerProperties copy = new ContainerProperties();
        copy.setAckMode(template.getAckMode());
        copy.setDeliveryConcurrency(template.getDeliveryConcurrency());
        copy.setShutdownTimeout(template.getShutdownTimeout());
        copy.setSubscribeOptions(template.getSubscribeOptions());
        copy.setListenerTaskExecutor(template.getListenerTaskExecutor());
        copy.setObservationEnabled(template.isObservationEnabled());
        copy.setObservationConvention(template.getObservationConvention());
        return copy;
    }

    /** The factory's options with the endpoint's settings over them; every field is kept. */
    private static SubscribeOptions merge(SubscribeOptions base, RatchetListenerEndpoint endpoint) {
        SubscribeOptions.Builder builder = SubscribeOptions.builder();
        int messages =
                endpoint.getBatchMaxMessages() != null
                        ? endpoint.getBatchMaxMessages()
                        : base.batchMaxMessages();
        int bytes =
                endpoint.getBatchMaxBytes() != null
                        ? endpoint.getBatchMaxBytes()
                        : base.batchMaxBytes();

        if (messages != 0) {
            builder.batchMaxMessages(messages);
        }

        if (bytes != 0) {
            builder.batchMaxBytes(bytes);
        }

        builder.start(endpoint.getStart() != null ? endpoint.getStart() : base.start());
        return builder.build();
    }
}
