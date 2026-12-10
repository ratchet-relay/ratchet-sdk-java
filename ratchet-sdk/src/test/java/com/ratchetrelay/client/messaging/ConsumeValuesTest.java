package com.ratchetrelay.client.messaging;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ratchetrelay.client.internal.impl.TestValues;
import com.ratchetrelay.client.internal.protocol.ConsumeFrames;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** {@link SubscribeOptions}, {@link SeekPosition}, {@link Delivery} and {@link Batch}. */
class ConsumeValuesTest {

    @Test
    void subscribeOptionsDefaultToTheServer() {
        SubscribeOptions d = SubscribeOptions.defaults();
        assertEquals(0, d.batchMaxMessages());
        assertEquals(0, d.batchMaxBytes());
        SubscribeOptions b = SubscribeOptions.builder().build();
        assertEquals(0, b.batchMaxMessages());
        assertEquals(0, b.batchMaxBytes());
    }

    @Test
    void subscribeOptionsBounds() {
        SubscribeOptions o =
                SubscribeOptions.builder()
                        .batchMaxMessages(4096)
                        .batchMaxBytes(Integer.MAX_VALUE)
                        .build();
        assertEquals(4096, o.batchMaxMessages());
        assertEquals(Integer.MAX_VALUE, o.batchMaxBytes());
        assertEquals(
                1,
                SubscribeOptions.builder()
                        .batchMaxMessages(1)
                        .batchMaxBytes(1)
                        .build()
                        .batchMaxMessages());
        assertThrows(
                IllegalArgumentException.class,
                () -> SubscribeOptions.builder().batchMaxMessages(0));
        assertThrows(
                IllegalArgumentException.class,
                () -> SubscribeOptions.builder().batchMaxMessages(4097));
        assertThrows(
                IllegalArgumentException.class, () -> SubscribeOptions.builder().batchMaxBytes(0));
        assertThrows(
                IllegalArgumentException.class, () -> SubscribeOptions.builder().batchMaxBytes(-1));
    }

    @Test
    void seekPositionsMapToTheFrame() {
        assertSame(SeekPosition.earliest(), SeekPosition.earliest());
        assertEquals(ConsumeFrames.SEEK_EARLIEST, TestValues.kind(SeekPosition.earliest()));
        assertEquals(0, TestValues.value(SeekPosition.earliest()));
        assertEquals(ConsumeFrames.SEEK_LATEST, TestValues.kind(SeekPosition.latest()));
        assertEquals(0, TestValues.value(SeekPosition.latest()));
        assertEquals(ConsumeFrames.SEEK_SEQUENCE, TestValues.kind(SeekPosition.sequence(1)));
        assertEquals(Long.MAX_VALUE, TestValues.value(SeekPosition.sequence(Long.MAX_VALUE)));
        SeekPosition t = SeekPosition.time(Instant.ofEpochSecond(1733400000L, 123456789L));
        assertEquals(ConsumeFrames.SEEK_TIME, TestValues.kind(t));
        assertEquals(1733400000123456L, TestValues.value(t), "nanoseconds are dropped");
        assertEquals(0, TestValues.value(SeekPosition.time(Instant.EPOCH)));
    }

    @Test
    void seekPositionBounds() {
        assertThrows(IllegalArgumentException.class, () -> SeekPosition.sequence(0));
        assertThrows(IllegalArgumentException.class, () -> SeekPosition.sequence(-1));
        assertThrows(
                IllegalArgumentException.class, () -> SeekPosition.time(Instant.ofEpochSecond(-1)));
        assertThrows(IllegalArgumentException.class, () -> SeekPosition.time(Instant.MAX));
        assertThrows(NullPointerException.class, () -> SeekPosition.time(null));
    }

    @Test
    void seekPositionEquality() {
        assertEquals(SeekPosition.sequence(5), SeekPosition.sequence(5));
        assertEquals(SeekPosition.sequence(5).hashCode(), SeekPosition.sequence(5).hashCode());
        assertNotEquals(SeekPosition.sequence(5), SeekPosition.sequence(6));
        assertNotEquals(
                SeekPosition.sequence(1), SeekPosition.time(Instant.ofEpochSecond(0, 1000)));
        assertEquals(
                SeekPosition.time(Instant.ofEpochSecond(7, 1000)),
                SeekPosition.time(Instant.ofEpochSecond(7, 1999)));
        assertEquals("SeekPosition{sequence 5}", SeekPosition.sequence(5).toString());
        assertEquals("SeekPosition{latest}", SeekPosition.latest().toString());
        assertEquals(
                "SeekPosition{time 1970-01-01T00:00:07.000001Z}",
                SeekPosition.time(Instant.ofEpochSecond(7, 1000)).toString());
    }

    @Test
    void deliveryKeepsItsValues() {
        byte[] value = "v".getBytes(StandardCharsets.UTF_8);
        MessageId id = MessageId.random();
        Instant at = Instant.ofEpochSecond(1733400000L, 123456000L);
        Delivery d = TestValues.delivery(10, at, id, value, 2, true, true, false);
        assertEquals(10, d.sequence());
        assertEquals(at, d.commitTime());
        assertEquals(id, d.messageId());
        assertSame(value, d.value(), "not copied");
        assertEquals(2, d.schemaVersion());
        assertTrue(d.isRedelivered());
        assertTrue(d.isTransactionStart());
        assertFalse(d.isTransactionEnd());

        Delivery same = TestValues.delivery(10, at, id, value.clone(), 2, true, true, false);
        assertEquals(d, same);
        assertEquals(d.hashCode(), same.hashCode());
        assertNotEquals(d, TestValues.delivery(10, at, id, value, 2, false, true, false));
        assertNotEquals(
                d,
                TestValues.delivery(
                        10, at, id, "w".getBytes(StandardCharsets.UTF_8), 2, true, true, false));
        assertTrue(d.toString().contains("sequence=10"));
        assertTrue(d.toString().contains("redelivered"));
    }

    @Test
    void batchAckRunsItsCallback() {
        MessageId id = MessageId.random();
        List<Delivery> ds =
                Collections.unmodifiableList(
                        Arrays.asList(
                                TestValues.delivery(
                                        3, Instant.EPOCH, id, new byte[0], 0, false, true, true),
                                TestValues.delivery(
                                        4, Instant.EPOCH, id, new byte[0], 0, false, true, true)));
        AtomicInteger acks = new AtomicInteger();
        Batch b = TestValues.batch(ds, acks::incrementAndGet);
        assertSame(ds, b.deliveries());
        assertEquals(0, acks.get());
        b.ack();
        b.ack();
        assertEquals(2, acks.get());
        assertEquals("Batch{2 messages, sequences 3 to 4}", b.toString());
    }
}
