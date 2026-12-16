package com.ratchetrelay.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ratchetrelay.client.admin.AclAction;
import com.ratchetrelay.client.admin.AclChange;
import com.ratchetrelay.client.admin.TopicOptions;
import com.ratchetrelay.client.exception.ErrorCode;
import com.ratchetrelay.client.exception.ServerException;
import com.ratchetrelay.client.exception.TransactionLostException;
import com.ratchetrelay.client.messaging.MessageId;
import com.ratchetrelay.client.messaging.OutgoingMessage;
import com.ratchetrelay.client.messaging.PublishResult;
import com.ratchetrelay.client.messaging.Session;
import com.ratchetrelay.client.messaging.TransactionId;
import com.ratchetrelay.e2e.RequiresRrd;
import com.ratchetrelay.test.LocalRrd;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Slice 3 end to end: {@code send}, sessions and prepared transactions against a real {@code rrd}.
 * The client grants itself {@code publish} on {@code sdk-msg.*}; what arrived is read from
 * {@code TopicInfo.messageCount()}. The transaction timeout is short, so one test can outlive it.
 */
@RequiresRrd
@Timeout(60)
class MessagingIT {

    private static final long TXN_TIMEOUT_MS = 1500;

    private static LocalRrd rrd;
    private static RatchetClient client;

    @BeforeAll
    static void start() throws Exception {
        rrd =
                LocalRrd.start(
                        LocalRrd.settings(
                                "transactions", "txn_timeout_ms", Long.toString(TXN_TIMEOUT_MS)));
        client = connect();
        client.admin()
                .acls()
                .change(
                        AclChange.from(client.admin().acls().list())
                                .grant(
                                        LocalRrd.CLIENT_ID,
                                        "sdk-msg.*",
                                        AclAction.PUBLISH,
                                        AclAction.CONSUME));
    }

    @AfterAll
    static void stop() throws Exception {
        if (client != null) {
            client.close();
        }

        if (rrd != null) {
            rrd.close();
        }
    }

    private static RatchetClient connect() {
        return RatchetClient.builder().node(rrd.address().toString()).tls(rrd.clientTls()).build();
    }

    private static String topic(String name) {
        String t = "sdk-msg." + name;
        client.admin().topics().create(t, TopicOptions.defaults());
        return t;
    }

    private static long count(String topic) {
        return client.admin().topics().get(topic).get().messageCount();
    }

    private static OutgoingMessage message(String text) {
        return OutgoingMessage.of(MessageId.fromParts(text), text.getBytes(StandardCharsets.UTF_8));
    }

    /** Waits for a count that a publish with no reply will reach. */
    private static void awaitCount(String topic, long expected) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();

