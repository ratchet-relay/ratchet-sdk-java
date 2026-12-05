package com.ratchetrelay.client.cluster;

/**
 * The cluster-wide settings. Thread-safe. Reached through
 * {@link com.ratchetrelay.client.RatchetClient#cluster()}. Reading needs {@code monitor} or
 * {@code admin} on {@code *}.
 */
public interface Settings {

    /**
     * Reads the settings in use on one node. Any node answers.
     *
     * @return the settings
     * @throws com.ratchetrelay.client.exception.ServerException {@code DENIED} without {@code monitor}
     *                                                           or {@code admin} on {@code *}
     */
    ClusterSettings get();
}
