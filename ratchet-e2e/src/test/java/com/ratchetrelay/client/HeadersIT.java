package com.ratchetrelay.client;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ratchetrelay.client.admin.AclAction;
import com.ratchetrelay.client.admin.AclChange;
import com.ratchetrelay.client.admin.SampledMessage;
import com.ratchetrelay.client.admin.TopicOptions;
import com.ratchetrelay.client.exception.ErrorCode;
import com.ratchetrelay.client.exception.ServerException;
import com.ratchetrelay.client.messaging.IncomingMessage;
import com.ratchetrelay.client.messaging.MessageId;
import com.ratchetrelay.client.messaging.OutgoingMessage;
import com.ratchetrelay.client.messaging.Session;
import com.ratchetrelay.client.messaging.Subscription;
import com.ratchetrelay.e2e.RequiresRrd;
import com.ratchetrelay.test.LocalRrd;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Message headers against a real {@code rrd}: sent with {@code send} and in a session, read back
 * through a subscription and a sample, and the headers the server would refuse stopped by the SDK.
 */
@RequiresRrd
@Timeout(60)
class HeadersIT {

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
                                        "sdk-hdr.*",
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
        String t = "sdk-hdr." + name;
        client.admin().topics().create(t, TopicOptions.defaults());
        return t;
    }

    private static byte[] text(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static List<IncomingMessage> take(Subscription sub, int n) {
        List<IncomingMessage> out = new ArrayList<>();

        while (out.size() < n) {
            Optional<com.ratchetrelay.client.messaging.Batch> b = sub.poll(WAIT);
            assertTrue(b.isPresent(), "got " + out.size() + " of " + n + " messages");
            out.addAll(b.get().messages());
        }

        assertEquals(n, out.size());
        return out;
    }

    @Test
    void headersArriveAsSentInTheirOrder() {
        String t = topic("order");
        // The most a client may send: 8 headers of 512 bytes, with a value of the largest size, as
        // header bytes do not count against the topic's maximum message size.
        Map<String, byte[]> full = new LinkedHashMap<>();
        full.put("trace-id", text("abc"));
        full.put("Tenant", new byte[0]);

        for (int i = 0; i < 6; i++) {
            byte[] v = new byte[512];
            Arrays.fill(v, (byte) i);
            full.put("x" + i, v);
        }

        // The topic's own limit: the hello names the server's hard maximum, which may be larger.
        byte[] largest = new byte[(int) client.admin().topics().get(t).get().maxMessageBytes()];
        OutgoingMessage withFull = OutgoingMessage.of(MessageId.fromParts("full"), largest, full);
        Map<String, byte[]> one = new LinkedHashMap<>();
        one.put("Z-Last", text("z"));
        one.put("a.first", text("a"));
        client.send(t, OutgoingMessage.of(MessageId.fromParts("sent"), text("s"), one));

        try (Session s = client.openSession()) {
            s.begin();
            s.publish(
                    t,
                    Arrays.asList(
                            withFull, OutgoingMessage.of(MessageId.fromParts("none"), text("n"))));
            s.commit();
        }

        try (Subscription sub = client.subscribe(t, "billing")) {
            List<IncomingMessage> ds = take(sub, 3);
            assertEquals(
                    Arrays.asList("Z-Last", "a.first"),
                    new ArrayList<>(ds.get(0).headers().keySet()),
                    "the order sent, not sorted");
            assertArrayEquals(text("z"), ds.get(0).headers().get("z-last"));

            Map<String, byte[]> got = ds.get(1).headers();
            assertEquals(new ArrayList<>(full.keySet()), new ArrayList<>(got.keySet()));

            for (Map.Entry<String, byte[]> e : full.entrySet()) {
                assertArrayEquals(e.getValue(), got.get(e.getKey()), e.getKey());
            }

            assertArrayEquals(text("abc"), got.get("TRACE-ID"));
            assertTrue(got.containsKey("tenant"));
            assertArrayEquals(largest, ds.get(1).value());
            assertTrue(ds.get(2).headers().isEmpty());
        }
    }

    @Test
    void sampleReadsTheHeadersAlsoWhenTheValueIsLeftOut() {
        String t = topic("sample");
        Map<String, byte[]> h = new LinkedHashMap<>();
        h.put("trace-id", text("abc"));
        byte[] value = new byte[1000];

        try (Session s = client.openSession()) {
            s.begin();
            s.publish(t, OutgoingMessage.of(MessageId.fromParts("s"), value, h));
            s.commit();
        }

        SampledMessage m = client.admin().topics().sample(t).get();
        assertArrayEquals(value, m.value().get());
        assertEquals(Arrays.asList("trace-id"), new ArrayList<>(m.headers().keySet()));
        assertArrayEquals(text("abc"), m.headers().get("Trace-Id"));

        // The budget counts the key and the header block (2 + 2 + 8 + 2 + 3 = 17 bytes) first.
        SampledMessage small = client.admin().topics().sample(t, 17).get();
        assertFalse(small.value().isPresent());
        assertEquals(1000L, small.valueSize());
        assertArrayEquals(text("abc"), small.headers().get("trace-id"));
        ServerException tooSmall =
                assertThrows(ServerException.class, () -> client.admin().topics().sample(t, 16));
        assertEquals(ErrorCode.LIMIT, tooSmall.errorCode());
    }

    @Test
    void headersTheServerWouldRefuseAreNeverSent() {
        String t = topic("refused");
        MessageId id = MessageId.fromParts("r");
        Map<String, byte[]> nine = new LinkedHashMap<>();

        for (int i = 0; i < 9; i++) {
            nine.put("h" + i, new byte[0]);
        }

        Map<String, byte[]> broker = new LinkedHashMap<>();
        broker.put("RR.trace", new byte[0]);
        Map<String, byte[]> repeated = new LinkedHashMap<>();
        repeated.put("trace-id", new byte[0]);
        repeated.put("Trace-Id", new byte[0]);
        Map<String, byte[]> badName = new LinkedHashMap<>();
        badName.put("trace id", new byte[0]);
        Map<String, byte[]> longValue = new LinkedHashMap<>();
        longValue.put("v", new byte[513]);

        for (Map<String, byte[]> refused :
                Arrays.asList(nine, broker, repeated, badName, longValue)) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> OutgoingMessage.of(id, new byte[0], refused),
                    refused.keySet().toString());
        }

        assertEquals(0, client.admin().topics().get(t).get().messageCount());
    }
}