        while (count(topic) != expected) {
            assertTrue(
                    System.nanoTime() < deadline,
                    "the count of " + topic + " did not reach " + expected + ": " + count(topic));
            Thread.sleep(20);
        }
    }

    @Test
    void aCommitStoresTheMessagesAndDropsADuplicateId() {
        String t = topic("commit");

        try (Session session = client.openSession()) {
            session.begin();
            assertEquals(
                    Arrays.asList(
                            PublishResult.PUBLISHED,
                            PublishResult.PUBLISHED,
                            PublishResult.DUPLICATE),
                    session.publish(t, Arrays.asList(message("c1"), message("c2"), message("c1"))));
            assertEquals(0L, count(t), "nothing is visible before the commit");
            session.commit();
            assertFalse(session.isInTransaction());
        }

        assertEquals(2L, count(t));
    }

    @Test
    void aResentTransactionStoresNothingTwice() {
        String t = topic("resend");

        try (Session session = client.openSession()) {
            for (int round = 0; round < 2; round++) {
                session.begin();
                assertEquals(PublishResult.PUBLISHED, session.publish(t, message("r1")));
                session.commit();
            }

            session.begin();
            session.publish(t, Arrays.asList(message("r1"), message("r2")));
            session.commit();
        }

        assertEquals(2L, count(t), "r1 once, r2 once");
    }

    @Test
    void rollbackAndCloseStoreNothing() {
        String t = topic("rollback");
        Session session = client.openSession();
        session.begin();
        session.publish(t, message("x1"));
        session.rollback();
        assertFalse(session.isInTransaction());
        session.begin();
        session.publish(t, message("x2"));
        session.close();
        assertEquals(0L, count(t));
    }

    @Test
    void sendStoresAMessageOnceForItsId() throws Exception {
        String t = topic("send");
        client.send(t, message("s1"));
        awaitCount(t, 1);
        client.send(t, message("s1"));
        client.send(t, message("s2"));
        awaitCount(t, 2);
        Thread.sleep(200);
        assertEquals(2L, count(t), "the repeat of s1 was dropped");
    }

    @Test
    void aPreparedTransactionIsDecidedByAnotherClient() {
        String t = topic("prepare");
        TransactionId id;

        try (Session session = client.openSession()) {
            session.begin();
            session.publish(t, Arrays.asList(message("p1"), message("p2")));
            id = session.prepare();
            assertFalse(session.isInTransaction());
        }

        assertEquals(24, id.toString().length());
        assertEquals(0L, count(t), "prepared is not committed");

        try (RatchetClient other = connect()) {
            other.commitPrepared(TransactionId.parse(id.toString()));
            other.commitPrepared(id); // the same decision again
            ServerException e =
                    assertThrows(ServerException.class, () -> other.rollbackPrepared(id));
            assertEquals(ErrorCode.TXN_COMMITTED, e.errorCode());
        }

        assertEquals(2L, count(t));
    }

    @Test
    void aPreparedTransactionRolledBackCannotCommit() {
        String t = topic("prepare-rollback");
        TransactionId id;

        try (Session session = client.openSession()) {
            session.begin();
            session.publish(t, message("pr1"));
            id = session.prepare();
        }

        client.rollbackPrepared(id);
        client.rollbackPrepared(id);
        ServerException e = assertThrows(ServerException.class, () -> client.commitPrepared(id));
        assertEquals(ErrorCode.TXN_ABORTED, e.errorCode());
        assertEquals(0L, count(t));
    }

    @Test
    void aTransactionPastItsTimeoutIsLost() throws Exception {
        String t = topic("timeout");

        try (Session session = client.openSession()) {
            session.begin();
            session.publish(t, message("t1"));
            Thread.sleep(TXN_TIMEOUT_MS + 1000);
            TransactionLostException e =
                    assertThrows(TransactionLostException.class, session::commit);
            assertTrue(e.isRetryable());
            assertFalse(session.isInTransaction());

            // The same session and connection go on.
            session.begin();
            session.publish(t, message("t1"));
            session.commit();
        }

        assertEquals(1L, count(t));
    }

    @Test
    void refusalsEndTheTransaction() {
        String t = topic("refused");
        client.admin()
                .topics()
                .create(
                        "sdk-msg-other-group",
                        TopicOptions.builder().newGroup("sdk-msg-g2").build());

        try (Session session = client.openSession()) {
            session.begin();
            ServerException unknown =
                    assertThrows(
                            ServerException.class,
                            () -> session.publish("sdk-msg.missing", message("u1")));
            assertEquals(ErrorCode.UNKNOWN_TOPIC, unknown.errorCode());
            assertFalse(session.isInTransaction());

            session.begin();
            session.publish(t, message("g1"));
            // No publish right there, and in another data group: the right is checked first.
            ServerException e =
                    assertThrows(
                            ServerException.class,
                            () -> session.publish("sdk-msg-other-group", message("g2")));
            assertEquals(ErrorCode.DENIED, e.errorCode());
            assertFalse(session.isInTransaction());
            assertThrows(IllegalStateException.class, session::commit);
        }

        assertEquals(0L, count(t));
    }

    @Test
    void aTransactionMayNotSpanDataGroups() {
        String a = topic("group-a");
        String b = "sdk-msg.group-b";
        client.admin().topics().create(b, TopicOptions.builder().newGroup("sdk-msg-g3").build());

        try (Session session = client.openSession()) {
            session.begin();
            session.publish(a, message("ga"));
            ServerException e =
                    assertThrows(ServerException.class, () -> session.publish(b, message("gb")));
            assertEquals(ErrorCode.TXN_GROUPS, e.errorCode());
            assertFalse(session.isInTransaction());

            // A transaction on the other group alone works.
            session.begin();
            session.publish(b, message("gb"));
            session.commit();
        }

        assertEquals(0L, count(a));
        assertEquals(1L, count(b));
    }

    @Test
    void manyMessagesAndTwoSessionsAtOnce() {
        String t = topic("many");
        List<OutgoingMessage> first = new ArrayList<>();
        List<OutgoingMessage> second = new ArrayList<>();

        for (int i = 0; i < 600; i++) {
            first.add(message("many-a-" + i));
            second.add(message("many-b-" + i));
        }

        try (Session a = client.openSession();
                Session b = client.openSession()) {
            a.begin();
            b.begin();
            assertEquals(600, a.publish(t, first).size());
            b.publish(t, second);
            b.commit();
            assertEquals(600L, count(t));
            a.commit();
        }

        assertEquals(1200L, count(t));
    }
}
