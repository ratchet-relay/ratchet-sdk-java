package com.ratchetrelay.spring.boot.autoconfigure;

import com.ratchetrelay.client.RatchetClient;
import com.ratchetrelay.spring.annotation.EnableRatchet;
import com.ratchetrelay.spring.config.RatchetListenerConfigUtils;
import com.ratchetrelay.spring.config.RatchetListenerContainerFactory;
import com.ratchetrelay.spring.listener.DefaultRatchetErrorHandler;
import com.ratchetrelay.spring.listener.RatchetErrorHandler;
import com.ratchetrelay.spring.support.MessagingRatchetMessageConverter;
import com.ratchetrelay.spring.support.RatchetMessageConverter;
import io.micrometer.observation.ObservationRegistry;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.thread.Threading;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.messaging.converter.CompositeMessageConverter;
import org.springframework.messaging.converter.JacksonJsonMessageConverter;
import org.springframework.messaging.converter.MessageConverter;
import org.springframework.messaging.converter.ProtobufMessageConverter;
import org.springframework.messaging.converter.StringMessageConverter;
import org.springframework.util.ClassUtils;
import tools.jackson.databind.json.JsonMapper;

/**
 * The listener side of {@link RatchetAutoConfiguration}: the message converter, the error handler, the container
 * factory and its configurer, and {@code @EnableRatchet}.
 */
@Configuration(proxyBeanMethods = false)
class RatchetAnnotationDrivenConfiguration {

    private static final boolean PROTOBUF_PRESENT =
            ClassUtils.isPresent(
                    "com.google.protobuf.Message",
                    RatchetAnnotationDrivenConfiguration.class.getClassLoader());

    private static final boolean JACKSON_PRESENT =
            ClassUtils.isPresent(
                    "tools.jackson.databind.json.JsonMapper",
                    RatchetAnnotationDrivenConfiguration.class.getClassLoader());

    @Bean
    @ConditionalOnMissingBean
    RatchetErrorHandler ratchetErrorHandler() {
        return new DefaultRatchetErrorHandler();
    }

    @Bean
    @ConditionalOnMissingBean
    RatchetListenerContainerFactoryConfigurer ratchetListenerContainerFactoryConfigurer(
            RatchetProperties properties,
            ObjectProvider<RatchetMessageConverter> messageConverter,
            ObjectProvider<RatchetErrorHandler> errorHandler,
            ObjectProvider<ObservationRegistry> observationRegistry,
            Environment environment) {
        RatchetListenerContainerFactoryConfigurer configurer =
                new RatchetListenerContainerFactoryConfigurer(properties);
        configurer.setMessageConverter(messageConverter.getIfUnique());
        configurer.setErrorHandler(errorHandler.getIfUnique());
        configurer.setObservationRegistry(observationRegistry.getIfUnique());

        if (Threading.VIRTUAL.isActive(environment)) {
            SimpleAsyncTaskExecutor executor = new SimpleAsyncTaskExecutor("ratchet-listener-");
            executor.setVirtualThreads(true);
            configurer.setListenerTaskExecutor(executor);
        }

        return configurer;
    }

    @Bean(name = RatchetListenerConfigUtils.DEFAULT_CONTAINER_FACTORY_BEAN_NAME)
    @ConditionalOnMissingBean(name = RatchetListenerConfigUtils.DEFAULT_CONTAINER_FACTORY_BEAN_NAME)
    RatchetListenerContainerFactory ratchetListenerContainerFactory(
            RatchetListenerContainerFactoryConfigurer configurer, RatchetClient client) {
        RatchetListenerContainerFactory factory = new RatchetListenerContainerFactory();
        configurer.configure(factory, client);
        return factory;
    }

    @Bean
    @ConditionalOnMissingBean
    RatchetMessageConverter ratchetMessageConverter(BeanFactory beanFactory) {
        MessagingRatchetMessageConverter converter = new MessagingRatchetMessageConverter();

        if (JACKSON_PRESENT) {
            Json.useApplicationMapper(converter, beanFactory);
        }

        return converter;
    }

    @Configuration(proxyBeanMethods = false)
    @EnableRatchet
    @ConditionalOnMissingBean(
            name = RatchetListenerConfigUtils.RATCHET_LISTENER_ANNOTATION_PROCESSOR_BEAN_NAME)
    static class EnableRatchetConfiguration {}

    /** Loaded only when Jackson 3 is present. */
    private static final class Json {

        /**
         * Values as JSON through the application's {@code JsonMapper} bean, when there is one. The
         * chain is otherwise the converter's default: text, then Protobuf when present, then JSON.
         */
        static void useApplicationMapper(
                MessagingRatchetMessageConverter converter, BeanFactory beanFactory) {
            JsonMapper mapper = beanFactory.getBeanProvider(JsonMapper.class).getIfUnique();

            if (mapper != null) {
                List<MessageConverter> converters = new ArrayList<>();
                converters.add(new StringMessageConverter());

                if (PROTOBUF_PRESENT) {
                    converters.add(Protobuf.converter());
                }

                converters.add(new JacksonJsonMessageConverter(mapper));
                converter.setMessagingConverter(new CompositeMessageConverter(converters));
            }
        }
    }

    /** Loaded only when protobuf-java is present. */
    private static final class Protobuf {
        static MessageConverter converter() {
            return new ProtobufMessageConverter();
        }
    }
}
