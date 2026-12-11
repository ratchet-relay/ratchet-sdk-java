package com.ratchetrelay.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ratchetrelay.client.admin.TopicInfo;
import com.ratchetrelay.client.admin.TopicOptions;
import com.ratchetrelay.client.admin.Topics;
import com.ratchetrelay.client.cluster.ClusterHealth;
import com.ratchetrelay.client.cluster.ClusterSettings;
import com.ratchetrelay.client.cluster.DataGroupInfo;
import com.ratchetrelay.client.cluster.HealthState;
import com.ratchetrelay.client.cluster.NodeHealth;
import com.ratchetrelay.client.cluster.NodeInfo;
import com.ratchetrelay.e2e.RequiresRrd;
import com.ratchetrelay.test.LocalRrd;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Slices 6 and 7a end to end against a real, standalone {@code rrd}: the data group list, the node
 * list, cluster and node health, and the cluster settings.
 */
@RequiresRrd
@Timeout(60)
class ClusterIT {

    private static LocalRrd rrd;
    private static RatchetClient client;

    @BeforeAll
    static void start() throws Exception {
        rrd = LocalRrd.start();
        client =
                RatchetClient.builder().node(rrd.address().toString()).tls(rrd.clientTls()).build();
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
        for (DataGroupInfo g : client.cluster().groups().list()) {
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
        for (DataGroupInfo g : client.cluster().groups().list()) {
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

        assertTrue(client.cluster().groups().list().get(0).isHostedByAnsweringNode());
    }

    @Test
    void aNewGroupIsListedWithItsTopicAndGoesWithIt() {
        Topics topics = client.admin().topics();
        topics.create(
                "sdk-cluster-it.grouped",
                TopicOptions.builder().newGroup("sdk-cluster-it-group").build());

        try {
            DataGroupInfo g = group("sdk-cluster-it-group").orElseThrow(AssertionError::new);
            assertEquals(1L, g.topicCount());
            assertFalse(g.isClusterGroup());
            assertFalse(g.isDefaultGroup());
            List<DataGroupInfo> groups = client.cluster().groups().list();

            for (int i = 0; i < 2; i++) {
                assertFalse(groups.get(i).name().equals("sdk-cluster-it-group"), groups.toString());
            }
        } finally {
            topics.delete("sdk-cluster-it.grouped");
        }

        assertEquals(Optional.empty(), group("sdk-cluster-it-group"));
    }

    @Test
    void theDefaultGroupCountsItsTopics() {
        long before = client.cluster().groups().list().get(1).topicCount();
        client.admin().topics().create("sdk-cluster-it.plain", TopicOptions.defaults());

        try {
            assertEquals(before + 1, client.cluster().groups().list().get(1).topicCount());
        } finally {
            client.admin().topics().delete("sdk-cluster-it.plain");
        }

        assertEquals(before, client.cluster().groups().list().get(1).topicCount());
    }

    @Test
    void aStandaloneNodeListsItself() {
        List<NodeInfo> nodes = client.cluster().nodes().list();
        assertEquals(1, nodes.size(), nodes.toString());
        NodeInfo self = nodes.get(0);
        assertTrue(self.isAnsweringNode());
        assertTrue(self.isVoting());
        assertFalse(self.isReadOnly());
        assertEquals(rrd.address().port(), self.address().port());
        assertEquals(HealthState.OK, self.health().state());
        assertEquals(Optional.of(Duration.ZERO), self.healthReportAge());
        assertEquals(nodes, client.cluster().nodes().list());
        // The same node as in the group list.
        assertEquals(self.id(), client.cluster().groups().list().get(0).members().get(0).id());
    }

    @Test
    void aStandaloneClusterIsHealthy() {
        ClusterHealth h = client.cluster().health();
        assertEquals(HealthState.OK, h.worstState(), h.toString());
        assertEquals(1, h.nodes().size());
    }

    @Test
    void aNodeAnswersForItselfAtTheAddressItAdvertises() {
        NodeInfo self = client.cluster().nodes().list().get(0);
        NodeHealth h = client.cluster().nodes().health(self.address());
        assertEquals(HealthState.OK, h.state());
        assertTrue(h.reasons().isEmpty());
        assertEquals(0L, h.unknownReasonBits());
        assertEquals(h, client.cluster().nodes().health(rrd.address()));
    }

    @Test
    void aNodeAnswersTheListsAskedOfItAtTheAddressItAdvertises() {
        NodeInfo self = client.cluster().nodes().list().get(0);
        assertEquals(
                client.cluster().groups().list(), client.cluster().groups().list(self.address()));
        client.admin().topics().create("sdk-cluster-it.pinned", TopicOptions.defaults());

        try {
            List<TopicInfo> topics = client.admin().topics().list(self.address());
            assertEquals(client.admin().topics().list(), topics);
            List<TopicInfo> one =
                    client.admin().topics().list("sdk-cluster-it.pin*", self.address());
            assertEquals(1, one.size(), one.toString());
            assertEquals("sdk-cluster-it.pinned", one.get(0).name());
        } finally {
            client.admin().topics().delete("sdk-cluster-it.pinned");
        }
    }

    @Test
    void aStandaloneNodeUsesTheDefaultSettings() {
        ClusterSettings s = client.cluster().settings().get();
        assertEquals(ClusterSettings.defaults(), s);
        assertEquals(s, client.cluster().settings().get());
    }
}
