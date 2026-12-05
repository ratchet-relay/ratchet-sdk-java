package com.ratchetrelay.spring.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.context.annotation.Import;

/**
 * Turns on {@link RatchetListener} methods in a plain Spring application: registers the
 * {@link RatchetListenerAnnotationBeanPostProcessor} and the {@code RatchetListenerEndpointRegistry}. A
 * {@code RatchetListenerContainerFactory} bean named {@code ratchetListenerContainerFactory} is the
 * default factory. Spring Boot applies it by itself.
 *
 * <pre>{@code
 * @Configuration
 * @EnableRatchet
 * class RatchetConfig {
 *     @Bean
 *     RatchetListenerContainerFactory ratchetListenerContainerFactory(RatchetClient client) {
 *         RatchetListenerContainerFactory factory = new RatchetListenerContainerFactory();
 *         factory.setClient(client);
 *         return factory;
 *     }
 * }
 * }</pre>
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Import(RatchetBootstrapConfiguration.class)
public @interface EnableRatchet {
}
