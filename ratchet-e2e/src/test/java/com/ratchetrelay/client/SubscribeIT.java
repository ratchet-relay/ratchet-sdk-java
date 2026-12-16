package com.ratchetrelay.client;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ratchetrelay.client.admin.AclAction;
import com.ratchetrelay.client.admin.AclChange;
import com.ratchetrelay.client.admin.TopicOptions;
import com.ratchetrelay.client.exception.ErrorCode;
import com.ratchetrelay.client.exception.ServerException;
import com.ratchetrelay.client.exception.SubscriptionEndedException;
import com.ratchetrelay.client.messaging.Batch;
import com.ratchetrelay.client.messaging.IncomingMessage;
import com.ratchetrelay.client.messaging.MessageId;
import com.ratchetrelay.client.messaging.OutgoingMessage;
import com.ratchetrelay.client.messaging.SeekPosition;
import com.ratchetrelay.client.messaging.Session;
import com.ratchetrelay.client.messaging.SubscribeOptions;
import com.ratchetrelay.client.messaging.Subscription;
import com.ratchetrelay.e2e.RequiresRrd;
import com.ratchetrelay.test.LocalRrd;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Slice 5 end to end: subscriptions against a real {@code rrd}. The client grants itself
 * {@code publish} and {@code consume} on {@code sdk-sub.*}. Each message is committed on its own, so
 * each has its own commit time. A new consumer waits for its lease before the first batch comes, so
 * takes wait {@link #WAIT}.
 */
@Timeout(120)
@SuppressWarnings("try") // a test closes the active consumer inside try-with-resources on purpose
@RequiresRrd
class SubscribeIT {

    private static final Duration WAIT = Duration.ofSeconds(15);

    private static LocalRrd rrd;
    private static RatchetClient client;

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
                                        "sdk-sub.*",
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

    private static String topic(String name) {
        String t = "sdk-sub." + name;
        client.admin().topics().create(t, TopicOptions.defaults());
        return t;
    }

    private static byte[] text(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    /** Commits each message in a transaction of its own; the value is the text. */
    private static void publish(String topic, String... texts) {
        try (Session s = client.openSession()) {
            for (String t : texts) {
                s.begin();
                s.publish(topic, OutgoingMessage.of(MessageId.fromParts(topic, t), text(t)));
                s.commit();
            }
        }
    }

    /** Takes batches until it has {@code n} messages; fails when one does not come in time. */
    private static List<IncomingMessage> take(Subscription sub, int n, List<Batch> batches) {
        List<IncomingMessage> out = new ArrayList<>();

        while (out.size() < n) {
            Optional<Batch> b = sub.poll(WAIT);
            assertTrue(b.isPresent(), "got " + out.size() + " of " + n + " messages");
            batches.add(b.get());
            out.addAll(b.get().messages());
        }

        assertEquals(n, out.size(), "a batch brought more messages than expected");
        return out;
    }

    private static List<IncomingMessage> take(Subscription sub, int n) {
        return take(sub, n, new ArrayList<>());
    }

    private static List<String> values(List<IncomingMessage> ds) {
        List<String> out = new ArrayList<>();

        for (IncomingMessage d : ds) {
            out.add(new String(d.value(), StandardCharsets.UTF_8));
        }

        return out;
    }

    /** Whether each delivery is marked redelivered, in order. */
    private static List<Boolean> redelivered(List<IncomingMessage> ds) {
        List<Boolean> out = new ArrayList<>();

        for (IncomingMessage d : ds) {
            out.add(d.isRedelivered());
        }

        return out;
    }

    private static void ackAll(List<Batch> batches) {
        for (Batch b : batches) {
            b.ack();
        }
    }

    @Test
    void takeAckAndResumeAfterTheAck() {
        String t = topic("resume");
        publish(t, "a", "b", "c");
        Instant before = Instant.now();
        List<Batch> batches = new ArrayList<>();

        try (Subscription sub = client.subscribe(t, "billing")) {
            long start = System.nanoTime();
            List<IncomingMessage> ds = take(sub, 3, batches);
            System.out.println(
                    "SubscribeIT: the first batch came "
                            + Duration.ofNanos(System.nanoTime() - start).toMillis()
                            + " ms after SUBSCRIBE_OK");
            assertEquals(Arrays.asList("a", "b", "c"), values(ds));

            for (int i = 0; i < 3; i++) {
                IncomingMessage d = ds.get(i);
                assertEquals(i + 1, d.sequence());
                assertEquals(MessageId.fromParts(t, values(ds).get(i)), d.messageId());
                assertFalse(d.isRedelivered());
                assertTrue(d.isTransactionStart(), "each message is a transaction of its own");
                assertTrue(d.isTransactionEnd(), "each message is a transaction of its own");
                assertEquals(0, d.schemaVersion());
                assertFalse(d.commitTime().isAfter(before), "committed before the subscribe");
                assertTrue(
                        d.commitTime().isAfter(before.minusSeconds(60)), d.commitTime().toString());
            }

            assertTrue(ds.get(0).commitTime().isBefore(ds.get(2).commitTime()));
            ackAll(batches);
        }

        publish(t, "d", "e");

        try (Subscription sub = client.subscribe(t, "billing")) {
            List<IncomingMessage> ds = take(sub, 2);
            assertEquals(Arrays.asList("d", "e"), values(ds), "resumes after the ack");
            assertEquals(4, ds.get(0).sequence());
        }

        try (Subscription sub = client.subscribe(t, "audit")) {
            assertEquals(
                    Arrays.asList("a", "b", "c", "d", "e"),
                    values(take(sub, 5)),
                    "a new name starts at the first message");
        }
    }

    @Test
    void unackedMessagesComeAgainMarkedRedelivered() {
        String t = topic("redeliver");
        publish(t, "a", "b");

        try (Subscription sub = client.subscribe(t, "billing")) {
            List<IncomingMessage> ds = take(sub, 2);
            assertEquals(Arrays.asList(false, false), redelivered(ds));
        }

        publish(t, "c");

        try (Subscription sub = client.subscribe(t, "billing")) {
            List<IncomingMessage> ds = take(sub, 3);
            assertEquals(Arrays.asList("a", "b", "c"), values(ds));
            assertEquals(
                    Arrays.asList(true, true, false),
                    redelivered(ds),
                    "a and b were sent before by this node, c is new: each message has its own"
                            + " flag");
        }
    }

    @Test
    void batchesFollowTheOptions() {
        String t = topic("options");
        publish(t, "a", "b", "c", "d", "e");

        try (Subscription sub =
                client.subscribe(
                        t, "billing", SubscribeOptions.builder().batchMaxMessages(2).build())) {
            List<Batch> batches = new ArrayList<>();
            assertEquals(Arrays.asList("a", "b", "c", "d", "e"), values(take(sub, 5, batches)));

            for (Batch b : batches) {
                assertTrue(b.messages().size() <= 2, b.toString());
            }
        }
    }

    @Test
    void seekMovesTheSubscription() {
        String t = topic("seek");
        publish(t, "a", "b", "c", "d", "e");

        try (Subscription sub = client.subscribe(t, "billing")) {
            List<IncomingMessage> all = take(sub, 5);
            assertEquals(Arrays.asList(false, false, false, false, false), redelivered(all));

            sub.seek(SeekPosition.sequence(2));
            List<IncomingMessage> back = take(sub, 4);
            assertEquals(Arrays.asList("b", "c", "d", "e"), values(back));
            assertEquals(Arrays.asList(true, true, true, true), redelivered(back), "a seek back");

            sub.seek(SeekPosition.earliest());
            assertEquals(Arrays.asList("a", "b", "c", "d", "e"), values(take(sub, 5)));

            sub.seek(SeekPosition.time(all.get(3).commitTime()));
            assertEquals(Arrays.asList("d", "e"), values(take(sub, 2)));

            sub.seek(SeekPosition.latest());
            assertEquals(Optional.empty(), sub.poll(Duration.ofMillis(500)));
            publish(t, "f");
            List<IncomingMessage> f = take(sub, 1);
            assertEquals(Arrays.asList("f"), values(f));
            assertEquals(6, f.get(0).sequence());
            assertFalse(f.get(0).isRedelivered(), "new after the seek to the end");
        }
    }

    @Test
    void anAckBeforeASeekDoesNothing() {
        String t = topic("seek-ack");
        publish(t, "a", "b", "c");
        List<Batch> batches = new ArrayList<>();

        try (Subscription sub = client.subscribe(t, "billing")) {
            take(sub, 3, batches);
            sub.seek(SeekPosition.sequence(2));
            ackAll(batches); // taken before the seek: the cursor stays at the seek
            List<IncomingMessage> again = take(sub, 2);
            assertEquals(Arrays.asList("b", "c"), values(again));
        }

        try (Subscription sub = client.subscribe(t, "billing")) {
            assertEquals(
                    Arrays.asList("b", "c"),
                    values(take(sub, 2)),
                    "the seek stored the cursor at 1");
        }
    }

    @Test
    void aSecondConsumerWaitsAsAStandbyAndTakesOver() {
        String t = topic("standby");
        publish(t, "a", "b");

        try (Subscription active = client.subscribe(t, "billing")) {
            take(active, 2);

            try (Subscription standby = client.subscribe(t, "billing")) {
                assertEquals(Optional.empty(), standby.poll(Duration.ofMillis(500)));
                ServerException e =
                        assertThrows(
                                ServerException.class, () -> standby.seek(SeekPosition.earliest()));
                assertEquals(ErrorCode.BAD_REQUEST, e.errorCode());
                active.close();
                List<IncomingMessage> ds = take(standby, 2);
                assertEquals(Arrays.asList("a", "b"), values(ds), "nothing was acked");
                assertEquals(
                        Arrays.asList(true, true), redelivered(ds), "sent to the active consumer");
            }
        }
    }

    @Test
    void aDroppedTopicEndsTheSubscription() {
        String t = topic("drop");
        publish(t, "a");

        try (Subscription sub = client.subscribe(t, "billing")) {
            take(sub, 1);
            client.admin().topics().delete(t);
            long deadline = System.nanoTime() + WAIT.toNanos();
            SubscriptionEndedException e = null;

            while (e == null && System.nanoTime() < deadline) {
                try {
                    sub.poll(Duration.ofMillis(200));
                } catch (SubscriptionEndedException ended) {
                    e = ended;
                }
            }

            assertTrue(e != null, "the subscription did not end");
            ServerException cause = assertInstanceOf(ServerException.class, e.getCause());
            assertTrue(
                    cause.errorCode() == ErrorCode.TOPIC_DELETED
                            || cause.errorCode() == ErrorCode.UNKNOWN_TOPIC,
                    cause.errorCode().toString());
        }
    }

    @Test
    void refusals() {
        ServerException unknown =
                assertThrows(
                        ServerException.class,
                        () -> client.subscribe("sdk-sub.missing", "billing"));
        assertEquals(ErrorCode.UNKNOWN_TOPIC, unknown.errorCode());

        String other = "sdk-other.denied";
        client.admin().topics().create(other, TopicOptions.defaults());
        ServerException denied =
                assertThrows(ServerException.class, () -> client.subscribe(other, "billing"));
        assertEquals(ErrorCode.DENIED, denied.errorCode());
    }

    @Test
    void valuesArriveUnchanged() {
        String t = topic("bytes");
        byte[] big = new byte[100_000];

        for (int i = 0; i < big.length; i++) {
            big[i] = (byte) (i * 31);
        }

        try (Session s = client.openSession()) {
            s.begin();
            s.publish(
                    t,
                    Arrays.asList(
                            OutgoingMessage.of(MessageId.fromParts("empty"), new byte[0]),
                            OutgoingMessage.of(MessageId.fromParts("big"), big)));
            s.commit();
        }

        try (Subscription sub = client.subscribe(t, "billing")) {
            List<IncomingMessage> ds = take(sub, 2);
            assertEquals(0, ds.get(0).value().length);
            assertArrayEquals(big, ds.get(1).value());
            assertTrue(ds.get(0).isTransactionStart());
            assertFalse(ds.get(0).isTransactionEnd());
            assertFalse(ds.get(1).isTransactionStart());
            assertTrue(ds.get(1).isTransactionEnd());
            assertEquals(ds.get(0).commitTime(), ds.get(1).commitTime(), "one commit");
        }
    }
}
