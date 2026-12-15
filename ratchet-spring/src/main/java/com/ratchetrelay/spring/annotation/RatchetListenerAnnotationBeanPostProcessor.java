package com.ratchetrelay.spring.annotation;

import com.ratchetrelay.client.messaging.SubscribeStart;
import com.ratchetrelay.spring.config.MethodRatchetListenerEndpoint;
import com.ratchetrelay.spring.config.RatchetListenerConfigUtils;
import com.ratchetrelay.spring.config.RatchetListenerContainerFactory;
import com.ratchetrelay.spring.config.RatchetListenerEndpointRegistry;
import com.ratchetrelay.spring.listener.AckMode;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.BeanFactoryAware;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.BeanExpressionContext;
import org.springframework.beans.factory.config.BeanExpressionResolver;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.core.MethodIntrospector;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.log.LogAccessor;
import org.springframework.messaging.handler.annotation.support.DefaultMessageHandlerMethodFactory;
import org.springframework.messaging.handler.annotation.support.MessageHandlerMethodFactory;
import org.springframework.util.StringUtils;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.Validator;

/**
 * Finds {@link RatchetListener} methods, makes a {@link MethodRatchetListenerEndpoint} for each
 * annotation, and registers it with the {@link RatchetListenerEndpointRegistry} through its container
 * factory. Registered by {@link EnableRatchet}.
 *
 * <p>Methods are called through spring-messaging's handler methods, so {@code @Payload},
 * {@code @Header} and {@code Message<T>} work. The default {@link MessageHandlerMethodFactory} uses the
 * application's {@link Validator} bean when there is exactly one; set another factory for custom
 * argument resolvers.
 */
