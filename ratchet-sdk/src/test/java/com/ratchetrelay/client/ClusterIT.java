package com.ratchetrelay.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ratchetrelay.client.admin.TopicOptions;
import com.ratchetrelay.client.admin.Topics;
import com.ratchetrelay.client.cluster.DataGroupInfo;
import com.ratchetrelay.client.cluster.HealthState;
import com.ratchetrelay.client.cluster.NodeInfo;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Slice 6 end to end: the data group list of a real, standalone {@code rrd}.
 */
@Timeout(60)
class ClusterIT {

    private static LocalRrd rrd;
    private static RatchetClient client;

    @BeforeAll
    static void start() throws Exception {
        rrd = LocalRrd.start();
        client = RatchetClient.builder().node(rrd.address().toString()).tls(rrd.clientTls()).build();
    }

    @AfterAll
    static void stop() throws Exception {
        if (client != null) {
            client.close();
        }
        if (rrd != null) {
            rrd.close();
        }
    }

    private static Optional<DataGroupInfo> group(String name) {
        for (DataGroupInfo g : client.cluster().listGroups()) {
            if (g.name().equals(name)) {
                return Optional.of(g);
            }
        }
        return Optional.empty();
    }

    @Test
    void theClusterGroupAndTheDefaultGroupComeFirst() {
        List<DataGroupInfo> groups = client.cluster().groups().list();
        assertTrue(groups.size() >= 2, groups.toString());

        DataGroupInfo c = groups.get(0);
        assertEquals("cluster", c.name());
        assertTrue(c.isClusterGroup());
        assertFalse(c.isDefaultGroup());
        assertEquals(0L, c.topicCount());

        DataGroupInfo d = groups.get(1);
        assertTrue(d.isDefaultGroup());
        assertFalse(d.isClusterGroup());

        for (DataGroupInfo g : groups.subList(2, groups.size())) {
            assertFalse(g.isClusterGroup(), g.toString());
            assertFalse(g.isDefaultGroup(), g.toString());
        }
    }

    @Test
    void aStandaloneNodeLeadsTheGroupsItHosts() {
        for (DataGroupInfo g : client.cluster().listGroups()) {
            if (!g.isHostedByAnsweringNode()) {
                continue;
            }
            assertFalse(g.isDegraded(), g.toString());
            assertEquals(1, g.members().size(), g.toString());
            assertEquals(1, g.voters().size(), g.toString());
            assertTrue(g.learners().isEmpty(), g.toString());
            NodeInfo self = g.members().get(0);
            assertEquals(Optional.of(self), g.leader(), g.toString());
            assertTrue(self.isAnsweringNode());
            assertTrue(self.isVoting());
            assertFalse(self.isReadOnly());
            assertEquals(rrd.address().port(), self.address().port());
            assertEquals(HealthState.OK, self.health().state());
            assertTrue(self.health().reasons().isEmpty());
            assertEquals(0L, self.health().unknownReasonBits());
            assertTrue(g.zoneFilter().isEmpty());
            assertTrue(g.tagFilters().isEmpty());
        }
        assertTrue(client.cluster().listGroups().get(0).isHostedByAnsweringNode());
    }

    @Test
    void aNewGroupIsListedWithItsTopicAndGoesWithIt() {
        Topics topics = client.admin().topics();
        topics.create("sdk-cluster-it.grouped", TopicOptions.builder().createGroup("sdk-cluster-it-group").build());
        try {
            DataGroupInfo g = group("sdk-cluster-it-group").orElseThrow(AssertionError::new);
            assertEquals(1L, g.topicCount());
            assertFalse(g.isClusterGroup());
            assertFalse(g.isDefaultGroup());
            List<DataGroupInfo> groups = client.cluster().listGroups();
            for (int i = 0; i < 2; i++) {
                assertFalse(groups.get(i).name().equals("sdk-cluster-it-group"), groups.toString());
            }
        } finally {
            topics.drop("sdk-cluster-it.grouped");
        }
        assertEquals(Optional.empty(), group("sdk-cluster-it-group"));
    }

    @Test
    void theDefaultGroupCountsItsTopics() {
        long before = client.cluster().listGroups().get(1).topicCount();
        client.admin().topics().create("sdk-cluster-it.plain", TopicOptions.defaults());
        try {
            assertEquals(before + 1, client.cluster().listGroups().get(1).topicCount());
        } finally {
            client.admin().topics().drop("sdk-cluster-it.plain");
        }
        assertEquals(before, client.cluster().listGroups().get(1).topicCount());
    }
}
