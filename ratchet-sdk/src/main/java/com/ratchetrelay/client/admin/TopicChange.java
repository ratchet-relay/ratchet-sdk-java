package com.ratchetrelay.client.admin;

import com.ratchetrelay.client.internal.impl.Values;
import com.ratchetrelay.client.internal.protocol.TopicAlter;
import java.util.Objects;

/**
 * A change of a topic's settings, applied by {@link Topics#update(TopicChange)}. Built from a snapshot
 * of the topic; the server refuses it with {@link com.ratchetrelay.client.exception.StaleVersionException}
 * once the settings have changed since. A reduction (a shorter retention, a smaller max message or
 * segment) is applied without a confirmation step: use {@link Topics#previewUpdate(TopicChange)} to see
 * what it would do first. Immutable: each method returns a new change.
 *
 * <pre>{@code
 * TopicChange change = TopicChange.from(admin.topics().get("orders").orElseThrow())
 *     .retention(Retention.of(Duration.ofDays(7)));
 * UpdateImpact impact = admin.topics().update(change);
 * }</pre>
 */
public final class TopicChange {

    static {
        Values.registerTopicChange(
                new Values.TopicChangeReader() {
                    @Override
                    public String name(TopicChange change) {
                        return change.name;
                    }

                    @Override
                    public long expectedVersion(TopicChange change) {
                        return change.expectedVersion;
                    }

                    @Override
                    public int mask(TopicChange change) {
                        return change.mask;
                    }

                    @Override
                    public long retentionMs(TopicChange change) {
                        return change.retentionMs;
                    }

                    @Override
                    public long maxMessageBytes(TopicChange change) {
                        return change.maxMessageBytes;
                    }

                    @Override
                    public long segmentBytes(TopicChange change) {
                        return change.segmentBytes;
                    }
                });
    }

    private static final long U32_MAX = 0xFFFFFFFFL;

    private final String name;
    private final long expectedVersion;
    private final int mask;
    private final long retentionMs;
    private final long maxMessageBytes;
    private final long segmentBytes;

    private TopicChange(
            String name,
            long expectedVersion,
            int mask,
            long retentionMs,
            long maxMessageBytes,
            long segmentBytes) {
        this.name = name;
        this.expectedVersion = expectedVersion;
        this.mask = mask;
        this.retentionMs = retentionMs;
        this.maxMessageBytes = maxMessageBytes;
        this.segmentBytes = segmentBytes;
    }

    /**
     * Starts an empty change based on a snapshot of the topic.
     *
     * @param topic the topic as read with {@link Topics#get(String)} or {@link Topics#list()}
     * @return a change of nothing yet
     */
    public static TopicChange from(TopicInfo topic) {
        Objects.requireNonNull(topic, "topic");
        return new TopicChange(topic.name(), topic.settingsVersion(), 0, 0, 0, 0);
    }

    /**
     * Sets the retention.
     *
     * @param retention a duration or {@link Retention#forever()}
     * @return a new change
     * @throws IllegalArgumentException for {@link Retention#serverDefault()}: a topic keeps a
     *                                  retention of its own once made
     */
    public TopicChange retention(Retention retention) {
        Objects.requireNonNull(retention, "retention");

        if (retention.isServerDefault()) {
            throw new IllegalArgumentException(
                    "a topic cannot go back to the server default retention: give a duration or forever");
        }

        long ms =
                retention.isForever()
                        ? 0L
                        : retention.duration().orElseThrow(IllegalStateException::new).toMillis();
        return new TopicChange(
                name,
                expectedVersion,
                mask | TopicAlter.RETENTION,
                ms,
                maxMessageBytes,
                segmentBytes);
    }

    /**
     * Sets the largest message the topic takes.
     *
     * @param bytes 1 to 4,294,967,295 bytes; the server also refuses a value above its own limit
     * @return a new change
     * @throws IllegalArgumentException when out of range
     */
    public TopicChange maxMessageBytes(long bytes) {
        if (bytes < 1 || bytes > U32_MAX) {
            throw new IllegalArgumentException(
                    "max message bytes must be 1 to " + U32_MAX + ": " + bytes);
        }

        return new TopicChange(
                name,
                expectedVersion,
                mask | TopicAlter.MAX_MESSAGE,
                retentionMs,
                bytes,
                segmentBytes);
    }

    /**
     * Sets the size of a segment file.
     *
     * @param bytes 1 or more bytes; the server checks its own limits
     * @return a new change
     * @throws IllegalArgumentException when not positive
     */
    public TopicChange segmentBytes(long bytes) {
        if (bytes < 1) {
            throw new IllegalArgumentException("segment bytes must be positive: " + bytes);
        }

        return new TopicChange(
                name,
                expectedVersion,
                mask | TopicAlter.SEGMENT,
                retentionMs,
                maxMessageBytes,
                bytes);
    }

    @Override
    public String toString() {
        StringBuilder sb =
                new StringBuilder("TopicChange{")
                        .append(name)
                        .append(" from version ")
                        .append(expectedVersion);

        if ((mask & TopicAlter.RETENTION) != 0) {
            sb.append(", retention ").append(retentionMs == 0 ? "forever" : retentionMs + " ms");
        }

        if ((mask & TopicAlter.MAX_MESSAGE) != 0) {
            sb.append(", maxMessageBytes ").append(maxMessageBytes);
        }

        if ((mask & TopicAlter.SEGMENT) != 0) {
            sb.append(", segmentBytes ").append(segmentBytes);
        }

        return sb.append('}').toString();
    }
}
