package com.ratchetrelay.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.ratchetrelay.client.admin.AclAction;
import com.ratchetrelay.client.admin.AclChange;
import com.ratchetrelay.client.admin.Retention;
import com.ratchetrelay.client.admin.TopicOptions;
import com.ratchetrelay.client.exception.ErrorCode;
import com.ratchetrelay.client.exception.ServerException;
import com.ratchetrelay.client.messaging.Batch;
import com.ratchetrelay.client.messaging.IncomingMessage;
import com.ratchetrelay.client.messaging.MessageId;
import com.ratchetrelay.client.messaging.OutgoingMessage;
import com.ratchetrelay.client.messaging.Session;
import com.ratchetrelay.client.messaging.SubscribeOptions;
import com.ratchetrelay.client.messaging.SubscribeStart;
import com.ratchetrelay.client.messaging.Subscription;
import com.ratchetrelay.e2e.RequiresRrd;
import com.ratchetrelay.test.LocalRrd;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * The start of {@link SubscribeOptions} against a real {@code rrd}: where a new name starts, and
 * what each start does with a name whose next message retention deleted.
 *
 * <p>Retention removes whole segment files, and a segment is at least 16 MiB, so the topic gets
 * messages of nearly 1 MiB until it has a second file. The server looks for old files every second,
 * and the topic keeps messages for {@link #RETENTION}, counted back from the last commit of the
 * group, not from the clock: so the wait commits to another topic of the same group.
 */
@Timeout(180)
@SuppressWarnings("try") // the wait opens and closes a subscription it does not use
@RequiresRrd
class SubscribeStartIT {

    private static final Duration WAIT = Duration.ofSeconds(15);
    private static final Duration RETENTION = Duration.ofSeconds(2);
    private static final long SEGMENT_BYTES = 16L << 20;
    private static final int BIG_VALUE = 1_000_000;

    // Enough big messages to fill the first segment and start the second.
    private static final int BIG_MESSAGES = (int) (SEGMENT_BYTES / BIG_VALUE) + 2;

    private static LocalRrd rrd;
    private static RatchetClient client;

    @BeforeAll
    static void start() throws Exception {
        rrd = LocalRrd.start(LocalRrd.settings("storage", "retention_check_interval", "1s"));
        client =
                RatchetClient.builder().node(rrd.address().toString()).tls(rrd.clientTls()).build();
        client.admin()
                .acls()
                .change(
                        AclChange.from(client.admin().acls().list())
                                .grant(
                                        LocalRrd.CLIENT_ID,
                                        "sdk-start.*",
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

    private static SubscribeOptions start(SubscribeStart start) {
        return SubscribeOptions.builder().start(start).build();
    }

    /** Commits each value in a transaction of its own. */
    private static void publish(String topic, byte[]... values) {
        try (Session s = client.openSession()) {
            for (byte[] v : values) {
                s.begin();
                s.publish(topic, OutgoingMessage.of(MessageId.random(), v));
                s.commit();
            }
        }
    }

    private static byte[] text(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static String text(IncomingMessage d) {
        return new String(d.value(), StandardCharsets.UTF_8);
    }

    private static IncomingMessage first(Subscription sub) {
        Optional<Batch> b = sub.poll(WAIT);
        assertTrue(b.isPresent(), "no batch came");
        return b.get().messages().get(0);
    }

    /** Takes the first message under the name and acks it, so the name has a cursor of 1. */
    private static void ackTheFirst(String topic, String name) {
        try (Subscription sub = client.subscribe(topic, name)) {
            Optional<Batch> b = sub.poll(WAIT);
            assertTrue(b.isPresent(), "no batch came for " + name);
            b.get().ackTo(1);
        }
    }

    @Test
    void latestOnANewNameSkipsWhatIsThere() {
        String t = "sdk-start.new";
        client.admin().topics().create(t, TopicOptions.defaults());
        publish(t, text("a"), text("b"));

        try (Subscription early = client.subscribe(t, "early", start(SubscribeStart.EARLIEST));
                Subscription late = client.subscribe(t, "late", start(SubscribeStart.LATEST))) {
            assertEquals("a", text(first(early)));
            publish(t, text("c"));
            IncomingMessage d = first(late);
            assertEquals("c", text(d));
            assertEquals(3, d.sequence());
        }
    }

    @Test
    void aNameBehindRetentionIsRefusedOrMovedByItsStart() throws Exception {
        String t = "sdk-start.behind";
        client.admin()
                .topics()
                .create(
                        t,
                        TopicOptions.builder()
                                .partitions(1)
                                .segmentBytes(SEGMENT_BYTES)
                                .retention(Retention.of(RETENTION))
                                .build());
        publish(t, text("first"));
        ackTheFirst(t, "resume");
        ackTheFirst(t, "earliest");
        ackTheFirst(t, "latest");

        byte[][] big = new byte[BIG_MESSAGES][];

        for (int i = 0; i < big.length; i++) {
            big[i] = new byte[BIG_VALUE];
        }

        publish(t, big);
        long last = 1 + BIG_MESSAGES;

        // Wait until retention removed the first file: RESUME is then refused.
        String clock = "sdk-start.clock";
        client.admin().topics().create(clock, TopicOptions.defaults());
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();

        for (; ; ) {
            publish(clock, text("tick"));

            try (Subscription sub = client.subscribe(t, "resume")) {
                if (System.nanoTime() > deadline) {
                    fail("retention did not remove the first file in time");
                }
            } catch (ServerException e) {
                assertEquals(ErrorCode.CURSOR_BEHIND_RETENTION, e.errorCode());
                break;
            }

            Thread.sleep(500);
        }

        try (Subscription sub = client.subscribe(t, "earliest", start(SubscribeStart.EARLIEST))) {
            long seq = first(sub).sequence();
            assertTrue(seq > 2 && seq <= last, "the first message left is " + seq);
        }

        try (Subscription sub = client.subscribe(t, "latest", start(SubscribeStart.LATEST))) {
            publish(t, text("after"));
            IncomingMessage d = first(sub);
            assertEquals("after", text(d));
            assertEquals(last + 1, d.sequence());
        }

        // Moved, the cursor is usable: RESUME opens there now.
        try (Subscription sub = client.subscribe(t, "latest")) {
            assertEquals("after", text(first(sub)));
        }
    }
}
