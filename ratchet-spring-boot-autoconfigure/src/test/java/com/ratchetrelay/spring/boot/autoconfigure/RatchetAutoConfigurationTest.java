package com.ratchetrelay.spring.boot.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ratchetrelay.client.AddressResolver;
import com.ratchetrelay.client.NodeAddress;
import com.ratchetrelay.client.RatchetClient;
import com.ratchetrelay.client.exception.ConnectionException;
import com.ratchetrelay.spring.boot.autoconfigure.health.RatchetHealthContributorAutoConfiguration;
import com.ratchetrelay.spring.boot.autoconfigure.health.RatchetHealthIndicator;
import com.ratchetrelay.spring.core.DefaultRatchetSessionFactory;
import com.ratchetrelay.spring.core.FakeClient;
import com.ratchetrelay.spring.core.RatchetAdmin;
import com.ratchetrelay.spring.core.RatchetOperations;
import com.ratchetrelay.spring.core.RatchetSessionFactory;
import com.ratchetrelay.spring.core.RatchetTemplate;
import com.ratchetrelay.spring.core.RatchetTopic;
import com.ratchetrelay.spring.core.RatchetTransactionManager;
import com.ratchetrelay.spring.core.RecordingObservations;
import com.ratchetrelay.spring.support.MessagingRatchetMessageConverter;
import com.ratchetrelay.spring.support.RatchetMessageConverter;
import io.micrometer.observation.ObservationRegistry;
import java.io.IOException;
import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.ssl.SslAutoConfiguration;
import org.springframework.boot.context.properties.source.InvalidConfigurationPropertyValueException;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.MapPropertySource;

class RatchetAutoConfigurationTest {

    private static final String[] BUNDLE = {
        "spring.ssl.bundle.pem.ratchet.keystore.certificate=classpath:certs/client.pem",
        "spring.ssl.bundle.pem.ratchet.keystore.private-key=classpath:certs/client.key",
        "spring.ssl.bundle.pem.ratchet.truststore.certificate=classpath:certs/nodes-ca.pem",
        "ratchet.ssl.bundle=ratchet",
        "ratchet.connect-timeout=1s",
    };

    private final ApplicationContextRunner runner =
            new ApplicationContextRunner()
                    .withConfiguration(
                            AutoConfigurations.of(
                                    SslAutoConfiguration.class,
                                    RatchetAutoConfiguration.class,
                                    RatchetHealthContributorAutoConfiguration.class));

    private final FakeClient fake = new FakeClient();

    /** A port with nothing listening. */
    private static int closedPort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    @Test
    void theTemplateSendsThroughTheSessionFactoryAndNoTransactionManagerIsMade() {
        runner.withBean(RatchetClient.class, fake::client)
                .withPropertyValues("ratchet.template.default-topic=orders")
                .run(context -> {
                    assertThat(context)
                            .hasSingleBean(RatchetSessionFactory.class)
                            .hasSingleBean(RatchetTemplate.class)
                            .doesNotHaveBean(RatchetTransactionManager.class);
                    RatchetTemplate template = context.getBean(RatchetTemplate.class);
                    assertThat(template.getSessionFactory())
                            .isSameAs(context.getBean(RatchetSessionFactory.class));
                    assertThat(template.getSessionFactory().getClient()).isSameAs(fake.client());
                    assertThat(template.getDefaultTopic()).isEqualTo("orders");
                    assertThat(template.getMessageConverter())
                            .isSameAs(context.getBean(RatchetMessageConverter.class));
                    template.sendDefault("x");
                    assertThat(fake.calls)
                            .hasSize(1)
                            .allMatch(call -> call.startsWith("send orders "));
                });
    }

    @Test
    void theTemplateObservesSendsWithTheApplicationsRegistryWhenTheyAreOn() {
        RecordingObservations observations = new RecordingObservations();
        ApplicationContextRunner withRegistry =
                runner.withBean(RatchetClient.class, fake::client)
                        .withBean(ObservationRegistry.class, () -> observations.registry);
        withRegistry.run(context -> {
            context.getBean(RatchetTemplate.class).send("orders", "x");
            assertThat(observations.stopped).isEmpty();
        });
        withRegistry
                .withPropertyValues("ratchet.template.observation-enabled=true")
                .run(context -> {
                    context.getBean(RatchetTemplate.class).send("orders", "x");
                    assertThat(observations.stopped)
                            .singleElement()
                            .extracting(c -> c.getName())
                            .isEqualTo("ratchet.template");
                });
        runner.withBean(RatchetClient.class, fake::client)
                .withPropertyValues("ratchet.template.observation-enabled=true")
                .run(context -> {
                    context.getBean(RatchetTemplate.class).send("orders", "no registry");
                    assertThat(fake.calls).hasSize(3);
                });
    }

