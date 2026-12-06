package com.ratchetrelay.spring.boot.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ratchetrelay.client.RatchetClient;
import com.ratchetrelay.client.exception.ConnectionException;
import com.ratchetrelay.client.exception.TlsException;
import com.ratchetrelay.spring.core.FakeClient;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class LazyRatchetClientTest {

    @Test
    void connectsAtStartWhenTheServerAnswers() {
        FakeClient fake = new FakeClient();
        LazyRatchetClient client = new LazyRatchetClient(fake::client, "a:1");
        client.connectAtStart(false);
        assertThat(client.isConnected()).isTrue();
        client.admin().topics().get("orders");
        assertThat(fake.calls).containsExactly("get orders");
    }

    @Test
    void startsWithoutTheServerThenTriesAgainAtMostOnceASecond() throws InterruptedException {
        AtomicInteger tries = new AtomicInteger();
        FakeClient fake = new FakeClient();
        ConnectionException down = new ConnectionException("refused");
        LazyRatchetClient client =
                new LazyRatchetClient(
                        () -> {
                            if (tries.incrementAndGet() < 3) {
                                throw down;
                            }

                            return fake.client();
                        },
                        "a:1");

        client.connectAtStart(false);
        assertThat(client.isConnected()).isFalse();
        assertThat(tries).hasValue(1);

        // Within the second: the last failure, without a try.
        assertThatThrownBy(client::admin)
                .isInstanceOf(ConnectionException.class)
                .hasMessageContaining("the last try failed: refused")
                .hasCause(down);
        assertThat(tries).hasValue(1);

        Thread.sleep(1100);
        assertThatThrownBy(client::admin).isSameAs(down);
        assertThat(tries).hasValue(2);

        Thread.sleep(1100);
        client.admin().topics().get("orders");
        assertThat(client.isConnected()).isTrue();
        assertThat(tries).hasValue(3);
        client.admin();
        assertThat(tries).hasValue(3);
    }

    @Test
    void aTlsFailureDoesNotStopTheStartEither() {
        LazyRatchetClient client =
                new LazyRatchetClient(
                        () -> {
                            throw new TlsException("refused the client certificate");
                        },
                        "a:1");
        client.connectAtStart(false);
        assertThat(client.isConnected()).isFalse();
    }

    @Test
    void failFastThrowsTheConnectFailure() {
        ConnectionException down = new ConnectionException("refused");
        LazyRatchetClient client =
                new LazyRatchetClient(
                        () -> {
                            throw down;
                        },
                        "a:1");
        assertThatThrownBy(() -> client.connectAtStart(true)).isSameAs(down);
    }

    @Test
    void anyOtherFailureStopsTheStart() {
        LazyRatchetClient client =
                new LazyRatchetClient(
                        () -> {
                            throw new IllegalArgumentException("bad");
                        },
                        "a:1");
        assertThatThrownBy(() -> client.connectAtStart(false))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void closeClosesTheConnectedClientAndEndsTheTries() {
        AtomicInteger closes = new AtomicInteger();
        FakeClient fake = new FakeClient();
        RatchetClient counting =
                (RatchetClient)
                        java.lang.reflect.Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {RatchetClient.class},
                                (self, method, args) -> {
                                    if (method.getName().equals("close")) {
                                        closes.incrementAndGet();
                                        return null;
                                    }

                                    return method.invoke(fake.client(), args);
                                });
        LazyRatchetClient client = new LazyRatchetClient(() -> counting, "a:1");
        client.connectAtStart(false);
        client.close();
        assertThat(closes).hasValue(1);

        LazyRatchetClient never =
                new LazyRatchetClient(
                        () -> {
                            throw new ConnectionException("down");
                        },
                        "a:1");
        never.close();
        assertThatThrownBy(never::admin)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("closed");
    }
}
