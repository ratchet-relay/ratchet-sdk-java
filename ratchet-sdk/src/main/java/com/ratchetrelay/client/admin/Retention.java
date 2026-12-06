package com.ratchetrelay.client.admin;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

/**
 * How long a topic keeps its messages: a time, for ever, or the server default. A topic read from
 * the server is never {@link #serverDefault()}: it shows the retention in force.
 */
public final class Retention {

    private static final Retention FOREVER = new Retention(null, true);
    private static final Retention SERVER_DEFAULT = new Retention(null, false);

    /** Null for for ever and the server default. */
    private final Duration duration;

    private final boolean forever;

    private Retention(Duration duration, boolean forever) {
        this.duration = duration;
        this.forever = forever;
    }

    /**
     * Keeps messages for a time. The server counts whole milliseconds: a finer part is dropped.
     *
     * @param duration at least one millisecond
     * @return the retention
     * @throws IllegalArgumentException when the duration is below one millisecond
     */
    public static Retention of(Duration duration) {
        Objects.requireNonNull(duration, "duration");
        long millis;

        try {
            millis = duration.toMillis();
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("retention is too long: " + duration, e);
        }

        if (millis < 1) {
            throw new IllegalArgumentException("retention must be at least 1 ms: " + duration);
        }

        return new Retention(Duration.ofMillis(millis), false);
    }

    /**
     * Keeps messages for ever.
     *
     * @return the retention
     */
    public static Retention forever() {
        return FOREVER;
    }

    /**
     * Takes the server's {@code retention_ms} setting when the topic is created.
     *
     * @return the retention
     */
    public static Retention serverDefault() {
        return SERVER_DEFAULT;
    }

    /**
     * Tells whether messages are kept for ever.
     *
     * @return {@code true} for {@link #forever()}
     */
    public boolean isForever() {
        return forever;
    }

    /**
     * Tells whether this is {@link #serverDefault()}.
     *
     * @return {@code true} for the server default
     */
    public boolean isServerDefault() {
        return duration == null && !forever;
    }

    /**
     * The time messages are kept.
     *
     * @return the time, or empty for {@link #forever()} and {@link #serverDefault()}
     */
    public Optional<Duration> duration() {
        return Optional.ofNullable(duration);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }

        if (!(o instanceof Retention)) {
            return false;
        }

        Retention other = (Retention) o;
        return forever == other.forever && Objects.equals(duration, other.duration);
    }

    @Override
    public int hashCode() {
        return Objects.hash(duration, forever);
    }

    @Override
    public String toString() {
        if (forever) {
            return "Retention.forever";
        }

        return duration == null ? "Retention.serverDefault" : "Retention.of(" + duration + ")";
    }
}
