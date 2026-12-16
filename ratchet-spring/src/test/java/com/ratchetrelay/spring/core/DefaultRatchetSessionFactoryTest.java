package com.ratchetrelay.spring.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ratchetrelay.client.messaging.MessageId;
import com.ratchetrelay.client.messaging.OutgoingMessage;
import com.ratchetrelay.client.messaging.Session;
import org.junit.jupiter.api.Test;

class DefaultRatchetSessionFactoryTest {

    private final FakeClient fake = new FakeClient();
    private final DefaultRatchetSessionFactory factory =
            new DefaultRatchetSessionFactory(fake.client());

    @Test
    void aClosedSessionIsKeptForTheNextCaller() {
        Session first = factory.createSession();
        first.close();
        assertThat(factory.idleCount()).isEqualTo(1);
        Session second = factory.createSession();
        assertThat(fake.sessionsOpened).hasValue(1);
        assertThat(factory.idleCount()).isZero();
        second.close();
        assertThat(fake.calls).doesNotContain("close");
    }

    @Test
    void closingRollsBackAnOpenTransaction() {
        Session session = factory.createSession();
        session.begin();
        session.publish("orders", OutgoingMessage.of(MessageId.random(), new byte[0]));
        session.close();
        assertThat(fake.calls).endsWith("rollback");
        Session again = factory.createSession();
        assertThat(again.isInTransaction()).isFalse();
        again.begin();
    }

    @Test
    void aClosedSessionRefusesCallsAndClosesOnce() {
        Session session = factory.createSession();
        session.close();
        session.close();
        assertThat(factory.idleCount()).isEqualTo(1);
        assertThat(session.isInTransaction()).isFalse();
        assertThatThrownBy(session::begin)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("closed");
    }

    @Test
    void sessionsAboveTheIdleLimitAreClosed() {
        factory.setMaxIdleSessions(1);
        Session a = factory.createSession();
        Session b = factory.createSession();
        a.close();
        b.close();
        assertThat(factory.idleCount()).isEqualTo(1);
        assertThat(fake.calls).containsExactly("close");
        factory.setMaxIdleSessions(0);
        factory.createSession().close();
        assertThat(factory.idleCount()).isZero();
        assertThatThrownBy(() -> factory.setMaxIdleSessions(-1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void destroyClosesTheIdleSessionsAndLaterOnes() {
        Session held = factory.createSession();
        factory.createSession().close();
        factory.destroy();
        assertThat(fake.calls).containsExactly("close");
        held.close();
        assertThat(fake.calls).containsExactly("close", "close");
        assertThatThrownBy(factory::createSession)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("destroyed");
    }
}
