package com.ratchetrelay.client.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ratchetrelay.client.internal.impl.TestValues;

import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.Optional;

import org.junit.jupiter.api.Test;

/**
 * The admin values and options, without a server.
 */
class AdminValuesTest {

    @Test
    void retention() {
        Retention week = Retention.of(Duration.ofDays(7));
        assertEquals(Optional.of(Duration.ofDays(7)), week.duration());
        assertFalse(week.isForever());
        assertFalse(week.isServerDefault());
        assertEquals(week, Retention.of(Duration.ofDays(7).plusNanos(999_999)));
        assertNotEquals(week, Retention.of(Duration.ofDays(6)));
        assertTrue(Retention.forever().isForever());
        assertFalse(Retention.forever().duration().isPresent());
        assertTrue(Retention.serverDefault().isServerDefault());
        assertNotEquals(Retention.forever(), Retention.serverDefault());
        assertThrows(IllegalArgumentException.class, () -> Retention.of(Duration.ofNanos(999_999)));
        assertThrows(IllegalArgumentException.class, () -> Retention.of(Duration.ofMillis(-1)));
        assertThrows(IllegalArgumentException.class, () -> Retention.of(Duration.ofSeconds(Long.MAX_VALUE)));
        assertThrows(NullPointerException.class, () -> Retention.of(null));
    }

    @Test
    void topicOptionsDefaults() {
        TopicOptions d = TopicOptions.defaults();
        assertSame(d, TopicOptions.defaults());
        assertEquals(0, d.partitions());
        assertEquals(0L, d.maxMessageBytes());
        assertEquals(0L, d.segmentBytes());
        assertEquals(Retention.serverDefault(), d.retention());
        assertEquals(Encryption.SERVER_DEFAULT, d.encryption());
        assertFalse(d.group().isPresent());
        assertFalse(d.createsGroup());
        assertTrue(d.extensions().isEmpty());
    }

    @Test
    void topicOptionsBuilder() {
        TopicOptions o = TopicOptions.builder().partitions(4).maxMessageBytes(0xFFFF_FFFFL).segmentBytes(1 << 20)
            .retention(Retention.forever()).encryption(Encryption.OFF).group("g").extensions("rr_protobuf", "a")
            .build();
        assertEquals(4, o.partitions());
        assertEquals(Optional.of("g"), o.group());
        assertFalse(o.createsGroup());
        assertEquals(Arrays.asList("rr_protobuf", "a"), o.extensions());
        assertThrows(UnsupportedOperationException.class, () -> o.extensions().clear());

        TopicOptions.Builder b = TopicOptions.builder();
        assertThrows(IllegalArgumentException.class, () -> b.partitions(0));
        assertThrows(IllegalArgumentException.class, () -> b.maxMessageBytes(0));
        assertThrows(IllegalArgumentException.class, () -> b.maxMessageBytes(0x1_0000_0000L));
        assertThrows(IllegalArgumentException.class, () -> b.segmentBytes(0));
        assertThrows(IllegalArgumentException.class, () -> b.group("__x"));
        assertThrows(IllegalArgumentException.class, () -> b.extensions("a", "a"));
        assertThrows(IllegalArgumentException.class, () -> b.extensions("A"));
        assertThrows(IllegalArgumentException.class, () -> b.extensions("a", "b", "c", "d", "e", "f", "g", "h", "i"));
        assertTrue(TopicOptions.builder().createGroup("g").build().createsGroup());
        assertThrows(IllegalStateException.class, () -> TopicOptions.builder().group("g").createGroup("h"));
        assertThrows(IllegalStateException.class, () -> TopicOptions.builder().createGroup("g").group("h"));
    }

    @Test
    void aclChangeIsImmutableAndHoldsAtMost64Rows() {
        AclTable table = TestValues.aclTable(5, Collections.<AclRule>emptyList());
        AclChange empty = AclChange.from(table);
        AclChange one = empty.grant("spiffe://example.org/a", "t", AclAction.PUBLISH, AclAction.PUBLISH);
        assertNotEquals(empty.toString(), one.toString());
        assertTrue(one.toString().contains("grant spiffe://example.org/a [PUBLISH] t"), one.toString());

        AclChange full = empty;
        for (int i = 0; i < 64; i++) {
            full = full.revoke("spiffe://example.org/p" + i, "t*", AclAction.CONSUME);
        }
        AclChange last = full;
        IllegalStateException e = assertThrows(IllegalStateException.class,
            () -> last.removePrincipal("spiffe://example.org/x"));
        assertTrue(e.getMessage().contains("64"), e.getMessage());

        assertThrows(IllegalArgumentException.class, () -> empty.grant("spiffe://example.org/a", "t"));
        assertThrows(IllegalArgumentException.class, () -> empty.grant("a b", "t", AclAction.ADMIN));
        assertThrows(IllegalArgumentException.class, () -> empty.grant("a", "t*x", AclAction.ADMIN));
        assertThrows(NullPointerException.class, () -> empty.grant("a", "t", (AclAction) null));
        assertThrows(IllegalArgumentException.class, () -> empty.removePrincipal(""));
    }
}
