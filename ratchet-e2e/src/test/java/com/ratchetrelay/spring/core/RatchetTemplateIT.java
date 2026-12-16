package com.ratchetrelay.spring.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ratchetrelay.client.RatchetClient;
import com.ratchetrelay.client.admin.AclAction;
import com.ratchetrelay.client.admin.AclChange;
import com.ratchetrelay.client.admin.TopicOptions;
import com.ratchetrelay.client.exception.ServerException;
import com.ratchetrelay.client.messaging.Batch;
import com.ratchetrelay.client.messaging.IncomingMessage;
import com.ratchetrelay.client.messaging.MessageId;
import com.ratchetrelay.client.messaging.Subscription;
import com.ratchetrelay.e2e.RequiresRrd;
import com.ratchetrelay.test.LocalRrd;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The template and transactions against a real {@code rrd}; the client grants itself publish and consume
 * on tpl-*. Each test ends with a committed marker, so "nothing else arrived" is read without waiting on
 * a timeout.
 */
@RequiresRrd
class RatchetTemplateIT {

    private static final AtomicInteger TOPICS = new AtomicInteger();

    private static LocalRrd rrd;
    private static RatchetClient client;
    private static DefaultRatchetSessionFactory factory;
    private static RatchetTemplate template;

    @BeforeAll
    static void start() throws Exception {
        rrd = LocalRrd.start();
        client =
                RatchetClient.builder().node(rrd.address().toString()).tls(rrd.clientTls()).build();
        client.admin()
                .acls()
                .change(
                        AclChange.from(client.admin().acls().list())
                                .grant(
                                        LocalRrd.CLIENT_ID,
                                        "tpl-*",
                                        AclAction.PUBLISH,
                                        AclAction.CONSUME));
        factory = new DefaultRatchetSessionFactory(client);
        template = new RatchetTemplate(factory);
    }

    @AfterAll
    static void stop() throws Exception {
        if (factory != null) {
            factory.destroy();
        }

        if (client != null) {
            client.close();
        }

        if (rrd != null) {
            rrd.close();
        }
    }

    private static String newTopic() {
        String topic = "tpl-" + TOPICS.incrementAndGet();
        client.admin().topics().create(topic, TopicOptions.defaults());
        return topic;
    }

    /** Commits the marker "end", then reads the topic up to it. */
    private static List<String> readToEnd(String topic) {
        template.executeInTransaction(ops -> {
            ops.send(topic, "end");
            return null;
        });
        List<String> values = new ArrayList<>();

        try (Subscription sub = client.subscribe(topic, "reader")) {
            long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();

            while (!values.contains("end")) {
                assertThat(System.nanoTime())
                        .as("the end marker of " + topic + " in time")
                        .isLessThan(deadline);
                Optional<Batch> batch = sub.poll(Duration.ofSeconds(1));

                if (batch.isPresent()) {
                    for (IncomingMessage delivery : batch.get().messages()) {
                        values.add(new String(delivery.value(), StandardCharsets.UTF_8));
                    }

                    batch.get().ack();
                }
            }
        }

        return values;
    }

    @Test
    void sendOutsideATransactionArrives() {
        String topic = newTopic();
        template.send(topic, "a");
        template.send(topic, Map.of("n", 1));
        List<String> values = new ArrayList<>();

        try (Subscription sub = client.subscribe(topic, "reader")) {
            long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();

            while (values.size() < 2 && System.nanoTime() < deadline) {
                sub.poll(Duration.ofSeconds(1))
                        .ifPresent(batch -> {
                            batch.messages()
                                    .forEach(d ->
                                            values.add(
                                                    new String(d.value(), StandardCharsets.UTF_8)));
                            batch.ack();
                        });
            }
        }

        assertThat(values).containsExactlyInAnyOrder("a", "{\"n\":1}");
    }

    @Test
    void executeInTransactionCommitsOrLeavesNothing() {
        String topic = newTopic();
        template.executeInTransaction(ops -> {
            ops.send(topic, "one");
            ops.send(topic, "two");
            return null;
        });
        assertThatThrownBy(() ->
                        template.executeInTransaction(ops -> {
                            ops.send(topic, "lost");
                            throw new IllegalStateException("boom");
                        }))
                .hasMessage("boom");
        assertThat(readToEnd(topic)).containsExactly("one", "two", "end");
        assertThat(factory.idleCount()).isEqualTo(1);
    }

    @Test
    void anIdAlreadySentIsDroppedSoARepeatIsHarmless() {
        String topic = newTopic();
        MessageId id = MessageId.fromParts(topic, "order-1");
        template.executeInTransaction(ops -> {
            ops.send(topic, id, "first");
            ops.send(topic, id, "same transaction");
            return null;
        });
        template.executeInTransaction(ops -> {
            ops.send(topic, id, "a repeat");
            return null;
        });
        assertThat(readToEnd(topic)).containsExactly("first", "end");
    }

    @Test
    void anUnknownTopicFailsTheTransaction() {
        String topic = newTopic();
        assertThatThrownBy(() ->
                        template.executeInTransaction(ops -> {
                            ops.send(topic, "staged");
                            ops.send("tpl-missing", "x");
                            return null;
                        }))
                .isInstanceOf(ServerException.class);
        assertThat(readToEnd(topic)).containsExactly("end");
    }

    @Test
    void transactionalMethodsCommitOrRollBackTheirSends() {
        String topic = newTopic();

        try (AnnotationConfigApplicationContext context =
                new AnnotationConfigApplicationContext(Transactions.class)) {
            Orders orders = context.getBean(Orders.class);
            orders.place(topic, "o1", "o2");
            assertThatThrownBy(() -> orders.placeAndFail(topic, "lost")).hasMessage("boom");
        }

        assertThat(readToEnd(topic)).containsExactly("o1", "o2", "end");
    }

    @Test
    void anotherManagersTransactionCommitsOrRollsBackTheSends() {
        String topic = newTopic();
        List<String> calls = new ArrayList<>();
        TransactionTemplate other =
                new TransactionTemplate(new RatchetTemplateTest.OtherTransactionManager(calls));
        other.executeWithoutResult(status -> template.send(topic, "kept"));
        assertThatThrownBy(() ->
                        other.executeWithoutResult(status -> {
                            template.send(topic, "lost");
                            throw new IllegalStateException("boom");
                        }))
                .hasMessage("boom");
        assertThat(calls).containsExactly("other commit", "other rollback");
        assertThat(readToEnd(topic)).containsExactly("kept", "end");
    }

    @Configuration
    @EnableTransactionManagement
    static class Transactions {

        @Bean
        RatchetTransactionManager transactionManager() {
            return new RatchetTransactionManager(factory);
        }

        @Bean
        Orders orders() {
            return new Orders();
        }
    }

    static class Orders {

        @Transactional
        public void place(String topic, String... values) {
            for (String value : values) {
                template.send(topic, value);
            }
        }

        @Transactional
        public void placeAndFail(String topic, String value) {
            template.send(topic, value);
            throw new IllegalStateException("boom");
        }
    }
}
