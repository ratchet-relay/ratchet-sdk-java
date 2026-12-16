package com.ratchetrelay.spring.listener;

import static org.assertj.core.api.Assertions.assertThat;

import com.ratchetrelay.client.exception.ConnectionException;
import com.ratchetrelay.client.messaging.IncomingMessage;
import com.ratchetrelay.spring.core.FakeClient;
import com.ratchetrelay.spring.core.FakeSubscription;
import java.util.List;
import org.junit.jupiter.api.Test;

class DeadLetterPublishingRecovererTest {

    private final FakeClient fake = new FakeClient();
    private final DefaultRatchetListenerContainer container =
            new DefaultRatchetListenerContainer(
                    fake.client(), "orders", "billing", new ContainerProperties());
    private final IncomingMessage a = FakeSubscription.delivery(1, "a");
    private final IncomingMessage b = FakeSubscription.delivery(2, "b");
    private final ListenerFailure failure =
            new ListenerFailure(new IllegalStateException("x"), List.of(a, b), 3, true, container);

    @Test
    void publishesEachValueWithItsIdInATransactionToTheDltTopic() {
        assertThat(new DeadLetterPublishingRecoverer(fake.client()).recover(failure))
                .isEqualTo(ErrorDecision.SKIP);
        assertThat(fake.calls)
                .containsExactly(
                        "begin",
                        "publish orders.dlt " + a.messageId(),
                        "publish orders.dlt " + b.messageId(),
                        "commit");
    }

    @Test
    void publishesToTheChosenTopic() {
        new DeadLetterPublishingRecoverer(
                        fake.client(), f -> "dead-" + f.container().getSubscription())
                .recover(failure);
        assertThat(fake.calls).contains("publish dead-billing " + a.messageId());
    }

    @Test
    void stopsWhenThePublishFailsAndOpensANewSessionNextTime() {
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(fake.client());
        fake.commitFailure = new ConnectionException("no reply");
        assertThat(recoverer.recover(failure)).isEqualTo(ErrorDecision.STOP);
        assertThat(fake.calls).endsWith("commit", "close");
        fake.commitFailure = null;
        assertThat(recoverer.recover(failure)).isEqualTo(ErrorDecision.SKIP);
    }
}
