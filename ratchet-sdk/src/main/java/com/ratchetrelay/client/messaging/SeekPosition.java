package com.ratchetrelay.client.messaging;

import com.ratchetrelay.client.internal.impl.Values;
import java.time.Instant;
import java.util.Objects;

/**
 * Where {@link Subscription#seek(SeekPosition)} moves a subscription: the next message it delivers.
 */
public final class SeekPosition {

    static {
        Values.registerSeekPosition(
                new Values.SeekPositionReader() {
                    @Override
                    public int kind(SeekPosition p) {
                        return p.kind;
                    }

                    @Override
                    public long value(SeekPosition p) {
                        return p.value;
                    }
                });
    }

    // The kinds of the SEEK frame.
    private static final int SEQUENCE = 0;
    private static final int EARLIEST = 1;
    private static final int LATEST = 2;
    private static final int TIME = 3;

    private static final SeekPosition EARLIEST_POSITION = new SeekPosition(EARLIEST, 0);
    private static final SeekPosition LATEST_POSITION = new SeekPosition(LATEST, 0);

    private final int kind;
    private final long value;

    private SeekPosition(int kind, long value) {
        this.kind = kind;
        this.value = value;
    }

    /**
     * The first message that retention has left.
     *
     * @return the position
     */
    public static SeekPosition earliest() {
        return EARLIEST_POSITION;
    }

    /**
     * After the last message: only messages committed from now on.
     *
     * @return the position
     */
    public static SeekPosition latest() {
        return LATEST_POSITION;
    }

    /**
     * The message with this topic sequence. The sequence after the last message is allowed: it waits
     * for the next one.
     *
     * @param sequence 1 or more
     * @return the position
     * @throws IllegalArgumentException when the sequence is below 1
     */
    public static SeekPosition sequence(long sequence) {
        if (sequence < 1) {
            throw new IllegalArgumentException("a topic sequence is 1 or more: " + sequence);
        }

        return new SeekPosition(SEQUENCE, sequence);
    }

    /**
     * The first message committed at or after a time, or {@link #latest()} when there is none yet.
     *
     * @param time the time, to the microsecond (finer parts are dropped), not before 1970
     * @return the position
     * @throws IllegalArgumentException for a time before 1970, or too late to count in microseconds
     *                                  in 63 bits (after the year 294,000)
     */
    public static SeekPosition time(Instant time) {
        Objects.requireNonNull(time, "time");

        if (time.getEpochSecond() < 0) {
            throw new IllegalArgumentException("a seek time is not before 1970: " + time);
        }

        long micros;

        try {
            micros =
                    Math.addExact(
                            Math.multiplyExact(time.getEpochSecond(), 1_000_000L),
                            time.getNano() / 1_000L);
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException(
                    "a seek time too late to count in microseconds: " + time, e);
        }

        return new SeekPosition(TIME, micros);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }

        if (!(o instanceof SeekPosition)) {
            return false;
        }

        SeekPosition other = (SeekPosition) o;
        return kind == other.kind && value == other.value;
    }

    @Override
    public int hashCode() {
        return Objects.hash(kind, value);
    }

    @Override
    public String toString() {
        switch (kind) {
            case EARLIEST:
                return "SeekPosition{earliest}";
            case LATEST:
                return "SeekPosition{latest}";
            case SEQUENCE:
                return "SeekPosition{sequence " + value + "}";
            default:
                return "SeekPosition{time "
                        + Instant.ofEpochSecond(value / 1_000_000L, (value % 1_000_000L) * 1_000L)
                        + "}";
        }
    }
}
