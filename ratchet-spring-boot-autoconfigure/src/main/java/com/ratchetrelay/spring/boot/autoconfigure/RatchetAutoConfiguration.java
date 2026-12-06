package com.ratchetrelay.spring.boot.autoconfigure;

import com.ratchetrelay.client.AddressResolver;
import com.ratchetrelay.client.NodeAddress;
import com.ratchetrelay.client.RatchetClient;
import com.ratchetrelay.client.TlsConfig;
import com.ratchetrelay.spring.core.DefaultRatchetSessionFactory;
import com.ratchetrelay.spring.core.RatchetAdmin;
import com.ratchetrelay.spring.core.RatchetOperations;
import com.ratchetrelay.spring.core.RatchetSessionFactory;
import com.ratchetrelay.spring.core.RatchetTemplate;
import com.ratchetrelay.spring.support.RatchetMessageConverter;
import io.micrometer.observation.ObservationRegistry;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.ssl.SslAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.source.InvalidConfigurationPropertyValueException;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/**
 * Auto-configuration of Ratchet: the {@link RatchetClient}, built from {@link RatchetConnectionDetails}
 * and {@link RatchetProperties} and then each {@link RatchetClientBuilderCustomizer}, and the
 * {@link RatchetAdmin} that creates the missing topics of {@code RatchetTopic} beans, the
 * {@link RatchetSessionFactory} and {@link RatchetTemplate} for publishing, and the listener side:
 * {@code @RatchetListener} methods with the {@code ratchetListenerContainerFactory} (see
 * {@link RatchetAnnotationDrivenConfiguration}). A {@code RatchetTransactionManager} is not created:
 * declare one over the {@link RatchetSessionFactory} bean when wanted.
 *
 * <p>The application starts even when no Ratchet node answers (owner, 2026-12-05): the failure is
 * logged at ERROR, Ratchet calls throw until a node answers, and each call tries to connect again, at
 * most once a second; {@code ratchet.fail-fast=true} makes that failure stop the start instead.
 * Settings that are wrong on their face (no node, an address that does not parse, no SSL bundle)
 * always stop the start. The client is closed with the context.
 */
@AutoConfiguration(
        after = SslAutoConfiguration.class,
        afterName = "org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration")
@ConditionalOnClass(RatchetClient.class)
@EnableConfigurationProperties(RatchetProperties.class)
@Import(RatchetAnnotationDrivenConfiguration.class)
public final class RatchetAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(RatchetConnectionDetails.class)
    PropertiesRatchetConnectionDetails ratchetConnectionDetails(
            RatchetProperties properties, ObjectProvider<SslBundles> sslBundles) {
        return new PropertiesRatchetConnectionDetails(properties, sslBundles.getIfAvailable());
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean
    RatchetClient ratchetClient(
            RatchetConnectionDetails connectionDetails,
            RatchetProperties properties,
            ObjectProvider<RatchetClientBuilderCustomizer> customizers) {
        RatchetClient.Builder builder = builder(connectionDetails, properties);
        customizers.orderedStream().forEach(customizer -> customizer.customize(builder));
        LazyRatchetClient client =
                new LazyRatchetClient(
                        builder::build, String.join(",", connectionDetails.getNodes()));
        client.connectAtStart(properties.isFailFast());
        return client;
    }

    @Bean
    @ConditionalOnMissingBean
    RatchetAdmin ratchetAdmin(RatchetClient client, RatchetProperties properties) {
        RatchetAdmin admin = new RatchetAdmin(client);
        admin.setAutoCreate(properties.getAdmin().isAutoCreate());
        admin.setFailFast(properties.getAdmin().isFailFast());
        return admin;
    }

    @Bean
    @ConditionalOnMissingBean(RatchetSessionFactory.class)
    DefaultRatchetSessionFactory ratchetSessionFactory(RatchetClient client) {
        return new DefaultRatchetSessionFactory(client);
    }

    @Bean
    @ConditionalOnMissingBean(RatchetOperations.class)
    RatchetTemplate ratchetTemplate(
            RatchetSessionFactory sessionFactory,
            RatchetProperties properties,
            ObjectProvider<RatchetMessageConverter> messageConverter,
            ObjectProvider<ObservationRegistry> observationRegistry) {
        RatchetTemplate template = new RatchetTemplate(sessionFactory);
        template.setDefaultTopic(properties.getTemplate().getDefaultTopic());
        template.setObservationEnabled(properties.getTemplate().isObservationEnabled());
        template.setObservationRegistry(observationRegistry.getIfUnique());
        RatchetMessageConverter converter = messageConverter.getIfUnique();

        if (converter != null) {
            template.setMessageConverter(converter);
        }

        return template;
    }

    /** A builder with the connection details and properties applied. */
    static RatchetClient.Builder builder(
            RatchetConnectionDetails connectionDetails, RatchetProperties properties) {
        List<String> nodes = connectionDetails.getNodes();

        if (nodes == null || nodes.isEmpty()) {
            throw new IllegalStateException(
                    "No Ratchet node to connect to: set ratchet.nodes (host:port, one or more)");
        }

        RatchetClient.Builder builder = RatchetClient.builder();

        for (String node : nodes) {
            try {
                builder.node(node);
            } catch (IllegalArgumentException e) {
                throw new InvalidConfigurationPropertyValueException(
                        "ratchet.nodes", node, e.getMessage());
            }
        }

        SslBundle bundle = connectionDetails.getSslBundle();

        if (bundle == null) {
            throw new IllegalStateException(
                    "The Ratchet connection details have no SSL bundle: Ratchet always uses TLS");
        }

        builder.tls(TlsConfig.fromSslContext(bundle.createSslContext()));

        if (properties.getServerIdentity() != null) {
            try {
                builder.serverIdentity(properties.getServerIdentity());
            } catch (IllegalArgumentException e) {
                throw new InvalidConfigurationPropertyValueException(
                        "ratchet.server-identity", properties.getServerIdentity(), e.getMessage());
            }
        }

        if (properties.getConnectTimeout() != null) {
            builder.connectTimeout(properties.getConnectTimeout());
        }

        if (properties.getRequestTimeout() != null) {
            builder.requestTimeout(properties.getRequestTimeout());
        }

        if (properties.getMaxRedirects() != null) {
            builder.maxRedirects(properties.getMaxRedirects());
        }

        if (!properties.getAddressMap().isEmpty()) {
            builder.addressResolver(addressResolver(properties.getAddressMap()));
        }

        return builder;
    }

    /**
     * The resolver of {@code ratchet.address-map}: a listed advertised address maps to its value, any
     * other passes unchanged. Every entry is parsed at start.
     */
    static AddressResolver addressResolver(Map<String, String> addressMap) {
        Map<NodeAddress, NodeAddress> map = new HashMap<>();

        for (Map.Entry<String, String> entry : addressMap.entrySet()) {
            String property = "ratchet.address-map[" + entry.getKey() + "]";
            NodeAddress advertised = parse(property, entry.getKey());
            map.put(advertised, parse(property, entry.getValue()));
        }

        return advertised -> map.getOrDefault(advertised, advertised);
    }

    private static NodeAddress parse(String property, String hostPort) {
        try {
            return NodeAddress.parse(hostPort);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new InvalidConfigurationPropertyValueException(
                    property, hostPort, e.getMessage());
        }
    }
}
