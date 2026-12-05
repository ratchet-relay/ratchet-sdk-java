package com.ratchetrelay.client.cluster;

import java.util.List;

/**
 * The cluster. Thread-safe. Reached through
 * {@link com.ratchetrelay.client.RatchetClient#cluster()}.
 */
public interface Cluster {

    /**
     * The data groups.
     *
     * @return the group calls
     */
    DataGroups groups();

    /**
     * Lists the data groups: the same as {@code groups().list()}.
     *
     * @return the groups, unmodifiable
     * @see DataGroups#list()
     */
    List<DataGroupInfo> listGroups();
}
