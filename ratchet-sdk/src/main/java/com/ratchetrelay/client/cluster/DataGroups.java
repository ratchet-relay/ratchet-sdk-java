package com.ratchetrelay.client.cluster;

import java.util.List;

/**
 * The data groups of the cluster. Thread-safe. Reached through
 * {@link com.ratchetrelay.client.RatchetClient#cluster()}. The caller needs {@code monitor} or
 * {@code admin} on {@code *}.
 */
public interface DataGroups {

    /**
     * Lists the groups as one node sees them: the cluster group first, then the default group, then
     * the others. The list is read one group per request, all from one node; when groups come or go
     * during the read, it starts again.
     *
     * @return the groups, unmodifiable
     * @throws com.ratchetrelay.client.exception.ListChangedException when groups kept coming or going
     *                                                                 during 5 reads
     * @throws com.ratchetrelay.client.exception.ServerException       {@code DENIED} without
     *                                                                 {@code monitor} or {@code admin}
     *                                                                 on {@code *}
     */
    List<DataGroupInfo> list();
}