    @Test
    void theApplicationsOperationsSessionFactoryAndConverterWin() {
        DefaultRatchetSessionFactory own = new DefaultRatchetSessionFactory(fake.client());
        MessagingRatchetMessageConverter converter = new MessagingRatchetMessageConverter();
        runner.withBean(RatchetClient.class, fake::client)
                .withBean(RatchetSessionFactory.class, () -> own)
                .withBean(RatchetMessageConverter.class, () -> converter)
                .run(context -> {
                    RatchetTemplate template = context.getBean(RatchetTemplate.class);
                    assertThat(template.getSessionFactory()).isSameAs(own);
                    assertThat(template.getMessageConverter()).isSameAs(converter);
                    assertThat(template.getDefaultTopic()).isNull();
                });
        runner.withBean(RatchetClient.class, fake::client)
                .withBean("myOperations", RatchetOperations.class, () -> new RatchetTemplate(own))
                .run(context ->
                        assertThat(context)
                                .hasSingleBean(RatchetOperations.class)
                                .hasBean("myOperations"));
    }

    @Test
    void theSessionFactoryClosesItsIdleSessionsWithTheContext() {
        runner.withBean(RatchetClient.class, fake::client)
                .run(context -> {
                    context.getBean(RatchetSessionFactory.class).createSession().close();
                    assertThat(fake.calls).isEmpty();
                });
        assertThat(fake.calls).containsExactly("close");
    }

    @Test
    void anApplicationClientReplacesOursAndGetsTheAdminAndHealth() {
        runner.withBean(RatchetClient.class, fake::client)
                .run(context -> {
                    assertThat(context)
                            .hasSingleBean(RatchetClient.class)
                            .hasSingleBean(RatchetAdmin.class)
                            .hasSingleBean(RatchetHealthIndicator.class);
                    assertThat(context.getBean(RatchetClient.class)).isSameAs(fake.client());
                });
    }

    @Test
    void theAdminCreatesTopicsAtStartUnlessAutoCreateIsOff() {
        runner.withBean(RatchetClient.class, fake::client)
                .withBean(RatchetTopic.class, () -> RatchetTopic.of("orders"))
                .run(context ->
                        assertThat(fake.calls).containsExactly("get orders", "create orders"));
        fake.calls.clear();
        runner.withBean(RatchetClient.class, fake::client)
                .withBean(RatchetTopic.class, () -> RatchetTopic.of("orders"))
                .withPropertyValues("ratchet.admin.auto-create=false")
                .run(context -> assertThat(fake.calls).isEmpty());
    }

    @Test
    void adminFailFastStopsTheStart() {
        fake.get =
                name -> {
                    throw new ConnectionException("down");
                };
        runner.withBean(RatchetClient.class, fake::client)
                .withBean(RatchetTopic.class, () -> RatchetTopic.of("orders"))
                .run(context -> assertThat(context).hasNotFailed());
        runner.withBean(RatchetClient.class, fake::client)
                .withBean(RatchetTopic.class, () -> RatchetTopic.of("orders"))
                .withPropertyValues("ratchet.admin.fail-fast=true")
                .run(context ->
                        assertThat(context)
                                .hasFailed()
                                .getFailure()
                                .isInstanceOf(ConnectionException.class));
    }

    @Test
    void noNodeStopsTheStart() {
        runner.withPropertyValues(BUNDLE)
                .run(context ->
                        assertThat(context)
                                .hasFailed()
                                .getFailure()
                                .rootCause()
                                .hasMessageContaining("set ratchet.nodes"));
    }

    @Test
    void noSslBundleStopsTheStart() {
        runner.withPropertyValues("ratchet.nodes=127.0.0.1:7443")
                .run(context ->
                        assertThat(context)
                                .hasFailed()
                                .getFailure()
                                .rootCause()
                                .hasMessageContaining("ratchet.ssl.bundle is not set"));
    }

    @Test
    void anAddressThatDoesNotParseStopsTheStart() {
        runner.withPropertyValues(BUNDLE)
                .withPropertyValues("ratchet.nodes=no-port")
                .run(context ->
                        assertThat(context)
                                .hasFailed()
                                .getFailure()
                                .hasRootCauseInstanceOf(
                                        InvalidConfigurationPropertyValueException.class)
                                .rootCause()
                                .hasMessageContaining("ratchet.nodes"));
        runner.withPropertyValues(BUNDLE)
                .withPropertyValues("ratchet.nodes=127.0.0.1:7443")
                .withInitializer(addressMap("no-port"))
                .run(context ->
                        assertThat(context)
                                .hasFailed()
                                .getFailure()
                                .hasRootCauseInstanceOf(
                                        InvalidConfigurationPropertyValueException.class)
                                .rootCause()
                                .hasMessageContaining("ratchet.address-map[node1:7443]"));
    }

