package com.ratchetrelay.client.internal.routing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** The bounds of the buffer that keeps no-reply publishes for a redirect. */
class ResendBufferTest {

    private static ResendBuffer.Entry entry(long bytes) {
        return new ResendBuffer.Entry("t", "send", id -> new byte[0], bytes, null, 0);
    }

    @Test
    void takeRemovesTheEntryOnce() {
        ResendBuffer b = new ResendBuffer(TimeUnit.SECONDS.toNanos(30));
        b.add(1, entry(10));
        assertNotNull(b.take(1, null));
        assertNull(b.take(1, null));
        assertEquals(0, b.size());
    }

    @Test
    void theOldestLeaveWhenTheCountIsFull() {
        ResendBuffer b = new ResendBuffer(TimeUnit.SECONDS.toNanos(30));

        for (int i = 1; i <= ResendBuffer.MAX_ENTRIES + 10; i++) {
            b.add(i, entry(1));
        }

        assertEquals(ResendBuffer.MAX_ENTRIES, b.size());
        assertNull(b.take(10, null));
        assertNotNull(b.take(11, null));
    }

    @Test
    void theOldestLeaveWhenTheBytesAreFull() {
        ResendBuffer b = new ResendBuffer(TimeUnit.SECONDS.toNanos(30));
        long half = ResendBuffer.MAX_BYTES / 2;
        b.add(1, entry(half));
        b.add(2, entry(half));
        b.add(3, entry(1));
        assertNull(b.take(1, null));
        assertNotNull(b.take(2, null));
        assertNotNull(b.take(3, null));
    }

    @Test
    void oldEntriesLeave() throws InterruptedException {
        ResendBuffer b = new ResendBuffer(TimeUnit.MILLISECONDS.toNanos(20));
        b.add(1, entry(1));
        Thread.sleep(40);
        b.add(2, entry(1));
        assertNull(b.take(1, null));
        assertNotNull(b.take(2, null));
    }
}