public class RatchetListenerAnnotationBeanPostProcessor
        implements BeanPostProcessor, BeanFactoryAware, SmartInitializingSingleton, Ordered {

    private static final LogAccessor LOG =
            new LogAccessor(RatchetListenerAnnotationBeanPostProcessor.class);

    private final Set<Class<?>> withoutListeners = ConcurrentHashMap.newKeySet();
    private final List<Pending> pending = new ArrayList<>();
    private BeanFactory beanFactory;
    private BeanExpressionResolver expressionResolver;
    private BeanExpressionContext expressionContext;
    private MessageHandlerMethodFactory messageHandlerMethodFactory;
    private volatile boolean singletonsReady;

    /** A post-processor with the default handler method factory. */
    public RatchetListenerAnnotationBeanPostProcessor() {}

    /**
     * Sets the factory of the invocable methods, for custom argument resolvers or validation.
     *
     * @param messageHandlerMethodFactory the factory
     */
    public void setMessageHandlerMethodFactory(
            MessageHandlerMethodFactory messageHandlerMethodFactory) {
        this.messageHandlerMethodFactory =
                Objects.requireNonNull(messageHandlerMethodFactory, "messageHandlerMethodFactory");
    }

    @Override
    public void setBeanFactory(BeanFactory beanFactory) {
        this.beanFactory = beanFactory;

        if (beanFactory instanceof ConfigurableBeanFactory) {
            ConfigurableBeanFactory configurable = (ConfigurableBeanFactory) beanFactory;
            this.expressionResolver = configurable.getBeanExpressionResolver();
            this.expressionContext = new BeanExpressionContext(configurable, null);
        }
    }

    @Override
    public int getOrder() {
        return LOWEST_PRECEDENCE;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        Class<?> target = AopUtils.getTargetClass(bean);

        if (withoutListeners.contains(target)) {
            return bean;
        }

        Map<Method, Set<RatchetListener>> methods =
                MethodIntrospector.selectMethods(
                        target,
                        (MethodIntrospector.MetadataLookup<Set<RatchetListener>>)
                                method -> {
                                    Set<RatchetListener> found =
                                            AnnotatedElementUtils.findMergedRepeatableAnnotations(
                                                    method,
                                                    RatchetListener.class,
                                                    RatchetListeners.class);
                                    return found.isEmpty() ? null : found;
                                });

        if (methods.isEmpty()) {
            withoutListeners.add(target);
            return bean;
        }

        for (Map.Entry<Method, Set<RatchetListener>> entry : methods.entrySet()) {
            Method invocable = AopUtils.selectInvocableMethod(entry.getKey(), bean.getClass());

            for (RatchetListener annotation : entry.getValue()) {
                Pending p =
                        new Pending(
                                endpoint(annotation, bean, invocable),
                                resolve(annotation.containerFactory()));

                if (singletonsReady) {
                    register(p);
                } else {
                    synchronized (pending) {
                        pending.add(p);
                    }
                }
            }
        }

        LOG.debug(
                () -> "Found " + methods.size() + " @RatchetListener methods on bean " + beanName);
        return bean;
    }

    @Override
    public void afterSingletonsInstantiated() {
        List<Pending> now;

        synchronized (pending) {
            now = new ArrayList<>(pending);
            pending.clear();
            singletonsReady = true;
        }

        for (Pending p : now) {
            register(p);
        }
    }

    private void register(Pending p) {
        RatchetListenerEndpointRegistry registry =
                beanFactory.getBean(
                        RatchetListenerConfigUtils.RATCHET_LISTENER_ENDPOINT_REGISTRY_BEAN_NAME,
                        RatchetListenerEndpointRegistry.class);
        String factoryName =
                StringUtils.hasText(p.factoryName)
                        ? p.factoryName
                        : RatchetListenerConfigUtils.DEFAULT_CONTAINER_FACTORY_BEAN_NAME;
        RatchetListenerContainerFactory factory;

        try {
            factory = beanFactory.getBean(factoryName, RatchetListenerContainerFactory.class);
        } catch (NoSuchBeanDefinitionException e) {
            throw new IllegalStateException(
                    "No RatchetListenerContainerFactory bean named "
                            + factoryName
                            + " for "
                            + p.endpoint
                            + ": declare one, or name another with containerFactory",
                    e);
        }

        registry.registerListenerContainer(p.endpoint, factory);
    }

    private MethodRatchetListenerEndpoint endpoint(
            RatchetListener annotation, Object bean, Method method) {
        MethodRatchetListenerEndpoint endpoint = new MethodRatchetListenerEndpoint();
        endpoint.setBean(bean);
        endpoint.setMethod(method);
        endpoint.setMessageHandlerMethodFactory(handlerMethodFactory());
        String where = method.getDeclaringClass().getName() + "." + method.getName();
        endpoint.setId(emptyToNull(resolve(annotation.id())));
        endpoint.setTopic(required(resolve(annotation.topic()), "topic", where));
        endpoint.setSubscription(
                required(resolve(annotation.subscription()), "subscription", where));
        endpoint.setAutoStartup(bool(resolve(annotation.autoStartup()), "autoStartup", where));
        endpoint.setBatchListener(bool(resolve(annotation.batch()), "batch", where));
        String ackMode = resolve(annotation.ackMode());

        if (StringUtils.hasText(ackMode)) {
            try {
                endpoint.setAckMode(AckMode.valueOf(ackMode.trim().toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException e) {
                throw invalid(where, "ackMode", ackMode, "BATCH or MANUAL");
            }
        }

        endpoint.setDeliveryConcurrency(
                integer(resolve(annotation.deliveryConcurrency()), "deliveryConcurrency", where));
        endpoint.setBatchMaxMessages(
                integer(resolve(annotation.batchMaxMessages()), "batchMaxMessages", where));
        String bytes = resolve(annotation.batchMaxBytes());

        if (StringUtils.hasText(bytes)) {
            try {
                endpoint.setBatchMaxBytes(Math.toIntExact(DataSize.parse(bytes.trim()).toBytes()));
            } catch (IllegalArgumentException | ArithmeticException e) {
                throw invalid(
                        where, "batchMaxBytes", bytes, "a size such as 1048576 or 1MB, below 2GB");
            }
        }

        String start = resolve(annotation.start());

        if (StringUtils.hasText(start)) {
            try {
                endpoint.setStart(SubscribeStart.valueOf(start.trim().toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException e) {
                throw invalid(where, "start", start, "RESUME, EARLIEST or LATEST");
            }
        }

        return endpoint;
    }

    private MessageHandlerMethodFactory handlerMethodFactory() {
        if (messageHandlerMethodFactory == null) {
            DefaultMessageHandlerMethodFactory factory = new DefaultMessageHandlerMethodFactory();
            factory.setBeanFactory(beanFactory);
            factory.setCustomArgumentResolvers(List.of(new RawPayloadArgumentResolver()));
            Validator validator = beanFactory.getBeanProvider(Validator.class).getIfUnique();

            if (validator != null) {
                factory.setValidator(validator);
            }

            factory.afterPropertiesSet();
            messageHandlerMethodFactory = factory;
        }

        return messageHandlerMethodFactory;
    }

    /** Resolves placeholders, then an expression. */
    private String resolve(String value) {
        if (!StringUtils.hasText(value)) {
            return value;
        }

        String resolved = value;

        if (beanFactory instanceof ConfigurableBeanFactory) {
            resolved = ((ConfigurableBeanFactory) beanFactory).resolveEmbeddedValue(value);
        }

        if (expressionResolver != null && resolved != null) {
            Object evaluated = expressionResolver.evaluate(resolved, expressionContext);
            resolved = evaluated == null ? null : evaluated.toString();
        }

        return resolved;
    }

    private static String emptyToNull(String value) {
        return StringUtils.hasText(value) ? value : null;
    }

    private static String required(String value, String attribute, String where) {
        if (!StringUtils.hasText(value)) {
            throw new IllegalStateException(
                    "@RatchetListener on " + where + " needs a " + attribute);
        }

        return value;
    }

    private static Boolean bool(String value, String attribute, String where) {
        if (!StringUtils.hasText(value)) {
            return null;
        }

        String v = value.trim();

        if (v.equalsIgnoreCase("true")) {
            return Boolean.TRUE;
        }

        if (v.equalsIgnoreCase("false")) {
            return Boolean.FALSE;
        }

        throw invalid(where, attribute, value, "true or false");
    }

    private static Integer integer(String value, String attribute, String where) {
        if (!StringUtils.hasText(value)) {
            return null;
        }

        try {
            return Integer.valueOf(value.trim());
        } catch (NumberFormatException e) {
            throw invalid(where, attribute, value, "a whole number");
        }
    }

    private static IllegalStateException invalid(
            String where, String attribute, String value, String expected) {
        return new IllegalStateException(
                "@RatchetListener on "
                        + where
                        + ": "
                        + attribute
                        + " '"
                        + value
                        + "' is not "
                        + expected);
    }

    private static final class Pending {
        final MethodRatchetListenerEndpoint endpoint;
        final String factoryName;

        Pending(MethodRatchetListenerEndpoint endpoint, String factoryName) {
            this.endpoint = endpoint;
            this.factoryName = factoryName;
        }
    }
}
