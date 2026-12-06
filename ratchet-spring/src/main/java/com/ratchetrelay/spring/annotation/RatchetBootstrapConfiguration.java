package com.ratchetrelay.spring.annotation;

import com.ratchetrelay.spring.config.RatchetListenerConfigUtils;
import com.ratchetrelay.spring.config.RatchetListenerEndpointRegistry;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar;
import org.springframework.core.type.AnnotationMetadata;

/** Registers the beans of {@link EnableRatchet} unless they exist. */
class RatchetBootstrapConfiguration implements ImportBeanDefinitionRegistrar {

    @Override
    public void registerBeanDefinitions(
            AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
        if (!registry.containsBeanDefinition(
                RatchetListenerConfigUtils.RATCHET_LISTENER_ANNOTATION_PROCESSOR_BEAN_NAME)) {
            RootBeanDefinition processor =
                    new RootBeanDefinition(RatchetListenerAnnotationBeanPostProcessor.class);
            processor.setRole(BeanDefinition.ROLE_INFRASTRUCTURE);
            registry.registerBeanDefinition(
                    RatchetListenerConfigUtils.RATCHET_LISTENER_ANNOTATION_PROCESSOR_BEAN_NAME,
                    processor);
        }

        if (!registry.containsBeanDefinition(
                RatchetListenerConfigUtils.RATCHET_LISTENER_ENDPOINT_REGISTRY_BEAN_NAME)) {
            RootBeanDefinition endpoints =
                    new RootBeanDefinition(RatchetListenerEndpointRegistry.class);
            endpoints.setRole(BeanDefinition.ROLE_INFRASTRUCTURE);
            registry.registerBeanDefinition(
                    RatchetListenerConfigUtils.RATCHET_LISTENER_ENDPOINT_REGISTRY_BEAN_NAME,
                    endpoints);
        }
    }
}
