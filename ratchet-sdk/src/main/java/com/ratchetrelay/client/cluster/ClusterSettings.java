package com.ratchetrelay.client.cluster;

import com.ratchetrelay.client.internal.impl.Values;
import com.ratchetrelay.client.internal.protocol.SettingsBlock;

import java.util.Objects;

/**
 * The cluster-wide settings: the ones every node must share. The cluster saves them in its log, not
 * in {@code rr.conf}.
 */
public final class ClusterSettings {

    static {
        Values.registerClusterSettings(ClusterSettings::new);
    }

    private static final ClusterSettings DEFAULTS = new ClusterSettings(SettingsBlock.MAX_FRAME_BYTES_DEFAULT,
        SettingsBlock.MAX_INFLIGHT_APPENDS_DEFAULT, SettingsBlock.MIN_VOTERS_DEFAULT, SettingsBlock.MAX_GROUPS_DEFAULT);

    private final long maxFrameBytes;
    private final int maxInflightAppends;
    private final int minVoters;
    private final int maxGroups;

    private ClusterSettings(long maxFrameBytes, int maxInflightAppends, int minVoters, int maxGroups) {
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
        return maxFrameBytes == other.maxFrameBytes && maxInflightAppends == other.maxInflightAppends
            && minVoters == other.minVoters && maxGroups == other.maxGroups;
    }

    @Override
    public int hashCode() {
        return Objects.hash(maxFrameBytes, maxInflightAppends, minVoters, maxGroups);
    }

    @Override
    public String toString() {
        return "ClusterSettings{maxFrameBytes=" + maxFrameBytes + ", maxInflightAppends=" + maxInflightAppends
            + ", minVoters=" + minVoters + ", maxGroups=" + maxGroups + "}";
    }
}
