package com.ratchetrelay.spring.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ratchetrelay.client.exception.ConnectionException;
import com.ratchetrelay.client.exception.ErrorCode;
import com.ratchetrelay.client.exception.ServerException;
import com.ratchetrelay.client.exception.TransactionLostException;
import com.ratchetrelay.client.messaging.MessageId;
import com.ratchetrelay.client.messaging.PublishResult;
import com.ratchetrelay.spring.support.micrometer.DefaultRatchetTemplateObservationConvention;
import com.ratchetrelay.spring.support.micrometer.RatchetSenderContext;
import io.micrometer.common.KeyValues;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.InvalidIsolationLevelException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

class RatchetTemplateTest {

    private final FakeClient fake = new FakeClient();
    private final DefaultRatchetSessionFactory factory =
            new DefaultRatchetSessionFactory(fake.client());
    private final RatchetTemplate template = new RatchetTemplate(factory);
    private final RatchetTransactionManager transactionManager =
            new RatchetTransactionManager(factory);

    @AfterEach
    void nothingLeftBound() {
        assertThat(TransactionSynchronizationManager.getResourceMap()).isEmpty();
        assertThat(TransactionSynchronizationManager.isSynchronizationActive()).isFalse();
    }

    private static String text(byte[] value) {
        return new String(value, StandardCharsets.UTF_8);
    }

    @Test
    void outsideATransactionSendIsTheClientsFireAndForget() {
        MessageId id = MessageId.random();
        byte[] raw = {1, 2, 3};
        template.send("orders", id, raw);
        template.send("orders", "text");
        template.send("orders", Map.of("n", 1));
        assertThat(fake.calls.get(0)).isEqualTo("send orders " + id);
        assertThat(fake.calls).hasSize(3).allMatch(call -> call.startsWith("send orders "));
        assertThat(fake.values.get(0)).isSameAs(raw);
        assertThat(text(fake.values.get(1))).isEqualTo("text");
        assertThat(text(fake.values.get(2))).isEqualTo("{\"n\":1}");
        assertThat(fake.sessionsOpened).hasValue(0);
        assertThat(template.inTransaction()).isFalse();
    }

    @Test
    void sendDefaultNeedsADefaultTopic() {
        assertThatThrownBy(() -> template.sendDefault("x"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ratchet.template.default-topic");
        template.setDefaultTopic("orders");
        MessageId id = MessageId.random();
        template.sendDefault(id, "x");
        template.sendDefault("y");
        assertThat(fake.calls.get(0)).isEqualTo("send orders " + id);
        assertThat(fake.calls).hasSize(2);
        assertThatThrownBy(() -> template.send("orders", null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void executeInTransactionCommitsAndReusesTheSession() {
        MessageId a = MessageId.random();
        String result =
                template.executeInTransaction(ops -> {
                    assertThat(ops.inTransaction()).isTrue();
                    ops.send("orders", a, "one");
                    template.send("orders", "two");
                    return "done";
                });
        assertThat(result).isEqualTo("done");
        assertThat(fake.calls.get(0)).isEqualTo("begin");
        assertThat(fake.calls.get(1)).isEqualTo("publish orders " + a);
        assertThat(fake.calls.get(3)).isEqualTo("commit");
        template.executeInTransaction(ops -> null);
        assertThat(fake.sessionsOpened).hasValue(1);
        assertThat(template.inTransaction()).isFalse();
    }

    @Test
    void executeInTransactionRollsBackWhenTheCallbackThrows() {
        IllegalStateException failure = new IllegalStateException("boom");
        assertThatThrownBy(() ->
                        template.executeInTransaction(ops -> {
                            ops.send("orders", "one");
                            throw failure;
                        }))
                .isSameAs(failure);
        assertThat(fake.calls).endsWith("rollback").doesNotContain("commit");
        assertThat(factory.idleCount()).isEqualTo(1);
    }

    @Test
    void aFailedCommitReachesTheCallerAsTheSdkThrewIt() {
        TransactionLostException lost = new TransactionLostException("gone");
        fake.commitFailure = lost;
        assertThatThrownBy(() ->
                        template.executeInTransaction(ops -> {
                            ops.send("orders", "one");
                            return null;
                        }))
                .isSameAs(lost);
        assertThat(fake.calls).endsWith("commit");
        assertThat(factory.idleCount()).isEqualTo(1);
    }

    @Test
    void executeInTransactionCannotBeNested() {
        assertThatThrownBy(() ->
                        template.executeInTransaction(
                                ops -> ops.executeInTransaction(inner -> null)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("nested");
        assertThat(fake.calls).containsExactly("begin", "rollback");
    }

    @Test
    void aDuplicateInATransactionIsNotAnError() {
        fake.publishResult = PublishResult.DUPLICATE;
        template.executeInTransaction(ops -> {
            ops.send("orders", "one");
            return null;
        });
        assertThat(fake.calls).endsWith("commit");
    }

    @Test
    void theTransactionManagerBindsASessionTheTemplateJoins() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> {
            assertThat(template.inTransaction()).isTrue();
            template.send("orders", "one");
            template.send("orders", "two");
        });
        assertThat(fake.calls).hasSize(4);
        assertThat(fake.calls.get(0)).isEqualTo("begin");
        assertThat(fake.calls.get(3)).isEqualTo("commit");
        tx.executeWithoutResult(status -> template.send("orders", "three"));
        assertThat(fake.sessionsOpened).hasValue(1);
    }

    @Test
    void theTransactionManagerRollsBackOnAnExceptionOrRollbackOnly() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        assertThatThrownBy(() ->
                        tx.executeWithoutResult(status -> {
                            template.send("orders", "one");
                            throw new IllegalStateException("boom");
                        }))
                .isInstanceOf(IllegalStateException.class);
        assertThat(fake.calls).endsWith("rollback").doesNotContain("commit");
        fake.calls.clear();
        tx.executeWithoutResult(status -> {
            template.send("orders", "one");
            status.setRollbackOnly();
        });
        assertThat(fake.calls).endsWith("rollback").doesNotContain("commit");
    }

    @Test
    void theTransactionManagerPassesSdkExceptionsThrough() {
        ServerException busy = new ServerException(ErrorCode.BUSY, 6, "busy");
        fake.commitFailure = busy;
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> template.send("orders", "one")))
                .isSameAs(busy);
        fake.commitFailure = null;
        ConnectionException down = new ConnectionException("down");
        fake.publishFailure = down;
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> template.send("orders", "one")))
                .isSameAs(down);
    }

