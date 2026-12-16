package com.ratchetrelay.spring.boot.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ratchetrelay.client.RatchetClient;
import com.ratchetrelay.client.admin.AclAction;
import com.ratchetrelay.client.admin.AclChange;
import com.ratchetrelay.client.admin.TopicOptions;
import com.ratchetrelay.client.messaging.MessageId;
import com.ratchetrelay.client.messaging.OutgoingMessage;
import com.ratchetrelay.client.messaging.Session;
import com.ratchetrelay.e2e.RequiresRrd;
import com.ratchetrelay.spring.annotation.RatchetListener;
import com.ratchetrelay.spring.boot.autoconfigure.health.RatchetHealthContributorAutoConfiguration;
import com.ratchetrelay.spring.boot.autoconfigure.health.RatchetHealthIndicator;
import com.ratchetrelay.spring.boot.autoconfigure.health.RatchetListenersHealthIndicator;
import com.ratchetrelay.spring.config.RatchetListenerEndpointRegistry;
import com.ratchetrelay.spring.core.RatchetAdmin;
import com.ratchetrelay.spring.core.RatchetOperations;
import com.ratchetrelay.spring.core.RatchetSessionFactory;
import com.ratchetrelay.spring.core.RatchetTopic;
import com.ratchetrelay.spring.core.RatchetTransactionManager;
import com.ratchetrelay.spring.core.Wait;
import com.ratchetrelay.spring.listener.RatchetListenerContainer;
import com.ratchetrelay.test.LocalRrd;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.ssl.SslAutoConfiguration;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.support.TransactionTemplate;

@RequiresRrd
class RatchetAutoConfigurationIT {

    private LocalRrd rrd;
    private ApplicationContextRunner runner;

    @BeforeEach
    void start() throws Exception {
        rrd = LocalRrd.start();

        try (RatchetClient admin =
                RatchetClient.builder()
                        .node(rrd.address().toString())
                        .tls(rrd.clientTls())
                        .build()) {
            admin.admin()
                    .acls()
                    .change(
                            AclChange.from(admin.admin().acls().list())
                                    .grant(
                                            LocalRrd.CLIENT_ID,
                                            "boot-*",
                                            AclAction.PUBLISH,
                                            AclAction.CONSUME));
        }

        runner =
                new ApplicationContextRunner()
                        .withConfiguration(
                                AutoConfigurations.of(
                                        SslAutoConfiguration.class,
                                        RatchetAutoConfiguration.class,
                                        RatchetHealthContributorAutoConfiguration.class))
                        .withPropertyValues(
                                "spring.ssl.bundle.pem.ratchet.keystore.certificate=file:"
                                        + rrd.file("client/client.crt"),
                                "spring.ssl.bundle.pem.ratchet.keystore.private-key=file:"
                                        + rrd.file("client/client.key"),
                                "spring.ssl.bundle.pem.ratchet.truststore.certificate=file:"
                                        + rrd.file("client/server-ca.crt"),
                                "ratchet.ssl.bundle=ratchet",
                                "ratchet.nodes=" + rrd.address(),
                                "ratchet.server-identity=spiffe://example.org/node/*",
                                "ratchet.admin.fail-fast=true");
    }

    @AfterEach
    void stop() throws Exception {
        if (rrd != null) {
            rrd.close();
        }
    }

