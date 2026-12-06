package com.ratchetrelay.client.cluster;

import com.ratchetrelay.client.internal.impl.Values;
import com.ratchetrelay.client.internal.protocol.SettingsBlock;
import java.util.Objects;

/**
 * The cluster-wide settings: the ones every node must share. The cluster saves them in its log, not
 * in {@code rr.conf}. Read them with {@link Cluster#getSettings()}; build them for
 * {@link ClusterFounder} with {@link #builder()}.
 */
public final class ClusterSettings {

    static {
        Values.registerClusterSettings(ClusterSettings::new);
    }

    private static final ClusterSettings DEFAULTS =
            new ClusterSettings(
                    SettingsBlock.MAX_FRAME_BYTES_DEFAULT,
                    SettingsBlock.MAX_INFLIGHT_APPENDS_DEFAULT,
                    SettingsBlock.MIN_VOTERS_DEFAULT,
                    SettingsBlock.MAX_GROUPS_DEFAULT);

    private final long maxFrameBytes;
    private final int maxInflightAppends;
    private final int minVoters;
    private final int maxGroups;

    private ClusterSettings(
            long maxFrameBytes, int maxInflightAppends, int minVoters, int maxGroups) {
        this.maxFrameBytes = maxFrameBytes;
        this.maxInflightAppends = maxInflightAppends;
        this.minVoters = minVoters;
        this.maxGroups = maxGroups;
    }

    /**
     * The settings a cluster gets when its founder sets none, as this SDK knows them.
     *
     * @return the defaults
     */
    public static ClusterSettings defaults() {
        return DEFAULTS;
    }

    /**
     * Starts settings at {@link #defaults()}.
     *
     * @return a builder
     */
    public static Builder builder() {
        return new Builder(DEFAULTS);
    }

    /**
     * Starts settings at these values, to change some of them.
     *
     * @return a builder
     */
    public Builder toBuilder() {
        return new Builder(this);
    }

    /**
     * The largest frame between nodes, in bytes (64 KiB to 8 MiB).
     *
     * @return the bytes
     */
    public long maxFrameBytes() {
        return maxFrameBytes;
    }

    /**
     * How many log appends a leader sends to a node before it waits for an answer (1 to 1024).
     *
     * @return the count
     */
    public int maxInflightAppends() {
        return maxInflightAppends;
    }

    /**
     * The fewest voters the cluster keeps: removing a node below it is refused (2 to 5).
     *
     * @return the count
     */
    public int minVoters() {
        return minVoters;
    }

    /**
     * The most data groups, the default group included (1 to 256).
     *
     * @return the count
     */
    public int maxGroups() {
        return maxGroups;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }

        if (!(o instanceof ClusterSettings)) {
            return false;
        }

        ClusterSettings other = (ClusterSettings) o;
        return maxFrameBytes == other.maxFrameBytes
                && maxInflightAppends == other.maxInflightAppends
                && minVoters == other.minVoters
                && maxGroups == other.maxGroups;
    }

    @Override
    public int hashCode() {
        return Objects.hash(maxFrameBytes, maxInflightAppends, minVoters, maxGroups);
    }

    @Override
    public String toString() {
        return "ClusterSettings{maxFrameBytes="
                + maxFrameBytes
                + ", maxInflightAppends="
                + maxInflightAppends
                + ", minVoters="
                + minVoters
                + ", maxGroups="
                + maxGroups
                + "}";
    }

    /**
     * Builds {@link ClusterSettings}. Each setter checks the range the server takes. Not
     * thread-safe.
     */
    public static final class Builder {

        private long maxFrameBytes;
        private int maxInflightAppends;
        private int minVoters;
        private int maxGroups;

        private Builder(ClusterSettings from) {
            this.maxFrameBytes = from.maxFrameBytes;
            this.maxInflightAppends = from.maxInflightAppends;
            this.minVoters = from.minVoters;
            this.maxGroups = from.maxGroups;
        }

        /**
         * Sets the largest frame between nodes.
         *
         * @param bytes 65,536 (64 KiB) to 8,388,608 (8 MiB)
         * @return this builder
         * @throws IllegalArgumentException when out of range
         */
        public Builder maxFrameBytes(long bytes) {
            this.maxFrameBytes =
                    check(
                            "maxFrameBytes",
                            bytes,
                            SettingsBlock.MAX_FRAME_BYTES_MIN,
                            SettingsBlock.MAX_FRAME_BYTES_MAX);
            return this;
        }

        /**
         * Sets how many log appends a leader sends to a node before it waits for an answer.
         *
         * @param count 1 to 1024
         * @return this builder
         * @throws IllegalArgumentException when out of range
         */
        public Builder maxInflightAppends(int count) {
            this.maxInflightAppends =
                    (int)
                            check(
                                    "maxInflightAppends",
                                    count,
                                    SettingsBlock.MAX_INFLIGHT_APPENDS_MIN,
                                    SettingsBlock.MAX_INFLIGHT_APPENDS_MAX);
            return this;
        }

        /**
         * Sets the fewest voters the cluster keeps.
         *
         * @param count 2 to 5
         * @return this builder
         * @throws IllegalArgumentException when out of range
         */
        public Builder minVoters(int count) {
            this.minVoters =
                    (int)
                            check(
                                    "minVoters",
                                    count,
                                    SettingsBlock.MIN_VOTERS_MIN,
                                    SettingsBlock.MIN_VOTERS_MAX);
            return this;
        }

        /**
         * Sets the most data groups, the default group included.
         *
         * @param count 1 to 256
         * @return this builder
         * @throws IllegalArgumentException when out of range
         */
        public Builder maxGroups(int count) {
            this.maxGroups =
                    (int)
                            check(
                                    "maxGroups",
                                    count,
                                    SettingsBlock.MAX_GROUPS_MIN,
                                    SettingsBlock.MAX_GROUPS_MAX);
            return this;
        }

        /**
         * Builds the settings.
         *
         * @return the settings
         */
        public ClusterSettings build() {
            return new ClusterSettings(maxFrameBytes, maxInflightAppends, minVoters, maxGroups);
        }

        private static long check(String name, long value, long min, long max) {
            if (value < min || value > max) {
                throw new IllegalArgumentException(
                        name + " must be " + min + " to " + max + ": " + value);
            }

            return value;
        }
    }
}