    @Test
    void requiresNewRunsASecondSession() {
        TransactionTemplate outer = new TransactionTemplate(transactionManager);
        TransactionTemplate inner = new TransactionTemplate(transactionManager);
        inner.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        outer.executeWithoutResult(status -> {
            template.send("orders", "outer");
            inner.executeWithoutResult(s -> template.send("orders", "inner"));
            template.send("orders", "outer-again");
        });
        assertThat(fake.sessionsOpened).hasValue(2);
        assertThat(fake.calls.stream().filter("commit"::equals).count()).isEqualTo(2);
        assertThat(fake.calls).hasSize(7);
        assertThat(fake.calls.get(2)).isEqualTo("begin");
        assertThat(fake.calls.get(4)).isEqualTo("commit");
        assertThat(fake.calls.get(6)).isEqualTo("commit");
    }

    @Test
    void onlyTheDefaultIsolationLevel() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_SERIALIZABLE);
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {}))
                .isInstanceOf(InvalidIsolationLevelException.class);
        assertThat(fake.sessionsOpened).hasValue(0);
    }

    @Test
    void inAnotherManagersTransactionTheSessionCommitsAfterIt() {
        OtherTransactionManager other = new OtherTransactionManager(fake.calls);
        new TransactionTemplate(other)
                .executeWithoutResult(status -> {
                    assertThat(template.inTransaction()).isTrue();
                    template.send("orders", "one");
                    template.send("orders", "two");
                });
        assertThat(fake.calls).hasSize(5);
        assertThat(fake.calls.get(0)).isEqualTo("begin");
        assertThat(fake.calls.subList(3, 5)).containsExactly("other commit", "commit");
        assertThat(factory.idleCount()).isEqualTo(1);
    }

    @Test
    void inAnotherManagersTransactionTheSessionRollsBackWithIt() {
        OtherTransactionManager other = new OtherTransactionManager(fake.calls);
        assertThatThrownBy(() ->
                        new TransactionTemplate(other)
                                .executeWithoutResult(status -> {
                                    template.send("orders", "one");
                                    throw new IllegalStateException("boom");
                                }))
                .isInstanceOf(IllegalStateException.class);
        assertThat(fake.calls).endsWith("other rollback", "rollback").doesNotContain("commit");
    }

    @Test
    void aRatchetCommitFailureAfterTheOtherCommitReachesTheCaller() {
        ServerException busy = new ServerException(ErrorCode.BUSY, 6, "busy");
        fake.commitFailure = busy;
        OtherTransactionManager other = new OtherTransactionManager(fake.calls);
        assertThatThrownBy(() ->
                        new TransactionTemplate(other)
                                .executeWithoutResult(status -> template.send("orders", "one")))
                .isSameAs(busy);
        assertThat(fake.calls).endsWith("other commit", "commit");
        assertThat(factory.idleCount()).isEqualTo(1);
    }

    @Test
    void withoutAnActualTransactionSendIsFireAndForget() {
        OtherTransactionManager other = new OtherTransactionManager(fake.calls);
        TransactionTemplate supports = new TransactionTemplate(other);
        supports.setPropagationBehavior(TransactionDefinition.PROPAGATION_SUPPORTS);
        supports.executeWithoutResult(status -> template.send("orders", "one"));
        assertThat(fake.calls).hasSize(1).allMatch(call -> call.startsWith("send "));
    }

    @Test
    void executeInTransactionInsideASpringTransactionCommitsOnItsOwn() {
        new TransactionTemplate(transactionManager)
                .executeWithoutResult(status -> {
                    template.send("orders", "bound");
                    template.executeInTransaction(ops -> {
                        ops.send("orders", "local");
                        return null;
                    });
                    assertThat(fake.calls.stream().filter("commit"::equals).count()).isEqualTo(1);
                });
        assertThat(fake.sessionsOpened).hasValue(2);
        assertThat(fake.calls.stream().filter("commit"::equals).count()).isEqualTo(2);
        assertThat(List.copyOf(fake.calls)).last().isEqualTo("commit");
    }

    @Test
    void observesEachSendWhenOnAndARegistryIsSet() {
        RecordingObservations observations = new RecordingObservations();
        template.send("orders", "not observed: off and no registry");
        template.setObservationEnabled(true);
        template.send("orders", "not observed: no registry");
        template.setObservationRegistry(observations.registry);
        MessageId id = MessageId.random();
        template.send("orders", id, "observed");
        assertThat(fake.calls).hasSize(3);
        assertThat(observations.stopped).singleElement().isInstanceOf(RatchetSenderContext.class);
        RatchetSenderContext context = (RatchetSenderContext) observations.stopped.get(0);
        assertThat(context.getName()).isEqualTo("ratchet.template");
        assertThat(context.getContextualName()).isEqualTo("publish orders");
        assertThat(context.getTopic()).isEqualTo("orders");
        assertThat(context.getMessageId()).isEqualTo(id);
        assertThat(context.getError()).isNull();
        assertThat(RecordingObservations.low(context))
                .containsExactly(
                        Map.entry("messaging.destination.name", "orders"),
                        Map.entry("messaging.operation", "publish"),
                        Map.entry("messaging.system", "ratchet"));
        assertThat(RecordingObservations.high(context))
                .containsExactly(Map.entry("messaging.message.id", id.toString()));
        template.setObservationEnabled(false);
        template.send("orders", "not observed: off");
        assertThat(observations.stopped).hasSize(1);
    }

    @Test
    void aFailedSendIsTheObservationsErrorAndACommitIsNotObserved() {
        RecordingObservations observations = new RecordingObservations();
        template.setObservationEnabled(true);
        template.setObservationRegistry(observations.registry);
        template.executeInTransaction(t -> {
            t.send("orders", "staged");
            assertThat(observations.stopped).hasSize(1);
            return null;
        });
        assertThat(fake.calls).contains("commit");
        assertThat(observations.stopped).hasSize(1);
        IllegalStateException failure = new IllegalStateException("publish failed");
        fake.publishFailure = failure;
        assertThatThrownBy(() ->
                        template.executeInTransaction(t -> {
                            t.send("orders", "refused");
                            return null;
                        }))
                .isSameAs(failure);
        assertThat(observations.stopped).hasSize(2);
        assertThat(observations.stopped.get(1).getError()).isSameAs(failure);
    }

    @Test
    void anApplicationConventionNamesTheObservation() {
        RecordingObservations observations = new RecordingObservations();
        template.setObservationEnabled(true);
        template.setObservationRegistry(observations.registry);
        template.setObservationConvention(
                new DefaultRatchetTemplateObservationConvention() {
                    @Override
                    public KeyValues getLowCardinalityKeyValues(RatchetSenderContext context) {
                        return super.getLowCardinalityKeyValues(context).and("team", "billing");
                    }
                });
        template.send("orders", "x");
        assertThat(observations.stopped).singleElement();
        assertThat(observations.stopped.get(0).getName()).isEqualTo("ratchet.template");
        assertThat(RecordingObservations.low(observations.stopped.get(0)))
                .containsEntry("team", "billing")
                .containsEntry("messaging.system", "ratchet");
    }

    /** A manager of another resource (as JDBC): it records its commit and rollback in the calls. */
    static final class OtherTransactionManager extends AbstractPlatformTransactionManager {

        private static final long serialVersionUID = 1L;

        private final transient List<String> calls;

        OtherTransactionManager(List<String> calls) {
            this.calls = calls;
        }

        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {}

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
            calls.add("other commit");
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
            calls.add("other rollback");
        }
    }
}
