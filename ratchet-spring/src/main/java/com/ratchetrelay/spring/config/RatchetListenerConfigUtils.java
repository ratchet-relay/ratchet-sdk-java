package com.ratchetrelay.spring.config;

/**
 * Bean names of the listener infrastructure.
 */
public final class RatchetListenerConfigUtils {

    /** The bean name of the {@code RatchetListenerAnnotationBeanPostProcessor}. */
    public static final String RATCHET_LISTENER_ANNOTATION_PROCESSOR_BEAN_NAME =
            "com.ratchetrelay.spring.config.internalRatchetListenerAnnotationProcessor";

    /** The bean name of the {@link RatchetListenerEndpointRegistry}. */
    public static final String RATCHET_LISTENER_ENDPOINT_REGISTRY_BEAN_NAME =
            "com.ratchetrelay.spring.config.internalRatchetListenerEndpointRegistry";

    /** The container factory a {@code @RatchetListener} uses when it names none. */
    public static final String DEFAULT_CONTAINER_FACTORY_BEAN_NAME =
            "ratchetListenerContainerFactory";

    private RatchetListenerConfigUtils() {}
}