    @Test
    void theAddressMapKeepsAColonInABracketedKey() throws IOException {
        int port = closedPort();
        runner.withPropertyValues(BUNDLE)
                .withPropertyValues("ratchet.nodes=127.0.0.1:" + port)
                .withInitializer(addressMap("localhost:17443"))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(RatchetProperties.class).getAddressMap())
                            .containsExactly(Map.entry("node1:7443", "localhost:17443"));
                });
    }

    /**
     * Sets ratchet.address-map[node1:7443]: the test property helper would split the key at its colon,
     * as a .properties file does unless the colon is escaped.
     */
    private static ApplicationContextInitializer<ConfigurableApplicationContext> addressMap(
            String value) {
        return context ->
                context.getEnvironment()
                        .getPropertySources()
                        .addFirst(
                                new MapPropertySource(
                                        "address-map",
                                        Map.of("ratchet.address-map[node1:7443]", value)));
    }

    @Test
    void anUnreachableServerDoesNotStopTheStart() throws IOException {
        int port = closedPort();
        runner.withPropertyValues(BUNDLE)
                .withPropertyValues("ratchet.nodes=127.0.0.1:" + port)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    RatchetClient client = context.getBean(RatchetClient.class);
                    assertThat(client).isInstanceOf(LazyRatchetClient.class);
                    assertThat(((LazyRatchetClient) client).isConnected()).isFalse();
                    assertThatThrownBy(client::cluster).isInstanceOf(ConnectionException.class);
                    Health health = context.getBean(RatchetHealthIndicator.class).health();
                    assertThat(health.getStatus()).isEqualTo(Status.DOWN);
                });
    }

    @Test
    void failFastStopsTheStartWhenTheServerIsUnreachable() throws IOException {
        int port = closedPort();
        runner.withPropertyValues(BUNDLE)
                .withPropertyValues("ratchet.nodes=127.0.0.1:" + port, "ratchet.fail-fast=true")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(causes(context.getStartupFailure()))
                            .anyMatch(ConnectionException.class::isInstance);
                });
    }

    private static List<Throwable> causes(Throwable failure) {
        List<Throwable> chain = new ArrayList<>();

        for (Throwable t = failure; t != null; t = t.getCause()) {
            chain.add(t);
        }

        return chain;
    }

    @Test
    void customizersRunInOrderAfterTheProperties() throws IOException {
        int port = closedPort();
        runner.withPropertyValues(BUNDLE)
                .withPropertyValues("ratchet.nodes=127.0.0.1:" + port)
                .withUserConfiguration(Customizers.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(Customizers.class).calls)
                            .containsExactly("first", "second");
                });
    }

    @Test
    void connectionDetailsOfTheApplicationReplaceTheProperties() throws IOException {
        int port = closedPort();
        runner.withPropertyValues(BUNDLE)
                .withUserConfiguration(Details.class)
                .withPropertyValues("details.port=" + port)
                .run(context -> {
                    assertThat(context)
                            .hasNotFailed()
                            .hasSingleBean(RatchetConnectionDetails.class)
                            .doesNotHaveBean(PropertiesRatchetConnectionDetails.class);
                    assertThat(context.getBean(RatchetClient.class))
                            .hasToString("RatchetClient[127.0.0.1:" + port + ", not connected]");
                });
    }

    @Test
    void theHealthIndicatorCanBeTurnedOff() {
        runner.withBean(RatchetClient.class, fake::client)
                .withPropertyValues("management.health.ratchet.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(RatchetHealthIndicator.class));
    }

    @Test
    void theHealthIsDownWhenTheClusterCannotBeAsked() {
        RatchetHealthIndicator indicator = new RatchetHealthIndicator(fake.client());
        assertThat(indicator.health().getStatus()).isEqualTo(Status.DOWN);
    }

    @Test
    void theAddressMapMapsListedAddressesAndPassesTheOthers() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("node1:7443", "localhost:17443");
        map.put("[::1]:7443", "127.0.0.1:27443");
        AddressResolver resolver = RatchetAutoConfiguration.addressResolver(map);
        assertThat(resolver.resolve(NodeAddress.parse("node1:7443")))
                .isEqualTo(NodeAddress.parse("localhost:17443"));
        assertThat(resolver.resolve(NodeAddress.parse("[::1]:7443")))
                .isEqualTo(NodeAddress.parse("127.0.0.1:27443"));
        assertThat(resolver.resolve(NodeAddress.parse("node2:7443")))
                .isEqualTo(NodeAddress.parse("node2:7443"));
    }

    @Configuration(proxyBeanMethods = false)
    static class Customizers {
        final List<String> calls = new ArrayList<>();

        @Bean
        @Order(2)
        RatchetClientBuilderCustomizer second() {
            return builder -> calls.add("second");
        }

        @Bean
        @Order(1)
        RatchetClientBuilderCustomizer first() {
            return builder -> calls.add("first");
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class Details {
        @Bean
        RatchetConnectionDetails details(
                SslBundles bundles, org.springframework.core.env.Environment env) {
            String port = env.getProperty("details.port");
            return new RatchetConnectionDetails() {
                @Override
                public List<String> getNodes() {
                    return List.of("127.0.0.1:" + port);
                }

                @Override
                public SslBundle getSslBundle() {
                    return bundles.getBundle("ratchet");
                }
            };
        }
    }
}
