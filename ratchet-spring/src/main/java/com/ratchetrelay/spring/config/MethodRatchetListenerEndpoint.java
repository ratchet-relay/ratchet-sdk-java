package com.ratchetrelay.spring.config;

import com.ratchetrelay.client.messaging.SubscribeStart;
import com.ratchetrelay.spring.listener.AckMode;
import com.ratchetrelay.spring.listener.DefaultRatchetListenerContainer;
import com.ratchetrelay.spring.listener.RatchetListenerContainer;
import com.ratchetrelay.spring.support.MessagingRatchetMessageConverter;
import com.ratchetrelay.spring.support.RatchetMessageConverter;
import java.lang.reflect.Method;
import org.springframework.messaging.handler.annotation.support.MessageHandlerMethodFactory;
import org.springframework.messaging.handler.invocation.InvocableHandlerMethod;

/**
 * An endpoint that calls a bean method.
 * The annotation post-processor makes one per {@code @RatchetListener}; it can also be made in code
 * and given to {@link RatchetListenerEndpointRegistry#registerListenerContainer}.
 */
public class MethodRatchetListenerEndpoint implements RatchetListenerEndpoint {

    private String id;
    private String topic;
    private String subscription;
    private Boolean autoStartup;
    private Boolean batchListener;
    private AckMode ackMode;
    private Integer deliveryConcurrency;
    private Integer batchMaxMessages;
    private Integer batchMaxBytes;
    private SubscribeStart start;
    private Object bean;
    private Method method;
    private MessageHandlerMethodFactory messageHandlerMethodFactory;

    /** An endpoint with nothing set. */
    public MethodRatchetListenerEndpoint() {}

    @Override
    public String getId() {
        return id;
    }

    /**
     * Sets the container id.
     *
     * @param id the id, or {@code null} for {@code topic/subscription}
     */
    public void setId(String id) {
        this.id = id;
    }

    @Override
    public String getTopic() {
        return topic;
    }

    /**
     * Sets the topic.
     *
     * @param topic the topic name
     */
    public void setTopic(String topic) {
        this.topic = topic;
    }

    @Override
    public String getSubscription() {
        return subscription;
    }

    /**
     * Sets the subscription name.
     *
     * @param subscription the name
     */
    public void setSubscription(String subscription) {
        this.subscription = subscription;
    }

    @Override
    public Boolean getAutoStartup() {
        return autoStartup;
    }

    /**
     * Sets whether the container starts with the context.
     *
     * @param autoStartup the setting, or {@code null} for the factory's
     */
    public void setAutoStartup(Boolean autoStartup) {
        this.autoStartup = autoStartup;
    }

    @Override
    public Boolean getBatchListener() {
        return batchListener;
    }

    /**
     * Sets whether the method takes whole batches.
     *
     * @param batchListener the setting, or {@code null} for the factory's
     */
    public void setBatchListener(Boolean batchListener) {
        this.batchListener = batchListener;
    }

    @Override
    public AckMode getAckMode() {
        return ackMode;
    }

    /**
     * Sets when the container acks.
     *
     * @param ackMode the ack mode, or {@code null} for the factory's
     */
    public void setAckMode(AckMode ackMode) {
        this.ackMode = ackMode;
    }

    @Override
    public Integer getDeliveryConcurrency() {
        return deliveryConcurrency;
    }

    /**
     * Sets how many deliveries of a batch are handled at once.
     *
     * @param deliveryConcurrency the count, or {@code null} for the factory's
     */
    public void setDeliveryConcurrency(Integer deliveryConcurrency) {
        this.deliveryConcurrency = deliveryConcurrency;
    }

    @Override
    public Integer getBatchMaxMessages() {
        return batchMaxMessages;
    }

    /**
     * Sets the most messages in one batch.
     *
     * @param batchMaxMessages the count, or {@code null} for the factory's
     */
    public void setBatchMaxMessages(Integer batchMaxMessages) {
        this.batchMaxMessages = batchMaxMessages;
    }

    @Override
    public Integer getBatchMaxBytes() {
        return batchMaxBytes;
    }

    /**
     * Sets the most bytes in one batch.
     *
     * @param batchMaxBytes the size, or {@code null} for the factory's
     */
    public void setBatchMaxBytes(Integer batchMaxBytes) {
        this.batchMaxBytes = batchMaxBytes;
    }

    @Override
    public SubscribeStart getStart() {
        return start;
    }

    /**
     * Sets where the subscription starts when its name has no usable place.
     *
     * @param start the start, or {@code null} for the factory's
     */
    public void setStart(SubscribeStart start) {
        this.start = start;
    }

    /**
     * The bean whose method is called.
     *
     * @return the bean
     */
    public Object getBean() {
        return bean;
    }

    /**
     * Sets the bean whose method is called.
     *
     * @param bean the bean
     */
    public void setBean(Object bean) {
        this.bean = bean;
    }

    /**
     * The method called.
     *
     * @return the method
     */
    public Method getMethod() {
        return method;
    }

    /**
     * Sets the method called: one the bean's class can invoke (on a proxy, the proxy's).
     *
     * @param method the method
     */
    public void setMethod(Method method) {
        this.method = method;
    }

    /**
     * The factory of the invocable method.
     *
     * @return the factory
     */
    public MessageHandlerMethodFactory getMessageHandlerMethodFactory() {
        return messageHandlerMethodFactory;
    }

    /**
     * Sets the factory of the invocable method, which holds the argument resolvers.
     *
     * @param messageHandlerMethodFactory the factory
     */
    public void setMessageHandlerMethodFactory(
            MessageHandlerMethodFactory messageHandlerMethodFactory) {
        this.messageHandlerMethodFactory = messageHandlerMethodFactory;
    }

    /**
     * {@inheritDoc}
     *
     * @throws IllegalStateException when the bean, method or handler method factory is missing, or the
     *                               method has a parameter the container cannot supply
     */
    @Override
    public void setupListenerContainer(
            RatchetListenerContainer container, RatchetMessageConverter converter) {
        if (bean == null || method == null) {
            throw new IllegalStateException("Endpoint " + this + " has no bean or method");
        }

        if (messageHandlerMethodFactory == null) {
            throw new IllegalStateException(
                    "Endpoint " + this + " has no MessageHandlerMethodFactory");
        }

        InvocableHandlerMethod handler =
                messageHandlerMethodFactory.createInvocableHandlerMethod(bean, method);
        AckMode mode =
                container instanceof DefaultRatchetListenerContainer
                        ? ((DefaultRatchetListenerContainer) container)
                                .getContainerProperties()
                                .getAckMode()
                        : AckMode.BATCH;
        RatchetMessageConverter messages =
                converter != null ? converter : new MessagingRatchetMessageConverter();
        container.setupMessageListener(
                MessagingListenerAdapter.create(
                        handler,
                        Boolean.TRUE.equals(batchListener),
                        mode,
                        messages,
                        container.getTopic(),
                        container.getSubscription()));
    }

    @Override
    public String toString() {
        return "MethodRatchetListenerEndpoint{"
                + (id != null ? id : topic + "/" + subscription)
                + (method != null
                        ? ", " + method.getDeclaringClass().getSimpleName() + "." + method.getName()
                        : "")
                + "}";
    }
}
