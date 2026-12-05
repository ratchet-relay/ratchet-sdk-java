package com.ratchetrelay.spring.boot.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;

import com.ratchetrelay.client.LocalRrd;
import com.ratchetrelay.client.RatchetClient;
import com.ratchetrelay.client.admin.AclAction;
import com.ratchetrelay.client.admin.AclChange;
import com.ratchetrelay.client.messaging.Message;
import com.ratchetrelay.client.messaging.MessageId;
import com.ratchetrelay.client.messaging.Session;
import com.ratchetrelay.spring.annotation.RatchetListener;
import com.ratchetrelay.spring.boot.autoconfigure.health.RatchetHealthContributorAutoConfiguration;
import com.ratchetrelay.spring.boot.autoconfigure.health.RatchetHealthIndicator;
import com.ratchetrelay.spring.boot.autoconfigure.health.RatchetListenersHealthIndicator;
import com.ratchetrelay.spring.config.RatchetListenerEndpointRegistry;
import com.ratchetrelay.spring.core.RatchetAdmin;
import com.ratchetrelay.spring.core.RatchetTopic;
import com.ratchetrelay.spring.core.Wait;
import com.ratchetrelay.spring.listener.RatchetListenerContainer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.ssl.SslAutoConfiguration;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class RatchetAutoConfigurationIT {

    private LocalRrd rrd;
    private ApplicationContextRunner runner;

    @BeforeEach
    void start() throws Exception {
        rrd = LocalRrd.start();
        try (RatchetClient admin = RatchetClient.builder().node(rrd.address().toString()).tls(rrd.clientTls()).build()) {
            admin.admin().acls().change(AclChange.from(admin.admin().acls().list())
                .grant(LocalRrd.CLIENT_ID, "boot-*", AclAction.PUBLISH, AclAction.CONSUME));
        }
        runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(SslAutoConfiguration.class, RatchetAutoConfiguration.class,
                RatchetHealthContributorAutoConfiguration.class))
            .withPropertyValues(
                "spring.ssl.bundle.pem.ratchet.keystore.certificate=file:" + rrd.file("client/client.crt"),
                "spring.ssl.bundle.pem.ratchet.keystore.private-key=file:" + rrd.file("client/client.key"),
                "spring.ssl.bundle.pem.ratchet.truststore.certificate=file:" + rrd.file("client/server-ca.crt"),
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
        runner.withBean(RatchetTopic.class, () -> RatchetTopic.of("boot-orders")).run(context -> {
            assertThat(context).hasNotFailed();
            RatchetClient client = context.getBean(RatchetClient.class);
            assertThat(((LazyRatchetClient) client).isConnected()).isTrue();
            assertThat(client.cluster().listNodes()).hasSize(1);
            assertThat(context.getBean(RatchetAdmin.class).describeTopics("boot-orders")).containsKey("boot-orders");

            Health health = context.getBean(RatchetHealthIndicator.class).health();
            assertThat(health.getStatus()).isEqualTo(Status.UP);
            assertThat(health.getDetails()).containsEntry("worstState", "OK");
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> nodes = (List<Map<String, Object>>) health.getDetails().get("nodes");
            assertThat(nodes).singleElement().satisfies(node -> {
                assertThat(node).containsEntry("address", rrd.address().toString()).containsEntry("state", "OK")
                    .containsEntry("voting", true);
            });
        });
    }

    @Test
    void startsWhileTheServerIsDownAndConnectsWhenItIsBack() throws Exception {
        rrd.stop();
        runner.withPropertyValues("ratchet.admin.fail-fast=false", "ratchet.connect-timeout=1s").run(context -> {
            assertThat(context).hasNotFailed();
            RatchetClient client = context.getBean(RatchetClient.class);
            assertThat(((LazyRatchetClient) client).isConnected()).isFalse();
            assertThat(context.getBean(RatchetHealthIndicator.class).health().getStatus()).isEqualTo(Status.DOWN);

            rrd.restart();
            Thread.sleep(1100);
            assertThat(client.cluster().listNodes()).hasSize(1);
            assertThat(((LazyRatchetClient) client).isConnected()).isTrue();
            assertThat(context.getBean(RatchetHealthIndicator.class).health().getStatus()).isEqualTo(Status.UP);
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
                    session.publish("boot-events", Message.of(MessageId.random(),
                        "{\"id\":\"o-1\"}".getBytes(StandardCharsets.UTF_8)));
                    session.commit();
                }
                Listener listener = context.getBean(Listener.class);
                Wait.until(() -> listener.seen.contains("o-1"), "the order");
                RatchetListenersHealthIndicator health = context.getBean(RatchetListenersHealthIndicator.class);
                assertThat(health.health().getStatus()).isEqualTo(Status.UP);

                client.admin().topics().drop("boot-events");
                RatchetListenerContainer container = context.getBean(RatchetListenerEndpointRegistry.class)
                    .getListenerContainer("boot-events/app").orElseThrow();
                Wait.until(() -> !container.isRunning(), "the subscription ends");
                Health down = health.health();
                assertThat(down.getStatus()).isEqualTo(Status.DOWN);
                @SuppressWarnings("unchecked")
                Map<String, Map<String, Object>> stopped = (Map<String, Map<String, Object>>) down.getDetails().get("stopped");
                assertThat(stopped.get("boot-events/app")).containsEntry("reason", "SUBSCRIPTION_ENDED");
            });
    }
}