    @Test
    void connectsWithTheSslBundleCreatesTopicsAndIsUp() {
        runner.withBean(RatchetTopic.class, () -> RatchetTopic.of("boot-orders"))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    RatchetClient client = context.getBean(RatchetClient.class);
                    assertThat(((LazyRatchetClient) client).isConnected()).isTrue();
                    assertThat(client.cluster().nodes().list()).hasSize(1);
                    assertThat(context.getBean(RatchetAdmin.class).describeTopics("boot-orders"))
                            .containsKey("boot-orders");

                    Health health = context.getBean(RatchetHealthIndicator.class).health();
                    assertThat(health.getStatus()).isEqualTo(Status.UP);
                    assertThat(health.getDetails()).containsEntry("worstState", "OK");
                    @SuppressWarnings("unchecked")
                    List<Map<String, Object>> nodes =
                            (List<Map<String, Object>>) health.getDetails().get("nodes");
                    assertThat(nodes)
                            .singleElement()
                            .satisfies(node -> {
                                assertThat(node)
                                        .containsEntry("address", rrd.address().toString())
                                        .containsEntry("state", "OK")
                                        .containsEntry("voting", true);
                            });
                });
    }

    @Test
    void startsWhileTheServerIsDownAndConnectsWhenItIsBack() throws Exception {
        rrd.stop();
        runner.withPropertyValues("ratchet.admin.fail-fast=false", "ratchet.connect-timeout=1s")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    RatchetClient client = context.getBean(RatchetClient.class);
                    assertThat(((LazyRatchetClient) client).isConnected()).isFalse();
                    assertThat(context.getBean(RatchetHealthIndicator.class).health().getStatus())
                            .isEqualTo(Status.DOWN);

                    rrd.restart();
                    Thread.sleep(1100);
                    assertThat(client.cluster().nodes().list()).hasSize(1);
                    assertThat(((LazyRatchetClient) client).isConnected()).isTrue();
                    assertThat(context.getBean(RatchetHealthIndicator.class).health().getStatus())
                            .isEqualTo(Status.UP);
                });
    }

    public static class Order {
        public String id;
    }

    static class Listener {
        final List<String> seen = Collections.synchronizedList(new ArrayList<>());

        @RatchetListener(topic = "boot-events", subscription = "app")
        void onOrder(Order order) {
            seen.add(order.id);
        }
    }

    static class Placed {
        final List<String> seen = Collections.synchronizedList(new ArrayList<>());

        @RatchetListener(topic = "boot-placed", subscription = "app")
        void onOrder(Order order) {
            seen.add(order.id);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class Transactions {
        @Bean
        RatchetTransactionManager transactionManager(RatchetSessionFactory sessionFactory) {
            return new RatchetTransactionManager(sessionFactory);
        }
    }

    private static Order order(String id) {
        Order order = new Order();
        order.id = id;
        return order;
    }

    @Test
    void theTemplateSendsJsonToTheDefaultTopicInTransactions() {
        runner.withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class))
                .withPropertyValues("ratchet.template.default-topic=boot-placed")
                .withBean(RatchetTopic.class, () -> RatchetTopic.of("boot-placed"))
                .withUserConfiguration(Transactions.class)
                .withBean(Placed.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    RatchetOperations template = context.getBean(RatchetOperations.class);
                    TransactionTemplate tx =
                            new TransactionTemplate(
                                    context.getBean(RatchetTransactionManager.class));
                    assertThatThrownBy(() ->
                                    tx.executeWithoutResult(status -> {
                                        template.sendDefault(order("o-lost"));
                                        throw new IllegalStateException("boom");
                                    }))
                            .hasMessage("boom");
                    tx.executeWithoutResult(status -> template.sendDefault(order("o-kept")));
                    template.executeInTransaction(ops -> {
                        ops.sendDefault(order("o-last"));
                        return null;
                    });
                    Placed placed = context.getBean(Placed.class);
                    Wait.until(() -> placed.seen.contains("o-last"), "the last order");
                    assertThat(placed.seen).containsExactly("o-kept", "o-last");
                });
    }

    @Test
    void aListenerReceivesJsonAndItsHealthShowsAnEndedSubscription() {
        runner.withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class))
                .withBean(RatchetTopic.class, () -> RatchetTopic.of("boot-events"))
                .withBean(Listener.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    RatchetClient client = context.getBean(RatchetClient.class);

                    try (Session session = client.openSession()) {
                        session.begin();
                        session.publish(
                                "boot-events",
                                OutgoingMessage.of(
                                        MessageId.random(),
                                        "{\"id\":\"o-1\"}".getBytes(StandardCharsets.UTF_8)));
                        session.commit();
                    }

                    Listener listener = context.getBean(Listener.class);
                    Wait.until(() -> listener.seen.contains("o-1"), "the order");
                    RatchetListenersHealthIndicator health =
                            context.getBean(RatchetListenersHealthIndicator.class);
                    assertThat(health.health().getStatus()).isEqualTo(Status.UP);

                    client.admin().topics().delete("boot-events");
                    RatchetListenerContainer container =
                            context.getBean(RatchetListenerEndpointRegistry.class)
                                    .getListenerContainer("boot-events/app")
                                    .orElseThrow();
                    Wait.until(() -> !container.isRunning(), "the subscription ends");
                    Health down = health.health();
                    assertThat(down.getStatus()).isEqualTo(Status.DOWN);
                    @SuppressWarnings("unchecked")
                    Map<String, Map<String, Object>> stopped =
                            (Map<String, Map<String, Object>>) down.getDetails().get("stopped");
                    assertThat(stopped.get("boot-events/app"))
                            .containsEntry("reason", "SUBSCRIPTION_ENDED");
                });
    }

    static class Starts {
        final List<String> property = Collections.synchronizedList(new ArrayList<>());
        final List<String> annotation = Collections.synchronizedList(new ArrayList<>());

        @RatchetListener(topic = "boot-starts", subscription = "property")
        void byProperty(String value) {
            property.add(value);
        }

        @RatchetListener(topic = "boot-starts", subscription = "annotation", start = "LATEST")
        void byAnnotation(String value) {
            annotation.add(value);
        }
    }

    private static void publish(RatchetClient client, String value) {
        try (Session session = client.openSession()) {
            session.begin();
            session.publish(
                    "boot-starts",
                    OutgoingMessage.of(MessageId.random(), value.getBytes(StandardCharsets.UTF_8)));
            session.commit();
        }
    }

    @Test
    void theAnnotationsStartGoesOverTheConsumerProperty() {
        try (RatchetClient admin =
                RatchetClient.builder()
                        .node(rrd.address().toString())
                        .tls(rrd.clientTls())
                        .build()) {
            admin.admin().topics().create("boot-starts", TopicOptions.defaults());
            publish(admin, "old");
        }

        runner.withPropertyValues("ratchet.consumer.start=earliest")
                .withBean(Starts.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    RatchetClient client = context.getBean(RatchetClient.class);
                    Starts starts = context.getBean(Starts.class);
                    long end = System.nanoTime() + Duration.ofSeconds(30).toNanos();

                    // Containers subscribe on their own threads: wait for the LATEST one.
                    for (int i = 0; starts.annotation.isEmpty(); i++) {
                        assertThat(System.nanoTime()).as("a delivery within 30 s").isLessThan(end);
                        publish(client, "new" + i);
                        long next = System.nanoTime() + Duration.ofMillis(500).toNanos();

                        while (starts.annotation.isEmpty() && System.nanoTime() < next) {
                            LockSupport.parkNanos(10_000_000L);
                        }
                    }

                    Wait.until(() -> starts.property.contains("old"), "the old message");
                    assertThat(starts.property.get(0)).isEqualTo("old");
                    assertThat(starts.annotation).doesNotContain("old");
                });
    }
}
