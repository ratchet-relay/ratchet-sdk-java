package com.ratchetrelay.spring.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ratchetrelay.client.admin.TopicOptions;
import com.ratchetrelay.client.exception.ConnectionException;
import com.ratchetrelay.client.exception.ErrorCode;
import com.ratchetrelay.client.exception.ServerException;
import java.util.Optional;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

class RatchetAdminTest {

    private final FakeClient fake = new FakeClient();

    private AnnotationConfigApplicationContext start(
            Consumer<RatchetAdmin> setup, RatchetTopic... topics) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        int i = 0;

        for (RatchetTopic topic : topics) {
            context.registerBean("topic" + i++, RatchetTopic.class, () -> topic);
        }

        context.registerBean(
                RatchetAdmin.class,
                () -> {
                    RatchetAdmin admin = new RatchetAdmin(fake.client());
                    setup.accept(admin);
                    return admin;
                });
        context.refresh();
        return context;
    }

    @Test
    void createsTheMissingTopicsAtStart() {
        TopicOptions options = TopicOptions.builder().partitions(4).build();
        TopicOptions[] seen = new TopicOptions[1];
        fake.create =
                (name, o) -> {
                    seen[0] = o;
                    return null;
                };
        start(a -> {}, RatchetTopic.of("orders", options)).close();
        assertThat(fake.calls).containsExactly("get orders", "create orders");
        assertThat(seen[0]).isSameAs(options);
    }

    @Test
    void autoCreateOffLeavesTopicsAloneUntilInitialize() {
        RatchetAdmin admin;

        try (AnnotationConfigApplicationContext context =
                start(a -> a.setAutoCreate(false), RatchetTopic.of("orders"))) {
            assertThat(fake.calls).isEmpty();
            admin = context.getBean(RatchetAdmin.class);
            assertThat(admin.initialize()).isTrue();
            assertThat(fake.calls).containsExactly("get orders", "create orders");
        }
    }

    @Test
    void noTopicBeansAsksNothing() {
        try (AnnotationConfigApplicationContext context = start(a -> {})) {
            assertThat(fake.calls).isEmpty();
            assertThat(context.getBean(RatchetAdmin.class).initialize()).isTrue();
        }
    }

    @Test
    void aTopicAnotherInstanceCreatedIsNoFailure() {
        fake.create =
                (name, o) -> {
                    throw new ServerException(ErrorCode.TOPIC_EXISTS, 0, "exists");
                };

        try (AnnotationConfigApplicationContext context =
                start(a -> a.setFailFast(true), RatchetTopic.of("orders"))) {
            // read again after the race; the fake still finds none, which is no failure either
            assertThat(fake.calls).containsExactly("get orders", "create orders", "get orders");
            assertThat(context.getBean(RatchetAdmin.class).initialize()).isTrue();
        }
    }

    @Test
    void aFailureIsLoggedAndTheOtherTopicsAreStillTried() {
        fake.get =
                name -> {
                    if (name.equals("orders")) {
                        throw new ConnectionException("down");
                    }

                    return Optional.empty();
                };

        try (AnnotationConfigApplicationContext context =
                start(a -> {}, RatchetTopic.of("orders"), RatchetTopic.of("billing"))) {
            assertThat(fake.calls).containsExactly("get orders", "get billing", "create billing");
            assertThat(context.getBean(RatchetAdmin.class).initialize()).isFalse();
        }
    }

    @Test
    void failFastThrowsTheFirstFailure() {
        ServerException denied = new ServerException(ErrorCode.DENIED, 0, "denied");
        fake.create =
                (name, o) -> {
                    throw denied;
                };
        assertThatThrownBy(() ->
                        start(
                                a -> a.setFailFast(true),
                                RatchetTopic.of("orders"),
                                RatchetTopic.of("billing")))
                .isSameAs(denied);
        assertThat(fake.calls)
                .containsExactly("get orders", "create orders", "get billing", "create billing");
    }

    @Test
    void twoBeansOfOneTopicMustAgree() {
        start(a -> {}, RatchetTopic.of("orders"), RatchetTopic.of("orders")).close();
        assertThatThrownBy(() ->
                        start(
                                a -> {},
                                RatchetTopic.of("orders"),
                                RatchetTopic.of(
                                        "orders", TopicOptions.builder().partitions(2).build())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("two RatchetTopic beans declare the topic orders");
    }

    @Test
    void describeTopicsLeavesMissingTopicsOut() {
        RatchetAdmin admin = new RatchetAdmin(fake.client());
        assertThat(admin.describeTopics("orders", "billing")).isEmpty();
        assertThat(fake.calls).containsExactly("get orders", "get billing");
    }

    @Test
    void withoutAContextThereIsNothingToCreate() {
        assertThat(new RatchetAdmin(fake.client()).initialize()).isTrue();
        assertThat(fake.calls).isEmpty();
        assertThatThrownBy(() -> new RatchetAdmin(null)).isInstanceOf(NullPointerException.class);
    }
}
