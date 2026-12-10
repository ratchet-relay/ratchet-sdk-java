package com.ratchetrelay.client.cluster;

import java.time.Duration;

/**
 * The cluster-wide settings. Thread-safe. Reached through
 * {@link com.ratchetrelay.client.RatchetClient#cluster()}. Reading needs {@code monitor} or
 * {@code admin} on {@code *}; a change needs {@code admin} on {@code *}.
 *
 * <p>A change sets one setting. It goes to the leader of the cluster group, which answers when it
 * accepted the change, before the cluster saved it. So each setter then waits, reading node lists
 * every 50 ms, until the leader's settings show the value and so do the settings of the node this
 * client reads from (so {@link #get()} right after the call shows it): 60 seconds, or the given
 * timeout. A wait that times out throws {@link com.ratchetrelay.client.exception.ChangePendingException}: the
 * change may still finish.
 * Each setter checks the range the server takes ({@link IllegalArgumentException}, nothing sent),
 * as {@link ClusterSettings.Builder} does. Each throws
 * {@link com.ratchetrelay.client.exception.ServerException} {@code DENIED} without {@code admin}.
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

    /**
     * Sets the largest frame between nodes, in bytes (65,536 to 8,388,608). Saved at once; each node
     * uses it after its next restart ({@link SettingResult#isRestartRequired()}). Waits up to the
     * default wait.
     *
     * @param bytes the value
     * @return whether a restart is needed
     */
    SettingResult setMaxFrameBytes(long bytes);

    /**
     * Sets the largest frame between nodes, in bytes, and waits up to {@code timeout}. See
     * {@link #setMaxFrameBytes(long)}.
     *
     * @param bytes   the value
     * @param timeout how long to wait after the leader accepted it; positive
     * @return whether a restart is needed
     */
    SettingResult setMaxFrameBytes(long bytes, Duration timeout);

    /**
     * Sets how many log appends a leader sends to a node before it waits for an answer (1 to 1,024). Acts at once.
     * Waits up to the default wait.
     *
     * @param count the value
     * @return whether a restart is needed
     */
    SettingResult setMaxInflightAppends(int count);

    /**
     * Sets how many appends a leader sends to a node before an answer, and waits up to
     * {@code timeout}. See {@link #setMaxInflightAppends(int)}.
     *
     * @param count   the value
     * @param timeout how long to wait after the leader accepted it; positive
     * @return whether a restart is needed
     */
    SettingResult setMaxInflightAppends(int count, Duration timeout);

    /**
     * Sets the fewest voters that a removal may leave (2 to 5). Acts at once. Waits up to the default
     * wait.
     *
     * @param count the value
     * @return whether a restart is needed
     * @throws com.ratchetrelay.client.exception.ServerException {@code MIN_VOTERS_ABOVE} when the
     *                                                           cluster has fewer voters: add nodes
     *                                                           first
     */
    SettingResult setMinVoters(int count);

    /**
     * Sets the fewest voters that a removal may leave, and waits up to {@code timeout}. See
     * {@link #setMinVoters(int)}.
     *
     * @param count   the value
     * @param timeout how long to wait after the leader accepted it; positive
     * @return whether a restart is needed
     * @throws com.ratchetrelay.client.exception.ServerException {@code MIN_VOTERS_ABOVE} when the
     *                                                           cluster has fewer voters: add nodes
     *                                                           first
     */
    SettingResult setMinVoters(int count, Duration timeout);

    /**
     * Sets the most data groups, the default group included (1 to 256). Acts at once. Waits up to the default wait.
     *
     * @param count the value
     * @return whether a restart is needed
     */
    SettingResult setMaxGroups(int count);

    /**
     * Sets the most data groups, and waits up to {@code timeout}. See {@link #setMaxGroups(int)}.
     *
     * @param count   the value
     * @param timeout how long to wait after the leader accepted it; positive
     * @return whether a restart is needed
     */
    SettingResult setMaxGroups(int count, Duration timeout);
}
