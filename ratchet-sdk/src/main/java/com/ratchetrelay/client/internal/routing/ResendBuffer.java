package com.ratchetrelay.client.internal.routing;

import com.ratchetrelay.client.internal.net.Connection;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.IntFunction;

/**
 * The last publishes sent with no reply, by request id. A node that does not lead the topic's group
 * answers such a publish with a {@code REDIRECT} that names the request id: the router takes the
 * publish from here and sends it to the leader. Nothing else is ever answered, so an entry leaves
 * when it is older than the request timeout, or the buffer passes {@link #MAX_ENTRIES} or
 * {@link #MAX_BYTES}: a redirect for it then finds nothing, and the message is lost.
 */
final class ResendBuffer {

    /** Most publishes kept. */
    static final int MAX_ENTRIES = 4096;

    /** Most value bytes kept. The values are the caller's arrays, not copies. */
    static final long MAX_BYTES = 16L * 1024 * 1024;

    /** A publish that may be redirected. */
    static final class Entry {
        final String topic;
        final String what;
        final IntFunction<byte[]> body;
        final long bytes;
        final Connection connection;
        final int redirects;
        final long sentNanos;

        Entry(
                String topic,
                String what,
                IntFunction<byte[]> body,
                long bytes,
                Connection connection,
                int redirects) {
            this.topic = topic;
            this.what = what;
            this.body = body;
            this.bytes = bytes;
            this.connection = connection;
            this.redirects = redirects;
            this.sentNanos = System.nanoTime();
        }

        Entry resentOn(Connection c) {
            return new Entry(topic, what, body, bytes, c, redirects + 1);
        }
    }

    private final long maxAgeNanos;
    private final ReentrantLock lock = new ReentrantLock();
    private final Map<Integer, Entry> entries = new LinkedHashMap<>();
    private long bytes;

    ResendBuffer(long maxAgeNanos) {
        this.maxAgeNanos = maxAgeNanos;
    }

    void add(int requestId, Entry e) {
        lock.lock();

        try {
            long now = System.nanoTime();
            Iterator<Entry> it = entries.values().iterator();

            while (it.hasNext()) {
                Entry oldest = it.next();
                boolean full = entries.size() >= MAX_ENTRIES || bytes + e.bytes > MAX_BYTES;

                if (!full && now - oldest.sentNanos <= maxAgeNanos) {
                    break;
                }

                bytes -= oldest.bytes;
                it.remove();
            }

            entries.put(requestId, e);
            bytes += e.bytes;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Takes the publish a redirect names.
     *
     * @return the entry, or null when the id is unknown or was sent on another connection
     */
    Entry take(int requestId, Connection from) {
        lock.lock();

        try {
            Entry e = entries.get(requestId);

            if (e == null || e.connection != from) {
                return null;
            }

            entries.remove(requestId);
            bytes -= e.bytes;
            return e;
        } finally {
            lock.unlock();
        }
    }

    void remove(int requestId) {
        lock.lock();

        try {
            Entry e = entries.remove(requestId);

            if (e != null) {
                bytes -= e.bytes;
            }
        } finally {
            lock.unlock();
        }
    }

    int size() {
        lock.lock();

        try {
            return entries.size();
        } finally {
            lock.unlock();
        }
    }
}
